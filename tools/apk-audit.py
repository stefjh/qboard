#!/usr/bin/env python3
"""Audit the native payload of an APK or AAB without running the Android app."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
from zipfile import BadZipFile, ZipFile, ZIP_STORED, ZIP_DEFLATED

SDK_WORKER = 'assets/io/tether/qvac/sdk/barekit/worker/index.bundle'
GUEST_WORKER = 'assets/qboard-native-agent.bundle'
NATIVE_LIBRARY = re.compile(r'(?:[^/]+/)?lib/[^/]+/[^/]+\.so')
# Match both the static Bare wrapper and standalone FFmpeg libraries. Check all
# archive paths so moving one into a feature or shipping it as an asset cannot
# pass this check. A deferred decoder reference in the worker is not a library.
FFMPEG_LIBRARY = re.compile(
    r'lib(?:bare[-_]ffmpeg|ffmpeg|avcodec|avdevice|avfilter|avformat|avresample|avutil|postproc|swresample|swscale)'
    r'(?:\.[0-9]+)*\.so(?:\.[0-9]+)*', re.IGNORECASE)


def valid_worker_pin(pin):
    return re.fullmatch(rb'[0-9a-f]{64}', pin.strip()) is not None


def worker_matches(archive, name, pin):
    if not valid_worker_pin(pin):
        raise ValueError('Malformed worker pin')
    entry = archive.getinfo(name)
    if not 0 < entry.file_size <= (64 * 1024 * 1024 if name == SDK_WORKER else 128_000_000):
        return False
    with archive.open(entry) as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest() == pin.strip().decode('ascii')


def inspect(apk):
    apk = Path(apk)
    files = {}
    compressed_bytes = 0
    with ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError('DUPLICATE_ARCHIVE_ENTRIES')
        ffmpeg_files = sorted(name for name in names if FFMPEG_LIBRARY.fullmatch(PurePosixPath(name).name))
        for entry in archive.infolist():
            if not NATIVE_LIBRARY.fullmatch(entry.filename):
                continue
            with archive.open(entry) as stream:
                digest = hashlib.file_digest(stream, 'sha256').hexdigest()
            files[entry.filename] = {'bytes': entry.file_size, 'sha256': digest,
                                    'compression': {ZIP_STORED: 'stored', ZIP_DEFLATED: 'deflated'}.get(entry.compress_type, 'other')}
            compressed_bytes += entry.compress_size
    return {'apk_bytes': apk.stat().st_size, 'native_count': len(files), 'ffmpeg_files': ffmpeg_files,
            'native_uncompressed_bytes': sum(x['bytes'] for x in files.values()),
            'native_packaged_bytes': compressed_bytes,
            'native_compression': dict(Counter(x['compression'] for x in files.values())),
            'native_files': files}


def native_difference(expected, actual):
    """Compare path-to-content-digest mappings for an APK baseline or a reviewed inventory."""
    added = sorted(actual.keys() - expected.keys())
    removed = sorted(expected.keys() - actual.keys())
    changed = sorted(name for name in expected.keys() & actual.keys() if expected[name] != actual[name])
    return {'native_match': not (added or removed or changed), 'native_added': added,
            'native_removed': removed, 'native_changed': changed}


def native_hashes(artifact):
    return {name: entry['sha256'] for name, entry in artifact['native_files'].items()}


def compare(before, after):
    return {**native_difference(native_hashes(before), native_hashes(after)),
            'apk_delta_bytes': after['apk_bytes'] - before['apk_bytes']}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk')
    parser.add_argument('--compare', help='Baseline archive; differing native paths/contents fail the audit')
    parser.add_argument('--require-compressed', action='store_true')
    parser.add_argument('--require-no-ffmpeg', action='store_true', help='Refuse packaged FFmpeg native libraries')
    parser.add_argument('--sdk-worker-pin', type=Path, help='Verify the packaged SDK worker against its reviewed SHA-256')
    parser.add_argument('--guest-worker-pin', type=Path, help='Verify the packaged Desktop guest against its reviewed SHA-256')
    parser.add_argument('--quiet', action='store_true', help='Print only failures')
    args = parser.parse_args()
    try:
        result = inspect(args.apk)
        valid = not args.require_compressed or (result['native_count'] > 0 and
                                               result['native_compression'] == {'deflated': result['native_count']})
        if args.require_no_ffmpeg:
            valid = valid and not result['ffmpeg_files']
        for key, name, pin in [('sdk_worker_match', SDK_WORKER, args.sdk_worker_pin),
                               ('guest_worker_match', GUEST_WORKER, args.guest_worker_pin)]:
            if pin:
                with ZipFile(args.apk) as archive:
                    result[key] = worker_matches(archive, name, pin.read_bytes())
                valid = valid and result[key]
        if args.compare:
            result['comparison'] = compare(inspect(args.compare), result)
            valid = valid and result['comparison']['native_match']
        result['valid'] = valid
        if not args.quiet or not valid:
            print(json.dumps(result, indent=2, sort_keys=True))
        return 0 if valid else 1
    except (OSError, ValueError, RuntimeError, KeyError, BadZipFile) as exc:
        # Artifact bodies and arbitrary ZIP exception text do not belong in logs.
        print(json.dumps({'valid': False, 'error': type(exc).__name__}))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
