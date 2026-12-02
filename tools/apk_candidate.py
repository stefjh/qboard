"""Validate APK identity and release evidence against the supplied artifact."""
import hashlib
import json
import re

PUBLIC_PACKAGE = 'io.github.stefjh.qboard'
IME_CLASS = 'org.example.qvackeyboard.capture.LocalSpeechInputMethodService'
LOCAL = 'local-inference'
WORKSPACE = 'workspace-agent'
CAPABILITIES = frozenset((LOCAL, WORKSPACE))
SDK_FIELDS = frozenset(('source_revision', 'sdk_version', 'artifact_set_sha256', 'cache_origin'))
FIELDS = frozenset(('schema', 'application_id', 'ime_component', 'version_code', 'version_name',
                    'apk_sha256', 'capabilities'))
EVIDENCE_FIELDS = frozenset(('build_type', 'runtime_dependencies'))
BASE_MODULES = frozenset((':app', ':core', ':workflows', ':platform-android', ':runtime-qvac'))
WORKSPACE_MODULES = frozenset((':runtime-peer', ':workspace-qr-android'))


def sha256_file(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def token(value, pattern):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def validate(value):
    if not isinstance(value, dict):
        raise ValueError('Invalid candidate identity.')
    capabilities = value.get('capabilities')
    if (not isinstance(capabilities, list) or not all(isinstance(item, str) for item in capabilities)
            or len(capabilities) != len(CAPABILITIES) or set(capabilities) != CAPABILITIES):
        raise ValueError('Public releases require local inference and workspace drafting.')
    expected_fields = FIELDS | EVIDENCE_FIELDS | {'sdk', 'qboard_revision'}
    if not token(value.get('qboard_revision'), r'[0-9a-f]{40}'):
        raise ValueError('Build the release receipt from an identified Git revision.')
    if 'signing' in value:
        signing = value['signing']
        if (not isinstance(signing, dict)
                or signing.keys() != {'unsigned_apk_sha256', 'certificate_sha256'}
                or not all(token(item, r'[0-9a-f]{64}') for item in signing.values())
                or signing['unsigned_apk_sha256'] == value.get('apk_sha256')):
            raise ValueError('Invalid signed APK evidence.')
        expected_fields = expected_fields | {'signing'}
    version_code = value.get('version_code')
    if (value.keys() != expected_fields or value.get('schema') != 'qboard-apk-candidate-1'
            or value.get('application_id') != PUBLIC_PACKAGE or value.get('ime_component') != PUBLIC_PACKAGE + '/' + IME_CLASS
            or type(version_code) is not int or version_code <= 0
            or not token(value.get('version_name'), r'[A-Za-z0-9_.+-]{1,64}')
            or not token(value.get('apk_sha256'), r'[0-9a-f]{64}')):
        raise ValueError('Invalid candidate identity.')
    sdk = value['sdk']
    if (not isinstance(sdk, dict) or sdk.keys() != SDK_FIELDS
            or not token(sdk.get('source_revision'), r'[0-9a-f]{40}')
            or not token(sdk.get('sdk_version'), r'[A-Za-z0-9_.+-]{1,64}')
            or not token(sdk.get('artifact_set_sha256'), r'[0-9a-f]{64}')
            or sdk.get('cache_origin') not in ('candidate', 'legacy')):
        raise ValueError('Invalid candidate SDK provenance.')
    if value.get('build_type') != 'release':
        raise ValueError('Invalid candidate build type.')
    graph = value['runtime_dependencies']
    if (not isinstance(graph, list) or not 1 <= len(graph) <= 500
            or any(not token(item, r'(?::[a-z][a-z0-9-]*|[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]{1,64})') for item in graph)
            or graph != sorted(set(graph))):
        raise ValueError('Invalid candidate dependency graph.')
    modules = {item for item in graph if item.startswith(':')}
    expected_modules = BASE_MODULES | WORKSPACE_MODULES
    sdk_modules = [item for item in graph if item.startswith('io.tether:')]
    if (modules != expected_modules or any(item.startswith(('com.squareup.okhttp3:',
            'com.google.firebase:', 'com.google.android.gms:')) for item in graph)
            or not sdk_modules or any(item.rsplit(':', 1)[1] != sdk['sdk_version'] for item in sdk_modules)):
        raise ValueError('Candidate dependencies differ from its capabilities.')
    return value


def load(path, apk):
    if not path.is_file() or path.is_symlink() or path.stat().st_size > 131072:
        raise ValueError('Build matching candidate evidence first: :app:writeReleaseCandidateManifest.')
    try:
        with path.open(encoding='utf-8') as source:
            data = validate(json.load(source))
    except (UnicodeError, json.JSONDecodeError):
        raise ValueError('Invalid candidate manifest.') from None
    if not apk.is_file() or sha256_file(apk) != data['apk_sha256']:
        raise ValueError('Candidate manifest does not match this APK; rebuild the evidence from the desired configuration.')
    return data
