#!/usr/bin/env python3
"""Stage the pinned SDK and select its exact verified artifacts for QBoard."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request
import zipfile

from qvac_sdk_cache import PACKAGE_DIR, REPOSITORY_DIR, ROOT, SPEC, publish, verify
from sdk_build_inputs import reviewed_inputs

CACHE = ROOT / '.sdk-development'


def run(*args):
    subprocess.run(args, check=True)


def stage_release_contract(pin, archive_path, package):
    """Use the tagged generated Kotlin schema without a second package resolver."""
    if archive_path is None:
        archive_path = package.parent.parent / 'qvac-release-contract.zip'
        with urllib.request.urlopen(pin['archiveUrl'], timeout=60) as response, archive_path.open('wb') as output:
            shutil.copyfileobj(response, output)
    with archive_path.open('rb') as source:
        if hashlib.file_digest(source, 'sha256').hexdigest() != pin['archiveSha256']:
            raise ValueError('QVAC release contract archive checksum differs')
        source.seek(0)
        with zipfile.ZipFile(source) as archive:
            contract = archive.read(pin['member'])
    digest = hashlib.sha256(contract).hexdigest()
    if digest != pin['memberSha256']:
        raise ValueError('QVAC generated Kotlin contract checksum differs')
    (package / 'qboard-contract-sources.jar').write_bytes(contract)
    return digest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rebuild', action='store_true', help='Stage a fresh build of the reviewed SDK revision.')
    parser.add_argument('--source', type=Path, help='Build the pinned commit from an existing Git checkout.')
    parser.add_argument('--gradle', help='Use the builder-provided Gradle launcher for the SDK.')
    parser.add_argument('--contract-archive', type=Path, help='Use a local copy of the exact published contract archive.')
    args = parser.parse_args()
    inputs = reviewed_inputs(ROOT, SPEC)
    pin = SPEC['revision']
    if args.source:
        source_repo = args.source.resolve()
        revision = subprocess.check_output(['git', '-C', str(source_repo), 'rev-parse', 'HEAD'], text=True).strip()
        if revision != pin:
            parser.exit(1, 'SDK source checkout does not match the pinned revision.\n')
    launcher = shutil.which(args.gradle) if args.gradle else None
    if args.gradle and not launcher:
        parser.exit(1, 'Builder Gradle launcher was not found.\n')
    if not (args.rebuild or args.source or launcher or args.contract_archive):
        try:
            existing = verify(CACHE)
        except (OSError, ValueError):
            pass
        else:
            print('Reviewed SDK cache already verified:', existing.origin)
            return
    for executable in ('git', 'java', 'node', 'npm'):
        if not shutil.which(executable):
            raise SystemExit(f'Required on PATH: {executable}')
    node = subprocess.check_output(['node', '--version'], text=True).strip().lstrip('v')
    major, minor, *_ = map(int, node.split('.'))
    if not (major == 22 and minor >= 21 or major == 24 and minor >= 9 or major > 24):
        raise SystemExit('Node ^22.21.0 or >=24.9.0 required')
    android = Path(os.environ.get('ANDROID_HOME', '/nonexistent'))
    ndk = SPEC['androidNdk']
    if not (android / 'ndk' / ndk / 'source.properties').is_file():
        raise SystemExit(f'Install NDK {ndk} under ANDROID_HOME first')
    CACHE.mkdir(exist_ok=True)
    toolchain = {'java': subprocess.check_output(['java', '-version'], stderr=subprocess.STDOUT, text=True).splitlines()[0],
                 'node': node, 'npm': subprocess.check_output(['npm', '--version'], text=True).strip(),
                 'android_ndk': ndk}
    with tempfile.TemporaryDirectory(prefix='stage-', dir=CACHE) as path:
        temporary = Path(path)
        source = temporary / 'source'
        run('git', 'init', str(source))
        if args.source:
            # Export only committed SDK files. This also works with the sparse,
            # shallow checkouts that builders use for the large upstream tree.
            archive = temporary / 'source.tar'
            run('git', '-C', str(source_repo), 'archive', '--format=tar', '--output', str(archive),
                pin, PACKAGE_DIR.as_posix())
            with tarfile.open(archive) as contents:
                contents.extractall(source, filter='data')
        else:
            run('git', '-C', str(source), 'remote', 'add', 'origin', SPEC['repository'])
            run('git', '-C', str(source), 'sparse-checkout', 'set', PACKAGE_DIR.as_posix())
            run('git', '-C', str(source), 'fetch', '--depth=1', '--filter=blob:none', 'origin', pin)
            run('git', '-C', str(source), 'checkout', '--detach', pin)
            actual = subprocess.check_output(['git', '-C', str(source), 'rev-parse', 'HEAD'], text=True).strip()
            if actual != pin:
                raise SystemExit('Fetched SDK revision differs; refusing to build')
        package = source / PACKAGE_DIR
        # A lock also contains the optional Android peers. The patched bundler
        # refuses late resolution, so one npm ci owns the entire package graph.
        inputs.stage(source)
        toolchain['release_contract_sha256'] = stage_release_contract(SPEC['releaseContract'], args.contract_archive, package)
        toolchain['npm_overrides'] = SPEC.get('npmOverrides', {})
        toolchain['npm_inputs'] = inputs.receipt
        config = SPEC['workerProfile']
        (package / 'qvac.config.speech.json').write_text(json.dumps(config, indent=2) + '\n')
        subprocess.run([launcher or str(package / 'gradlew'), '-p', str(package), '-PqvacProfile=speech',
                        'publishSdkToBuildRepository', '--console=plain'], cwd=package, check=True)
        staged = temporary / 'candidate'
        # Do not retain upstream's checkout, package caches or native intermediates
        # in the repository served to QBoard.
        staged.mkdir()
        (package / REPOSITORY_DIR).rename(staged / 'repository')
        publish(CACHE, staged, SPEC, toolchain)
    print('Verified candidate selected. Build keyboard with -PqvacDevelopment=true')


if __name__ == '__main__':
    main()
