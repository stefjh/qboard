#!/usr/bin/env python3
"""Verify QBoard source inputs, notices and optional Android release artifact."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
from urllib.parse import urlsplit
from zipfile import BadZipFile, ZipFile

import android_manifest


ROOT = Path(__file__).resolve().parents[1]
PUBLIC_ID = android_manifest.PUBLIC_ID
APACHE_SHA256 = 'cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30'

MODEL_CATALOGS = ('qvac-models.json', 'qvac-text-models.json', 'translation-model.json')
MODEL_ASSETS = 'runtime-qvac/src/main/assets/'
PACKAGED_DOCUMENTS = (('LICENSE', 'assets/licenses/QBoard-LICENSE.txt'),
                      ('NOTICE', 'assets/licenses/QBoard-NOTICE.txt'),
                      ('docs/PRIVACY.md', 'assets/privacy.txt'))
MPL_NOTICE_SOURCE = 'runtime-qvac/src/sdk/assets/licenses/QVAC-MPL-NOTICES.txt'
MPL_NATIVE_LIBRARY = re.compile(r'lib(?:qvac__translation-nmtcpp|bare-tls)(?:\.[\w.-]+)?\.so')
APK_NOTICE_FILES = (
    ('app/src/main/assets/licenses/Geist-OFL.txt', 'assets/licenses/Geist-OFL.txt'),
    ('runtime-qvac/src/sdk/assets/licenses/MPL-2.0.txt', 'assets/licenses/MPL-2.0.txt'),
    (MPL_NOTICE_SOURCE, 'assets/licenses/QVAC-MPL-NOTICES.txt'),
)

# Members of the SHA-256 verified qvac-sdk-android-speech AAR.
SDK_DOCUMENTS = {
    'assets/qvac/LICENSE': '115146ca883126909247c429e0691b4f0a6c237e155036a4200cd224215a56df',
    'assets/qvac/NOTICE': '32161a057484a15744458780ef91101a448219cc36c5a8ce829d5c12a911d3a4',
}
GUEST_DOCUMENTS = ('qvac-core-LICENSE.txt', 'qvac-core-NOTICE.txt', 'qvac-guest-NOTICES.txt',
                   'qvac-core-MODIFICATIONS.txt')


def notice_inventory_ok(root):
    resources = ET.fromstring(read(root, 'app/src/main/res/values/notice_documents.xml'))
    def items(name):
        return [item.text for item in resources.findall(f"./string-array[@name='{name}']/item")]
    paths = items('notice_document_paths')
    titles = items('notice_document_titles')
    required = {member for _, member in PACKAGED_DOCUMENTS + APK_NOTICE_FILES}
    required.update(SDK_DOCUMENTS)
    required.update('assets/licenses/' + name for name in GUEST_DOCUMENTS)
    return (len(set(titles)) == len(titles) == len(paths) == len(required)
            and all(t and t.startswith('@string/') for t in titles)
            and {'assets/' + path for path in paths} == required)


def mpl_native_notices_match(notice, native_hashes):
    documented = {}
    for line in notice.decode('utf-8').splitlines():
        fields = line.split()
        if not fields or not MPL_NATIVE_LIBRARY.fullmatch(fields[0]):
            continue
        member = 'lib/arm64-v8a/' + fields[0]
        if member in documented or len(fields) != 2 or not re.fullmatch(r'[0-9a-f]{64}', fields[1]):
            return False
        documented[member] = fields[1]
    actual = {name: digest for name, digest in native_hashes.items()
              if MPL_NATIVE_LIBRARY.fullmatch(name.rsplit('/', 1)[-1])}
    return documented == actual


def distribution_assets_match(root, archive):
    files = json.loads(read(root, 'app/licenses/Geist-provenance.json'))['files']
    font, = [entry for entry in files if entry['file'] == 'font/geist.ttf']
    resource_table = android_manifest.dump('--values', 'resources', archive.filename)
    paths = android_manifest.resource_file_paths(resource_table, 'font/geist', '.ttf')
    if not paths:
        return False
    expected = {**SDK_DOCUMENTS, **dict.fromkeys(paths, font['sha256'])}
    names = archive.namelist()
    for member, digest in expected.items():
        if names.count(member) != 1 or not 0 < archive.getinfo(member).file_size <= 2_000_000:
            return False
        with archive.open(member) as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != digest:
                return False
    return True


def read(root, relative):
    """Reject links and oversized inputs rather than auditing a different tree."""
    path = root / relative
    if (not path.is_file() or path.is_symlink() or not path.resolve().is_relative_to(root.resolve())
            or path.stat().st_size > 1_000_000):
        raise ValueError('Missing or unsafe audit input')
    return path.read_bytes()


def unique_object(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError('Duplicate catalog key')
    return result


def nonempty(value):
    return isinstance(value, str) and bool(value.strip())


def positive(value, limit):
    return type(value) is int and 0 < value <= limit


def artifact_ok(row):
    if not isinstance(row, dict) or not positive(row.get('size'), 2**31):
        return False
    source = row.get('source')
    if not isinstance(source, str) or not isinstance(row.get('sha256'), str):
        return False
    hf = r'https://huggingface[.]co/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/resolve/[a-f0-9]{40}(?:/[A-Za-z0-9_.-]+)+'
    registry = r'registry://s3/qvac_models_compiled/ggml/[A-Za-z0-9_-]+/[0-9]{4}-[0-9]{2}-[0-9]{2}/[A-Za-z0-9_.-]+[.]gguf'
    return (re.fullmatch('[a-f0-9]{64}', row['sha256']) is not None
            and re.fullmatch(f'(?:{hf}|{registry})', source) is not None
            and all(part not in ('.', '..') for part in source.split('/')))


def model_info_ok(model):
    if not isinstance(model, dict) or not all(nonempty(model.get(k)) for k in ('id', 'name', 'description')):
        return False
    if model.get('license') not in ('Apache-2.0', 'MIT', 'CC-BY-4.0'):
        return False
    source = model.get('licenseSource')
    if not nonempty(source) or len(source) > 2048 or any(ord(c) < 32 or c.isspace() for c in source):
        return False
    card = urlsplit(source)
    # Use the portable subset of HTTPS document URLs accepted by Android's URI parser.
    label = r'[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?'
    return bool(source.startswith('https://') and re.fullmatch(rf'{label}(?:[.]{label})*(?::[0-9]+)?', card.netloc)
                and re.fullmatch(r"(?:[A-Za-z0-9._~!$&'()*+,;=:@/-]|%[0-9A-Fa-f]{2})+", card.path)
                and '?' not in source and '#' not in source)


def model_catalog_ids(raw, filename):
    """Check release policy and catalog structure before considering any APK."""
    value = json.loads(raw, object_pairs_hook=unique_object)
    speech = filename == 'qvac-models.json'
    translation = filename == 'translation-model.json'
    if not isinstance(value, dict) or type(value.get('schema')) is not int or value['schema'] != (2 if speech else 1):
        raise ValueError('Unsupported catalog version')
    models = [value] if translation else value['models']
    if not isinstance(models, list) or not models:
        raise ValueError('Empty catalog')
    ids = []
    for model in models:
        if not model_info_ok(model):
            raise ValueError('Invalid model metadata')
        ids.append(model['id'])
        if speech or translation:
            languages = model.get('languages')
            if (not isinstance(languages, list) or not languages or not all(map(nonempty, languages))
                    or len(languages) != len(set(languages))):
                raise ValueError('Invalid languages')
        if translation:
            roles = {'en-model': '.intgemm.alphas.bin', 'xx-model': '.intgemm.alphas.bin',
                     'en-vocab': '.spm', 'xx-vocab': '.spm'}
            files = model['files']
            if (not isinstance(files, list) or len(files) != len(roles) or 'en' not in languages
                    or not all(artifact_ok(f) for f in files) or {f['id']: f['fileSuffix'] for f in files} != roles):
                raise ValueError('Invalid translation pack')
        else:
            if (not artifact_ok(model) or model.get('fileSuffix', '.bin') not in ('.bin', '.gguf')
                    or not nonempty(model.get('engine'))
                    or not positive(model.get('threads'), 2**31 - 1)):
                raise ValueError('Invalid model definition')
            if 'sdkConstant' in model and model['sdkConstant'] is None:
                if (not speech or model['engine'] != 'parakeet-transcription'
                        or model.get('audioEncoding') != 's16le' or model.get('fileSuffix') != '.gguf'
                        or urlsplit(model['source']).netloc != 'huggingface.co'):
                    raise ValueError('Invalid local speech checkpoint')
            elif not nonempty(model.get('sdkConstant')):
                raise ValueError('Missing SDK catalog identity')
            if speech:
                if (model.get('audioEncoding') not in ('s16le', 'f32le')
                        or model.get('languageRouting') not in ('exact', 'automatic', 'englishOrOther')):
                    raise ValueError('Invalid speech routing')
            elif not positive(model.get('contextTokens'), 2**31 - 1):
                raise ValueError('Invalid context limit')
    if len(set(ids)) != len(ids) or (speech and value.get('recommended') not in ids):
        raise ValueError('Invalid model identity')
    return ids


def catalogs_ok(root):
    ids = [model_id for filename in MODEL_CATALOGS
           for model_id in model_catalog_ids(read(root, MODEL_ASSETS + filename), filename)]
    return len(ids) == len(set(ids))


def packaged_source_matches(root, archive, source, member):
    expected = read(root, source)
    return archive.getinfo(member).file_size == len(expected) and archive.read(member) == expected


def sha256(body):
    return hashlib.sha256(body).hexdigest()


def provenance_comparison(root, worker_pin, guest_pin):
    """Compare approved inputs with the current source pins, independently of the APK."""
    receipt = json.loads(read(root, 'docs/release-evidence/package-provenance.json'),
                         object_pairs_hook=unique_object)
    reviewed = dict(receipt['locks'])
    reviewed['guest_worker'] = receipt['core']['workerSha256']
    reviewed['sdk_worker'] = receipt['sdk']['workerSha256']
    current = {directory: sha256(read(root, directory + '/package-lock.json'))
               for directory in ('gradle/qvac-sdk', 'native-guest')}
    current['guest_worker'] = read(root, guest_pin).decode('ascii').strip()
    current['sdk_worker'] = read(root, worker_pin).decode('ascii').strip()
    return {
        'review_schema': receipt['schemaVersion'],
        'different': {
            name: {'reviewed': reviewed.get(name), 'current': current.get(name)}
            for name in sorted(reviewed.keys() | current.keys())
            if reviewed.get(name) != current.get(name)
        },
    }


def guest_attributions_ok(root, archive):
    """Bind notices to the actual worker, lock and recorded attribution evidence.

    A text fragment or self-reported completion flag cannot verify the packaged
    attribution. Bound each original document by byte range and hash, and retain
    unresolved copyright reviews independently from verified source mappings.
    """
    def member(name, limit=5_000_000):
        entry = archive.getinfo('assets/' + name)
        if entry.file_size > limit:
            raise ValueError('Oversized guest attribution')
        return archive.read(entry)

    bundle = member('qboard-native-agent.bundle', 128_000_000)
    inventory = json.loads(member('licenses/qvac-guest-inventory.json'))
    if inventory.get('schemaVersion') != 2 or inventory.get('bundleSha256') != sha256(bundle):
        return False
    # bare-bundle v0 stores the bounded JSON-header length before its first LF.
    # Inspect only this package index; no guest JavaScript is executed by audit.
    prefix = bundle.split(b'\n', 1)[0]
    if not re.fullmatch(rb'[0-9]{1,9}', prefix):
        return False
    header_size = int(prefix)
    if not 0 < header_size <= 5_000_000 or len(prefix) + header_size > len(bundle):
        return False
    header = json.loads(bundle[len(prefix):len(prefix) + header_size])
    if type(header.get('version')) is not int or header['version'] != 0 or not isinstance(header.get('files'), dict):
        return False
    roots = set()
    total_length = 0
    for filename, info in header['files'].items():
        if not isinstance(filename, str) or not filename.startswith('/') or any(part in ('.', '..', '') for part in filename[1:].split('/')):
            return False
        if (not isinstance(info, dict) or type(info.get('length')) is not int or info['length'] < 0 or
                type(info.get('offset')) is not int or info['offset'] != total_length):
            return False
        total_length += info['length']
        before, marker, tail = filename.rpartition('/node_modules/')
        if marker:
            parts = tail.split('/')
            count = 2 if parts[0].startswith('@') else 1
            if len(parts) <= count:
                return False
            roots.add((before + marker + '/'.join(parts[:count]))[1:])
    if len(prefix) + header_size + total_length != len(bundle):
        return False
    packages = inventory.get('packages')
    if not isinstance(packages, list) or {p['lockPath'] for p in packages} != roots or len(packages) != len(roots):
        return False
    if inventory.get('linkedNativeAddons') != sorted(header.get('addons', [])):
        return False
    lock = json.loads(read(root, 'native-guest/package-lock.json'))['packages']
    provenance = json.loads(read(root, 'native-guest/licenses/provenance.json'))
    if provenance.get('schemaVersion') != 2:
        return False
    reviewed = {(row['package'], row['version']): row for row in provenance['packages']}
    canonical = {row['sha256']: row for row in provenance['canonicalLicenses']}
    derived = {row['id']: row for row in provenance['derivedAttributions']}
    payload = member('licenses/qvac-guest-NOTICES.txt', 20_000_000)
    assets = inventory['assetSha256']
    for name in ('qvac-core-LICENSE.txt', 'qvac-core-NOTICE.txt', 'qvac-core-MODIFICATIONS.txt', 'qvac-guest-NOTICES.txt'):
        if assets.get(name) != sha256(member('licenses/' + name, 20_000_000)):
            return False
    pin = json.loads(read(root, 'gradle/native-guest.json'))
    if not any(package['package'] == pin['corePackage'] for package in packages):
        return False
    if (assets['qvac-core-LICENSE.txt'] != pin['coreLicenseSha256'] or
            assets['qvac-core-NOTICE.txt'] != pin['coreNoticeSha256'] or
            pin['compatibilityPatch'].encode() not in member('licenses/qvac-core-MODIFICATIONS.txt')):
        return False

    def document_ok(document):
        location = document['noticeRange']
        start, size = location['offset'], location['length']
        return (type(start) is int and type(size) is int and start >= 0 and size > 0 and
                start + size <= len(payload) and sha256(payload[start:start + size]) == document['sha256'])

    def notice_identities(record):
        return [(n['file'], n['sha256']) for n in record['upstreamNotices']]

    used_canonical, used_derived, pending = set(), set(), []
    for package in packages:
        entry = lock[package['lockPath']]
        manifest_info = header['files']['/' + package['lockPath'] + '/package.json']
        manifest_start = len(prefix) + header_size + manifest_info['offset']
        manifest = json.loads(bundle[manifest_start:manifest_start + manifest_info['length']])
        if any(manifest.get(field) != package.get(target) for field, target in
               (('name', 'package'), ('version', 'version'), ('license', 'licenseDeclared'))):
            return False
        if (entry['version'] != package['version'] or entry['integrity'] != package['integrity'] or
                entry.get('license') != package['licenseDeclared']):
            return False
        if not all(document_ok(doc) for doc in package['upstreamNotices']):
            return False
        disposition = package['reviewDisposition']
        if disposition['status'].startswith('awaiting-'):
            pending.append(package['lockPath'])
        known = reviewed.get((package['package'], package['version']))
        if known:
            if any(package.get(key) != known.get(key) for key in
                   ('sourceVerified', 'sourceEvidence', 'licenseDeclared', 'derivedAttributions', 'reviewDisposition')):
                return False
            if known.get('sourceVerified') and known['sourceEvidence']['npmIntegrity'] != entry['integrity']:
                return False
            if notice_identities(known) != notice_identities(package):
                return False
            if notice := known.get('attributionNotice'):
                section = (f"===== {package['package']} {package['version']} / {package['licenseDeclared']} =====\n"
                           f"{notice}\n")
                if section.encode('utf-8') not in payload:
                    return False
            expected_refs = [row['sha256'] for row in canonical.values() if row['license'] == known.get('canonicalLicense')]
            if package['canonicalLicenseRefs'] != expected_refs:
                return False
            source = known.get('sourceEvidence') or {}
            if 'manifestAuthor' in source:
                author = source['manifestAuthor']
                license_id = known.get('canonicalLicense')
                if not author or author != manifest.get('author') or not expected_refs or license_id != entry['license']:
                    return False
                text = (f"===== {package['package']} {package['version']} / {license_id} =====\n"
                        f"The upstream package lists {author} as its author.\n"
                        f"{source['repository']}/tree/{source['verifiedSourceCommit']}\n"
                        f"See the “Canonical {license_id} license terms” section.\n")
                if text.encode('utf-8') not in payload:
                    return False
        elif package.get('sourceVerified') is not False or package.get('sourceEvidence') is not None:
            return False
        elif disposition['status'] != ('upstream-documents-preserved' if package['upstreamNotices']
                                       else 'awaiting-attribution-review'):
            return False
        for identifier in package['derivedAttributions']:
            attribution = derived[identifier]
            if (attribution['package'] != package['package'] or attribution['version'] != package['version'] or
                    attribution.get('reconstructedBytesMatch') is not True):
                return False
            info = header['files']['/' + package['lockPath'] + '/' + attribution['reconstructedFile']]
            start = len(prefix) + header_size + info['offset']
            if sha256(bundle[start:start + info['length']]) != attribution['reconstructedSha256']:
                return False
        used_canonical.update(package['canonicalLicenseRefs'])
        used_derived.update(package['derivedAttributions'])
        if package['package'] == pin['corePackage'] and package.get('qboardModification') != pin['compatibilityPatch']:
            return False
    if inventory.get('attributionReviewPending') != pending:
        return False
    if {row['sha256'] for row in inventory['canonicalLicenses']} != used_canonical or len(inventory['canonicalLicenses']) != len(used_canonical):
        return False
    if {row['id'] for row in inventory['derivedAttributions']} != used_derived or len(inventory['derivedAttributions']) != len(used_derived):
        return False
    for rows, expected, key in ((inventory['canonicalLicenses'], canonical, 'sha256'),
                                 (inventory['derivedAttributions'], derived, 'id')):
        for document in rows:
            original = expected[document[key]]
            if not document_ok(document) or sha256(read(root, 'native-guest/licenses/' + original['file'])) != document['sha256']:
                return False
            if any(document.get(field) != value for field, value in original.items() if field != 'file'):
                return False
    return True


def public_manifest_matches(root, artifact):
    version = android_manifest.release_version(read(root, 'gradle.properties').decode())
    return android_manifest.matches(artifact, *version, root / 'gradle/release-workers.properties')


def reviewed_native_hashes(root):
    """Reconstruct this Desktop candidate's reviewed inventory independently of the supplied APK."""
    directory = 'docs/release-evidence/'
    previous_name = 'rc3-native-origins.json'
    previous = read(root, directory + previous_name)
    delta = json.loads(read(root, directory + 'dev-chat-reuse-native-delta.json'))
    if delta['previous_inventory'] != previous_name or sha256(previous) != delta['previous_inventory_sha256']:
        raise ValueError('Native inventory baseline mismatch')

    def index(rows):
        hashes = {}
        for row in rows:
            name, digest = row['path'], row['sha256']
            if name in hashes or not re.fullmatch(r'[0-9a-f]{64}', digest):
                raise ValueError('Invalid native inventory entry')
            hashes[name] = digest
        return hashes

    expected = index(json.loads(previous)['libraries'])
    for name in delta['removed']:
        del expected[name]
    added = index(delta['added'])
    if len(expected) != delta['matching_previous'] or added.keys() & expected.keys():
        raise ValueError('Native inventory delta mismatch')
    expected.update(added)
    if not expected or len(expected) != delta['native_count']:
        raise ValueError('Incomplete native inventory')
    return expected


