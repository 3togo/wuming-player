#!/usr/bin/env python3
"""Generate a gzip copy/literal patch from two already signed, immutable APKs."""
import argparse
import gzip
import hashlib
import io
import json
from pathlib import Path
import struct
import zipfile


def regions(path):
    # Retain the exact ZIP representation, including alignment padding and signatures.
    with zipfile.ZipFile(path) as archive:
        entries = sorted(archive.infolist(), key=lambda item: item.header_offset)
        return {item.filename: (item.header_offset, end) for item, end in
                zip(entries, [e.header_offset for e in entries[1:]] + [archive.start_dir])}


def verify(patch, old, new):
    """Replay the same bounded records as the Android reader before publication."""
    with gzip.GzipFile(fileobj=io.BytesIO(patch)) as stream:
        if stream.read(4) != b'WMD1':
            raise ValueError('Invalid patch header')
        cursor = 0
        for _ in range(65536):
            offset, size = struct.unpack('>ii', stream.read(8))
            if offset < -1 or size <= 0 or cursor + size > len(new):
                raise ValueError('Invalid patch range')
            block = stream.read(size) if offset == -1 else old[offset:offset + size]
            if block != new[cursor:cursor + size]:
                raise ValueError('Patch reconstruction mismatch')
            cursor += size
            if cursor == len(new) and not stream.read(1):
                return
        raise ValueError('Too many patch records')


def generate(base, target):
    if max(base.stat().st_size, target.stat().st_size) > 128 * 1024 * 1024:
        raise ValueError('APK exceeds patch limits')
    old, new = base.read_bytes(), target.read_bytes()
    previous = regions(base)
    records = bytearray(b'WMD1')
    cursor = 0

    def literal(end):
        if cursor < end:
            records.extend(struct.pack('>ii', -1, end - cursor))
            records.extend(new[cursor:end])

    for name, (start, end) in regions(target).items():
        if name not in previous:
            continue
        offset, limit = previous[name]
        if old[offset:limit] != new[start:end]:
            continue
        literal(start)
        records.extend(struct.pack('>ii', offset, end - start))
        cursor = end
    literal(len(new))
    patch = gzip.compress(records, compresslevel=9, mtime=0)
    if len(patch) >= len(new) or len(patch) > 16 * 1024 * 1024:
        raise ValueError('Publish the full APK only: patch is not beneficial or exceeds limits')
    verify(patch, old, new)
    return patch, dict(format=1, baseSha256=hashlib.sha256(old).hexdigest(),
                       sha256=hashlib.sha256(patch).hexdigest(), size=len(patch))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('base', 'target', 'output'):
        parser.add_argument(arg, type=Path)
    args = parser.parse_args()
    data, metadata = generate(args.base, args.target)
    with args.output.open('xb') as output:
        output.write(data)
    print(json.dumps(metadata))
