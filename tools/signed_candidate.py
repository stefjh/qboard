"""Bind an externally signed public APK to QBoard's verified unsigned build."""

import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from zipfile import BadZipFile, ZipFile

import release_authorization
import android_manifest
import apk_candidate

ROOT = Path(__file__).resolve().parents[1]


def verify_signer(apk, expected):
    if not apk_candidate.token(expected, r'[a-fA-F0-9]{64}'):
        raise ValueError('Supply the expected 64-digit SHA-256 of the release signing certificate.')
    output = subprocess.run(['apksigner', 'verify', '--verbose', '--print-certs', str(apk)],
                            check=True, capture_output=True, text=True).stdout
    signers = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$', output, re.MULTILINE)
    modern = re.search(r'^Verified using v(?:2|3|3\.1) scheme [^\n]*: true$', output, re.MULTILINE)
    if not modern or [digest.lower() for digest in signers] != [expected.lower()]:
        raise ValueError('Expected a verified APK v2 or newer signature from the specified release signer.')
    return expected.lower()


def compare_payloads(unsigned, signed):
    with ZipFile(unsigned) as before, ZipFile(signed) as after:
        names = set(before.namelist())
        signed_names = set(after.namelist())
        if len(names) != len(before.infolist()) or len(signed_names) != len(after.infolist()):
            raise ValueError('Duplicate APK member.')
        signature_entry = r'META-INF/(?:MANIFEST\.MF|[A-Za-z0-9_-]{1,8}\.(?:SF|RSA|DSA|EC))'
        if names - signed_names or any(not re.fullmatch(signature_entry, n) for n in signed_names - names):
            raise ValueError('Signing changed the APK member inventory.')
        for name in sorted(names):
            original_info = before.getinfo(name)
            final_info = after.getinfo(name)
            if (original_info.file_size, original_info.compress_type) != (final_info.file_size, final_info.compress_type):
                raise ValueError('Signing changed APK contents or compression.')
            with before.open(name) as original, after.open(name) as final:
                while chunk := original.read(1 << 20):
                    if final.read(len(chunk)) != chunk:
                        raise ValueError('Signing changed APK contents.')


def verify_build_inputs(candidate):
    version = android_manifest.release_version((ROOT / 'gradle.properties').read_text(encoding='utf-8'))
    if (candidate['version_code'], candidate['version_name']) != version:
        raise ValueError('Receipt version differs from the release version used to verify the APK.')
    pin = json.loads((ROOT / 'gradle/qvac-development.json').read_text(encoding='utf-8'))
    sdk = candidate['sdk']
    if (sdk['source_revision'], sdk['sdk_version']) != (pin['revision'], pin['sdkVersion']):
        raise ValueError('Receipt SDK revision or version differs from the release pin.')

    lock = ROOT / 'app/gradle/qvac-development-workspace.lockfile'
    locked_modules = set()
    for line in lock.read_text(encoding='utf-8').splitlines():
        module, _, configurations = line.partition('=')
        if module != 'empty' and 'releaseRuntimeClasspath' in configurations.split(','):
            locked_modules.add(module)
    reported_modules = {module for module in candidate['runtime_dependencies'] if not module.startswith(':')}
    sdk_module = f"{pin['sdkArtifact']}:{pin['sdkVersion']}"
    if sdk_module not in locked_modules or reported_modules != locked_modules:
        raise ValueError('Receipt dependencies differ from the locked release runtime classpath.')


def qualify(unsigned, manifest, signed, expected, statement, signature, builder_key):
    candidate = apk_candidate.load(manifest, unsigned)
    if candidate['application_id'] != apk_candidate.PUBLIC_PACKAGE or 'signing' in candidate:
        raise ValueError('Expected an unsigned public release receipt.')
    revision = subprocess.check_output(['git', 'rev-parse', '--verify', 'HEAD'], cwd=ROOT, text=True).strip()
    if revision != candidate.get('qboard_revision') or subprocess.check_output(
            ['git', 'status', '--porcelain', '--untracked-files=normal'], cwd=ROOT):
        raise ValueError('Build the unsigned receipt from this clean QBoard revision before qualification.')
    verify_build_inputs(candidate)
    release_authorization.verify(ROOT, unsigned, revision, statement, signature, builder_key)
    digest = apk_candidate.sha256_file(signed)
    signer = verify_signer(signed, expected)
    compare_payloads(unsigned, signed)
    subprocess.run(['zipalign', '-c', '-P', '16', '4', str(signed)], check=True)
    subprocess.run([sys.executable, '-B', str(ROOT / 'tools/check-release.py'), '--public-release', '--artifact', str(signed)], check=True)
    if digest != apk_candidate.sha256_file(signed) or candidate['apk_sha256'] != apk_candidate.sha256_file(unsigned):
        raise ValueError('APK changed during qualification.')
    return apk_candidate.validate(candidate | {'apk_sha256': digest, 'signing': {
        'unsigned_apk_sha256': candidate['apk_sha256'], 'certificate_sha256': signer}})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('unsigned', 'manifest', 'signed', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--signer-sha256', required=True)
    release_authorization.add_arguments(parser)
    args = parser.parse_args()
    if args.output.resolve() in {p.resolve() for p in (args.manifest, args.unsigned, args.signed, args.build_statement, args.build_signature, args.builder_key)}:
        parser.error('Write the signed receipt to a separate file.')
    receipt = qualify(args.unsigned, args.manifest, args.signed, args.signer_sha256,
                      args.build_statement, args.build_signature, args.builder_key)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as stage:
        temporary = Path(stage) / 'receipt.json'
        temporary.write_text(json.dumps(receipt, indent=2) + '\n', encoding='utf-8')
        temporary.replace(args.output)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, KeyError, TypeError, OSError, subprocess.SubprocessError, BadZipFile) as exc:
        sys.exit(f'Signed release qualification failed: {exc}')