def audit(root, artifact=None, public_release=False):
    root = Path(root)
    checks = []

    def check(name, operation):
        try:
            passed = operation() is True
        except (OSError, ValueError, TypeError, KeyError, AttributeError, ET.ParseError, subprocess.TimeoutExpired, BadZipFile):
            passed = False
        checks.append({'check': name, 'passed': passed})

    if public_release:
        check('public_release_artifact_supplied', lambda: artifact is not None)

    spec = importlib.util.spec_from_file_location('qboard_apk_audit', Path(__file__).with_name('apk-audit.py'))
    apk_audit = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(apk_audit)
    worker_pin = 'docs/release-evidence/sdk-worker.sha256'
    check('reviewed_sdk_worker_pin', lambda: apk_audit.valid_worker_pin(read(root, worker_pin)))
    guest_pin = 'docs/release-evidence/guest-worker.sha256'
    check('reviewed_guest_worker_pin', lambda: apk_audit.valid_worker_pin(read(root, guest_pin)))
    evidence = {}

    def matching_provenance():
        comparison = provenance_comparison(root, worker_pin, guest_pin)
        evidence['provenance'] = comparison
        return comparison['review_schema'] == 1 and not comparison['different']

    check('provenance_matches_inputs', matching_provenance)
    check('notice_documents', lambda: notice_inventory_ok(root))
    check('apache_license', lambda: hashlib.sha256(read(root, 'LICENSE')).hexdigest() == APACHE_SHA256)
    for source, member in PACKAGED_DOCUMENTS:
        check('packaged_' + source, lambda source=source, member=member:
              read(root, source) == read(root, 'app/src/main/' + member))
    check('public_identity_declared', lambda: PUBLIC_ID.encode() in read(root, 'app/build.gradle.kts'))
    for filename, limit in (('title.txt', 50), ('short_description.txt', 80), ('full_description.txt', 4000)):
        check('listing_' + filename, lambda filename=filename, limit=limit:
              0 < len(read(root, 'fastlane/metadata/android/en-US/' + filename).decode().strip()) <= limit)
    check('qualified_model_catalogs', lambda: catalogs_ok(root))
    check('mpl_source_notices', lambda: b'277df452a2a8f6c2083899e3ac62056fb704836e' in read(
        root, MPL_NOTICE_SOURCE) and b'Mozilla Public License' in read(
        root, 'runtime-qvac/src/sdk/assets/licenses/MPL-2.0.txt'))

    artifact_result = None
    if artifact is not None:
        try:
            artifact_result = apk_audit.inspect(artifact)
            with Path(artifact).open('rb') as stream:
                artifact_result['sha256'] = hashlib.file_digest(stream, 'sha256').hexdigest()
            native_hashes = apk_audit.native_hashes(artifact_result)

            def reviewed_native_payload():
                diff = apk_audit.native_difference(reviewed_native_hashes(root), native_hashes)
                artifact_result['native_inventory_comparison'] = diff
                return diff['native_match']
            check('artifact_reviewed_native_payload', reviewed_native_payload)
            check('artifact_mpl_native_notices_match', lambda: mpl_native_notices_match(
                read(root, MPL_NOTICE_SOURCE), native_hashes))
            check('artifact_has_no_ffmpeg', lambda: not artifact_result['ffmpeg_files'])
            check('artifact_public_manifest', lambda: public_manifest_matches(root, artifact))
            with ZipFile(artifact) as archive:
                check('artifact_reviewed_sdk_worker', lambda: apk_audit.worker_matches(
                    archive, apk_audit.SDK_WORKER, read(root, worker_pin)))
                check('artifact_reviewed_guest_worker', lambda: apk_audit.worker_matches(
                    archive, apk_audit.GUEST_WORKER, read(root, guest_pin)))
                check('artifact_reviewed_prompt_frames', lambda: apk_audit.worker_matches(
                    archive, 'assets/qboard-prompt-frames.json', read(root, 'docs/release-evidence/prompt-frames.sha256')))
                check('artifact_both_runtime_workers', lambda: all(archive.getinfo(path).file_size > 0 for path in (
                    apk_audit.SDK_WORKER, 'assets/qboard-native-agent.bundle')))
                check('artifact_sdk_notices_and_font', lambda: distribution_assets_match(root, archive))
                for source, member in PACKAGED_DOCUMENTS + APK_NOTICE_FILES:
                    check('artifact_' + source, lambda source=source, member=member:
                          packaged_source_matches(root, archive, source, member))
                for filename in MODEL_CATALOGS:
                    check('artifact_catalog_' + filename, lambda filename=filename:
                          packaged_source_matches(root, archive, MODEL_ASSETS + filename, 'assets/' + filename))
                if 'assets/qboard-native-agent.bundle' in archive.namelist():
                    def guest_notice(name):
                        member = 'assets/licenses/' + name
                        if archive.getinfo(member).file_size > 1_000_000:
                            raise ValueError('Oversized guest attribution')
                        return archive.read(member)
                    pin = json.loads(read(root, 'gradle/native-guest.json'))
                    check('artifact_core_license', lambda: sha256(guest_notice('qvac-core-LICENSE.txt')) == pin['coreLicenseSha256'])
                    check('artifact_core_notice', lambda: sha256(guest_notice('qvac-core-NOTICE.txt')) == pin['coreNoticeSha256'])
                    check('artifact_core_modifications', lambda: pin['compatibilityPatch'].encode() in guest_notice('qvac-core-MODIFICATIONS.txt'))
                    check('artifact_guest_attributions', lambda: guest_attributions_ok(root, archive))
                    if public_release:
                        inventory_member = 'assets/licenses/qvac-guest-inventory.json'
                        inventory_pin = 'docs/release-evidence/guest-inventory.sha256'
                        check('public_guest_inventory_matches_review', lambda: apk_audit.worker_matches(
                            archive, inventory_member, read(root, inventory_pin)))

                        def resolved_guest_attributions():
                            inventory_bytes = guest_notice('qvac-guest-inventory.json')
                            pending = json.loads(inventory_bytes)['attributionReviewPending']
                            evidence['guest_inventory'] = {
                                'reviewed_sha256': read(root, inventory_pin).decode('ascii').strip(),
                                'apk_sha256': sha256(inventory_bytes),
                                'pending_attributions': pending,
                            }
                            return pending == []

                        check('public_guest_attributions_resolved', resolved_guest_attributions)

        except (OSError, ValueError, RuntimeError, BadZipFile):
            checks.append({'check': 'readable_artifact', 'passed': False})
    return {'checks': checks, 'passed': all(row['passed'] for row in checks), 'artifact': artifact_result,
            'evidence': evidence}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=ROOT)
    parser.add_argument('--artifact', type=Path, help='Also verify the final APK contents and manifest')
    parser.add_argument('--public-release', action='store_true', help='Require resolved guest distribution reviews')
    args = parser.parse_args(argv)
    if args.public_release and args.artifact is None:
        parser.error('--public-release requires --artifact')
    result = audit(args.root, args.artifact, args.public_release)
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0 if result['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
