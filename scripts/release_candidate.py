#!/usr/bin/env python3
"""Reconstruct the exact signed build from its unsigned CI artifact and public signature delta."""

import argparse
import base64
import hashlib
import io
import struct
import zipfile
import zlib
from pathlib import Path


def digest(data):
    return hashlib.sha256(data).hexdigest()


def compressed_entries(data):
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        result = {}
        for entry in archive.infolist():
            offset = entry.header_offset
            filename, extra = struct.unpack_from("<HH", data, offset + 26)
            result[entry.filename] = (offset + 30 + filename + extra, entry.compress_size)
    return result


def make_delta(unsigned, signed):
    original = compressed_entries(unsigned)
    chunks = compressed_entries(signed)
    delta = bytearray(bytes.fromhex(digest(unsigned)) + bytes.fromhex(digest(signed)))
    cursor = 0
    for name, (start, size) in sorted(chunks.items(), key=lambda item: item[1][0]):
        if not size or name not in original:
            continue
        offset, length = original[name]
        if length != size or unsigned[offset : offset + size] != signed[start : start + size]:
            continue
        literal = signed[cursor:start]
        delta.extend(struct.pack("<III", len(literal), offset, size))
        delta.extend(literal)
        cursor = start + size
    tail = signed[cursor:]
    delta.extend(struct.pack("<III", len(tail), 0, 0))
    delta.extend(tail)
    return base64.urlsafe_b64encode(zlib.compress(delta, 9)).decode("ascii")


def apply_delta(unsigned, encoded):
    delta = zlib.decompress(base64.urlsafe_b64decode(encoded), bufsize=128 * 1024)
    if len(delta) < 76 or delta[:32].hex() != digest(unsigned):
        raise ValueError("The unsigned APK does not match the signed candidate")
    target = bytearray()
    cursor = 64
    while cursor < len(delta):
        literal, offset, size = struct.unpack_from("<III", delta, cursor)
        cursor += 12
        if cursor + literal > len(delta) or offset + size > len(unsigned):
            raise ValueError("Invalid signed candidate delta")
        target.extend(delta[cursor : cursor + literal])
        target.extend(unsigned[offset : offset + size])
        cursor += literal
    if delta[32:64].hex() != digest(target):
        raise ValueError("Recreated APK differs from the locally signed release")
    return target


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["make", "apply"])
    parser.add_argument("unsigned", type=Path)
    parser.add_argument("signed", type=Path)
    parser.add_argument("delta", type=Path)
    args = parser.parse_args()
    original = args.unsigned.read_bytes()
    if args.command == "make":
        signed = args.signed.read_bytes()
        encoded = make_delta(original, signed)
        if len(encoded) > 62_000:
            parser.error("The public signature delta exceeds the workflow input size")
        if apply_delta(original, encoded) != signed:
            parser.error("The generated signature delta did not reproduce the local APK")
        args.delta.write_text(encoded, encoding="ascii")
        print(f"SHA-256 {digest(signed)} ({len(encoded)} encoded characters)")
    else:
        signed = apply_delta(original, args.delta.read_text(encoding="ascii"))
        args.signed.write_bytes(signed)
        print(f"Recreated signed APK SHA-256 {digest(signed)}")


if __name__ == "__main__":
    main()
