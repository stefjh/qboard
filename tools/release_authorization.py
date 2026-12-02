"""Verify the protected builder's authorization of a complete unsigned APK before signing."""
import argparse
from datetime import datetime, timedelta, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

from apk_candidate import sha256_file

ROOT = Path(__file__).resolve().parents[1]
INVENTORIES = ('native-guest/package-lock.json', 'workspace-agent/package-lock.json',
               'gradle/qvac-sdk/package-lock.json', 'gradle/verification-metadata.xml',
               'app/gradle/qvac-development-workspace.lockfile')
CATEGORIES = ('malware_advisories', 'reviewed_advisories', 'unreviewed_advisories')


def source_revision(root):
    if subprocess.check_output(['git', 'status', '--porcelain', '--untracked-files=normal'], cwd=root):
        raise ValueError('Build authorization requires a clean release checkout.')
    return subprocess.check_output(['git', 'rev-parse', '--verify', 'HEAD'], cwd=root, text=True).strip()


def build_subject(root, unsigned, revision):
    return {'schema': 'qboard-protected-build-1', 'revision': revision,
            'unsigned_apk_sha256': sha256_file(unsigned),
            'inventory_sha256': {path: sha256_file(root / path) for path in INVENTORIES}}


def verify(root, unsigned, revision, statement, signature, builder_key):
    # Parse the very bytes that OpenSSL verifies. The key must come from the signing environment.
    data = statement.read_bytes()
    if len(data) > 2 * 1024 * 1024:
        raise ValueError('Build statement is too large.')
    subprocess.run(['openssl', 'dgst', '-sha256', '-verify', str(builder_key.resolve()),
                    '-signature', str(signature.resolve())], input=data, capture_output=True, check=True)
    record = json.loads(data)
    for field, expected in build_subject(root, unsigned, revision).items():
        if record.get(field) != expected:
            raise ValueError(f'Protected build statement disagrees on {field}.')
    at = datetime.fromisoformat(record['checked_at'])
    if at.utcoffset() is None or not timedelta(0) <= datetime.now(timezone.utc) - at <= timedelta(days=1):
        raise ValueError('Dependency review must be within the preceding 24 hours.')
    findings = set()
    for category in CATEGORIES:
        rows = record.get(category)
        if not isinstance(rows, dict) or any(not re.fullmatch(r'GHSA-[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{4}', k)
                                              for k in rows):
            raise ValueError(f'Missing or malformed advisory results for {category}.')
        findings.update(rows)
    exposure = record.get('exposure')
    if not isinstance(exposure, dict) or set(exposure) != {'packaged_workers', 'android_runtime', 'other_pinned_inputs'}:
        raise ValueError('Missing advisory results by exposure.')
    for category in CATEGORIES:
        merged = {}
        for scoped in exposure.values():
            if not isinstance(scoped, dict) or not isinstance(scoped.get(category), dict):
                raise ValueError('Incomplete scoped advisory results.')
            merged.update(scoped[category])
        if merged != record[category]:
            raise ValueError('Scoped advisory results disagree with the release summary.')
    decisions = record.get('accepted_findings')
    if not isinstance(decisions, dict) or set(decisions) != findings or any(
            not isinstance(reason, str) or not reason.strip() for reason in decisions.values()):
        raise ValueError('Each reported advisory needs a signed acceptance rationale.')
    return hashlib.sha256(data).hexdigest()


def add_arguments(parser):
    parser.add_argument('--build-statement', required=True, type=Path)
    parser.add_argument('--build-signature', required=True, type=Path)
    parser.add_argument('--builder-key', required=True, type=Path, help='Trusted builder public key from signing policy')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--unsigned', required=True, type=Path)
    add_arguments(parser)
    args = parser.parse_args()
    digest = verify(ROOT, args.unsigned, source_revision(ROOT), args.build_statement, args.build_signature, args.builder_key)
    print(f'Authorized unsigned build. Statement SHA-256 {digest}')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, KeyError, TypeError, OSError, subprocess.SubprocessError) as error:
        sys.exit(f'Unsigned build authorization failed: {error}')
