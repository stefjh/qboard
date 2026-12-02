"""Freeze SDK acquisition separately from runtime and publication approval.

The SDK commit alone does not freeze npm ranges or its late platform-package
installer. These reviewed inputs make both paths explicit without teaching the
keyboard anything about npm, caches or vendor build scripts.
"""
import base64
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
from urllib.parse import urlsplit


def checked_file(root, entry):
    """Reject drift and links rather than recording today's bytes as trusted."""
    if not isinstance(entry, dict) or set(entry) != {'path', 'sha256'}:
        raise ValueError('Invalid reviewed SDK input')
    if not isinstance(entry['path'], str) or not isinstance(entry['sha256'], str):
        raise ValueError('Invalid reviewed SDK input identity')
    relative = Path(entry['path'])
    if relative.is_absolute() or '..' in relative.parts:
        raise ValueError('SDK input must be project relative')
    path = root / relative
    if (path.is_symlink() or not path.is_file() or not path.resolve().is_relative_to(root.resolve())
            or path.stat().st_size > 5_000_000):
        raise ValueError('Missing or unsafe SDK build input')
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != entry['sha256']:
        raise ValueError('Reviewed SDK build input changed')
    return path, data


def strong_integrity(value):
    if not isinstance(value, str):
        return False
    match = re.fullmatch(r'sha(256|512)-([A-Za-z0-9+/]+={0,2})', value)
    if not match:
        return False
    try:
        return len(base64.b64decode(match[2], validate=True)) == int(match[1]) // 8
    except ValueError:
        return False


@dataclass(frozen=True)
class SdkBuildInputs:
    manifest: bytes
    lock: bytes
    patch: bytes
    upstream_files: tuple
    locked_packages: int

    @property
    def receipt(self):
        return {'schema': 'qboard-sdk-npm-inputs-1', 'locked_packages': self.locked_packages,
                **{name + '_sha256': hashlib.sha256(getattr(self, name)).hexdigest()
                   for name in ('manifest', 'lock', 'patch')}}

    def stage(self, source):
        """Patch only the exact source revision, inside the disposable checkout."""
        for relative, expected in self.upstream_files:
            file = source / relative
            if file.is_symlink() or hashlib.sha256(file.read_bytes()).hexdigest() != expected:
                raise ValueError('SDK preparation patch does not match upstream source')
        # The checkout can take time to fetch. Keep the bytes checked at admission,
        # rather than rereading an edited lock while claiming its old receipt.
        with tempfile.TemporaryDirectory(prefix='qboard-sdk-inputs-') as directory:
            patch = Path(directory) / 'locked-install.patch'
            patch.write_bytes(self.patch)
            subprocess.run(['git', '-C', str(source), 'apply', '--check', str(patch)], check=True)
            subprocess.run(['git', '-C', str(source), 'apply', str(patch)], check=True)
        package = source / 'packages/sdk-kotlin'
        (package / 'package.json').write_bytes(self.manifest)
        (package / 'package-lock.json').write_bytes(self.lock)


def reviewed_inputs(root, spec):
    """Require a whole frozen resolution; integrity does not imply FLOSS approval."""
    config = spec.get('npmInputs')
    if not isinstance(config, dict) or set(config) != {'manifest', 'lock', 'patch', 'upstreamFiles'}:
        raise ValueError('The SDK recipe needs reviewed npm inputs')
    paths, contents = {}, {}
    for name in ('manifest', 'lock', 'patch'):
        paths[name], contents[name] = checked_file(root, config[name])
    manifest, lock = json.loads(contents['manifest']), json.loads(contents['lock'])
    if (manifest.get('private') is not True or manifest.get('version') != spec['sdkVersion']
            or manifest.get('dependencies', {}).get('@qvac/sdk') != spec['sdkVersion']
            or lock.get('lockfileVersion') != 3 or not isinstance(lock.get('packages'), dict)):
        raise ValueError('SDK npm manifest or lock identity differs')
    packages = lock['packages']
    direct = packages.get('', {})
    for field in ('name', 'version', 'dependencies', 'devDependencies', 'optionalDependencies'):
        if manifest.get(field) != direct.get(field):
            raise ValueError('SDK manifest and npm lock differ')
    if any(manifest.get('overrides', {}).get(name) != version for name, version in spec.get('npmOverrides', {}).items()):
        raise ValueError('SDK security override differs from the reviewed recipe')
    for name, package in packages.items():
        if not name:
            continue
        if not isinstance(package, dict) or package.get('link') or not strong_integrity(package.get('integrity')):
            raise ValueError('SDK dependency lacks immutable registry integrity')
        source = urlsplit(package.get('resolved', ''))
        if (source.scheme != 'https' or source.hostname != 'registry.npmjs.org'
                or source.username is not None or source.password is not None
                or not source.path.endswith('.tgz') or source.query or source.fragment):
            raise ValueError('SDK dependency has an unreviewed acquisition origin')
    # npm ci checks these too, but a verified preparation receipt must not claim
    # the requested SDK/security versions if its resolved graph says otherwise.
    for name, version in manifest.get('dependencies', {}).items():
        if packages.get('node_modules/' + name, {}).get('version') != version:
            raise ValueError('Resolved SDK dependency differs from its exact requirement')
    for name, version in spec.get('npmOverrides', {}).items():
        selected = [value.get('version') for key, value in packages.items()
                    if key.endswith('/node_modules/' + name) or key == 'node_modules/' + name]
        if not selected or any(value != version for value in selected):
            raise ValueError('Resolved SDK security override differs')
    upstream = config['upstreamFiles']
    if not isinstance(upstream, dict) or not upstream:
        raise ValueError('SDK patch needs upstream source identities')
    for name, digest in upstream.items():
        relative = Path(name)
        if (not name.startswith('packages/sdk-kotlin/') or relative.is_absolute()
                or '..' in relative.parts or not re.fullmatch('[a-f0-9]{64}', digest)):
            raise ValueError('Invalid upstream SDK source identity')
    patch = contents['patch'].decode()
    # Only unified text patches are part of this recipe. Git's rename-only and
    # mode/binary sections can change files without ---/+++ headers to inspect.
    if re.search(r'^(?:diff |rename |copy |similarity index |dissimilarity index |'
                 r'new file mode |deleted file mode |old mode |new mode |index |'
                 r'GIT binary patch|Binary files )', patch, re.MULTILINE):
        raise ValueError('Extended Git patches are not reviewed SDK inputs')
    before = re.findall(r'^--- (.+)$', patch, re.MULTILINE)
    after = re.findall(r'^\+\+\+ (.+)$', patch, re.MULTILINE)
    if (not before or any(not name.startswith('a/') for name in before)
            or any(not name.startswith('b/') for name in after)
            or [name[2:] for name in before] != [name[2:] for name in after]
            or not {name[2:] for name in before}.issubset(upstream)):
        raise ValueError('SDK patch touches unreviewed source paths')
    return SdkBuildInputs(**contents, upstream_files=tuple(sorted(upstream.items())),
                          locked_packages=len(packages) - 1)
