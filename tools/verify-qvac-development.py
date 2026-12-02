#!/usr/bin/env python3
"""Report the exact reviewed QVAC SDK candidate. Never resolves a different pin."""
import argparse
import json

from qvac_sdk_cache import ROOT, SPEC, repository_path, verify
from sdk_build_inputs import reviewed_inputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    output = parser.add_mutually_exclusive_group()
    output.add_argument('--repository-path', action='store_true', help='Locate the repository without verifying its contents.')
    output.add_argument('--build-info', action='store_true', help='Print verified build inputs as JSON.')
    args = parser.parse_args()
    try:
        if args.repository_path:
            print(repository_path(ROOT / '.sdk-development'))
            return
        reviewed_inputs(ROOT, SPEC)
        selected = verify(ROOT / '.sdk-development')
    except (OSError, ValueError):
        parser.exit(1, 'SDK cache does not verify for this pin. Run python3 tools/prepare-qvac-development.py.\n')
    if args.build_info:
        print(json.dumps(selected.build_info(), sort_keys=True))
    else:
        print('Pinned SDK development artifacts verified:', selected.origin)


if __name__ == '__main__':
    main()
