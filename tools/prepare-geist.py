#!/usr/bin/env python3
"""Prepare the Android font resource from the pinned upstream bytes."""
import argparse
import hashlib
import json
from pathlib import Path
import tempfile
from urllib.request import urlopen


def checked(stream, entry):
    data = stream.read(entry['bytes'] + 1)
    if len(data) != entry['bytes'] or hashlib.sha256(data).hexdigest() != entry['sha256']:
        raise ValueError('Geist input differs from the reviewed version')
    return data


def prepare(output, source, offline):
    app = Path(__file__).resolve().parents[1] / 'app'
    pin = json.loads((app / 'licenses/Geist-provenance.json').read_text())
    entries = {entry['file']: entry for entry in pin['files']}
    font = entries['font/geist.ttf']
    license_path = 'src/main/assets/licenses/Geist-OFL.txt'
    with (app / license_path).open('rb') as license_file:
        checked(license_file, entries[license_path])

    destination = output / font['file']
    if source is None and destination.is_file():
        # A pin upgrade can leave the old output in the Gradle build directory.
        with destination.open('rb') as cache:
            try:
                checked(cache, font)
            except ValueError:
                pass
            else:
                return

    if source is not None:
        with source.open('rb') as local:
            data = checked(local, font)
    elif offline:
        raise ValueError('A matching offline font is required. Supply -PqboardGeistFile=/path/to/the/pinned/font')
    else:
        with urlopen(font['source'], timeout=45) as upstream:
            data = checked(upstream, font)

    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=destination.parent, delete=False) as stage:
        stage.write(data)
    Path(stage.name).replace(destination)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--source', type=Path)
    parser.add_argument('--offline', action='store_true')
    args = parser.parse_args()
    try:
        prepare(args.output, args.source, args.offline)
    except (OSError, ValueError) as exc:
        parser.exit(1, f'{exc}\n')
