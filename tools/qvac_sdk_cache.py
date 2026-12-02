"""Verified, content-addressed inputs for the reviewed QVAC source build."""
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SPEC = json.loads((ROOT / 'gradle/qvac-development.json').read_text())
PACKAGE_DIR = Path('packages/sdk-kotlin')
REPOSITORY_DIR = Path('build/maven-repository')
SCHEMA = 'qboard-qvac-sdk-cache-1'
SHA256 = re.compile(r'[0-9a-f]{64}')
# The old marker did not record the NDK or artifact recipe. Admit it only for
# the original reviewed recipe; a same-version toolchain/profile upgrade stages
# a new candidate instead of accidentally picking old native bits.
LEGACY_RECIPE = 'd75a6176ba6a94317d4bdcef0f6f019dcbc4af09742c0d50c3a4ead33dddc314'


def digest_json(value):
    content = json.dumps(value, sort_keys=True, separators=(',', ':')).encode()
    return hashlib.sha256(content).hexdigest()


def recipe(spec):
    return digest_json({'cache_schema': SCHEMA, 'development_spec': spec})


def pointer(cache, spec):
    return cache / 'pins' / f'{recipe(spec)}.json'


def inventory(root):
    """Hash the entire repository, including metadata Gradle can consume."""
    if not root.is_dir() or root.is_symlink():
        raise ValueError('SDK artifact directory is missing or is a symlink')
    checksums = {}
    for file in sorted(root.rglob('*')):
        if file.is_symlink():
            raise ValueError('SDK artifacts must be regular files')
        if file.is_dir():
            continue
        if not file.is_file():
            raise ValueError('SDK artifacts must be regular files')
        with file.open('rb') as source:
            digest = hashlib.file_digest(source, 'sha256').hexdigest()
        checksums[file.relative_to(root).as_posix()] = digest
    return checksums


def is_android_artifact_set(checksums, spec):
    group, artifact = spec['sdkArtifact'].split(':')
    version = spec['sdkVersion']
    return f'{group.replace(".", "/")}/{artifact}/{version}/{artifact}-{version}.aar' in checksums


def checked_metadata(path):
    if not path.is_file() or path.is_symlink() or path.stat().st_size > 1_000_000:
        raise ValueError('SDK cache metadata is missing or unsafe')
    value = json.loads(path.read_text())
    if not isinstance(value, dict):
        raise ValueError('SDK cache metadata is invalid')
    return value


@dataclass(frozen=True)
class VerifiedSdk:
    repository: Path
    spec: dict
    artifact_digest: str
    origin: str

    def build_info(self):
        return {'repository_dir': str(self.repository),
                'source_revision': self.spec['revision'], 'sdk_version': self.spec['sdkVersion'],
                'sdk_coordinate': f"{self.spec['sdkArtifact']}:{self.spec['sdkVersion']}",
                'artifact_set_sha256': self.artifact_digest, 'cache_origin': self.origin}


def contained(cache, path):
    if not path.resolve().is_relative_to(cache.resolve()):
        raise ValueError('SDK artifacts escape the development cache')
    return path


def verify_candidate(directory, key, spec):
    if not isinstance(key, str) or not SHA256.fullmatch(key) or directory.is_symlink():
        raise ValueError('SDK candidate identity is invalid')
    data = checked_metadata(directory / 'manifest.json')
    if data.get('schema') != SCHEMA or data.get('recipe') != recipe(spec) or digest_json(data) != key:
        raise ValueError('SDK candidate does not match the selected build recipe')
    repository = directory / 'repository'
    repo_files = inventory(repository)
    # The AAR inventory covers the bundled libraries. Raw addon copies from
    # older candidates are not resolved by the v1 build.
    if not is_android_artifact_set(repo_files, spec) or data.get('repository') != repo_files:
        raise ValueError('SDK candidate artifact bytes or inventory differ')
    return VerifiedSdk(repository, spec, digest_json(repo_files), 'candidate')


def verify_legacy(cache, spec):
    """Read the existing reviewed cache for upgrades without an SDK rebuild."""
    if recipe(spec) != LEGACY_RECIPE:
        raise ValueError('Legacy SDK cache cannot establish this build recipe')
    data = checked_metadata(cache / 'ready.json')
    if data.get('source_revision') != spec['revision'] or data.get('sdk_version') != spec['sdkVersion']:
        raise ValueError('SDK development provenance differs')
    if data.get('profile') != spec['workerProfile']:
        raise ValueError('SDK worker profile differs')
    package = cache / 'source' / PACKAGE_DIR
    repository = contained(cache, package / REPOSITORY_DIR)
    repo_files = inventory(repository)
    if not is_android_artifact_set(repo_files, spec):
        raise ValueError('SDK runtime AAR is missing')
    if data.get('sha256') != repo_files:
        raise ValueError('Legacy SDK repository artifact bytes or inventory differ')
    return VerifiedSdk(repository, spec, digest_json(repo_files), 'legacy')


def selected_candidate(cache, spec):
    selected = pointer(cache, spec)
    if not selected.exists() and not selected.is_symlink():
        return None
    key = checked_metadata(contained(cache, selected)).get('candidate')
    if not isinstance(key, str) or not SHA256.fullmatch(key):
        raise ValueError('SDK candidate pointer is invalid')
    return contained(cache, cache / 'candidates' / key)


def repository_path(cache, spec=SPEC):
    """Locate the exclusive Maven repository even before the first SDK preparation."""
    cache = Path(cache).resolve()
    candidate = selected_candidate(cache, spec)
    if candidate is not None:
        return contained(cache, candidate / 'repository')
    return contained(cache, cache / 'source' / PACKAGE_DIR / REPOSITORY_DIR)


def verify(cache, spec=SPEC):
    cache = Path(cache).resolve()
    candidate = selected_candidate(cache, spec)
    if candidate is not None:
        return verify_candidate(candidate, candidate.name, spec)
    return verify_legacy(cache, spec)


def publish(cache, staged, spec, toolchain):
    """Publish content first; the previous selection lives until atomic activation."""
    repository = inventory(staged / 'repository')
    metadata = {'schema': SCHEMA, 'recipe': recipe(spec), 'toolchain': toolchain,
                'repository': repository}
    key = digest_json(metadata)
    (staged / 'manifest.json').write_text(json.dumps(metadata, indent=2, sort_keys=True) + '\n')
    verify_candidate(staged, key, spec)
    destination = contained(cache, cache / 'candidates' / key)
    destination.parent.mkdir(parents=True, exist_ok=True)
    if not destination.exists():
        try:
            staged.rename(destination)
        except OSError:
            # Another preparation may have just installed the same bytes.
            if not destination.exists():
                raise
    result = verify_candidate(destination, key, spec)
    selected = contained(cache, pointer(cache, spec))
    selected.parent.mkdir(parents=True, exist_ok=True)
    temp = None
    try:
        with tempfile.NamedTemporaryFile('w', dir=selected.parent, delete=False) as stream:
            temp = Path(stream.name)
            json.dump({'candidate': key}, stream)
            stream.write('\n')
            stream.flush()
            os.fsync(stream.fileno())
        temp.replace(selected)
    finally:
        if temp is not None:
            temp.unlink(missing_ok=True)
    return result
