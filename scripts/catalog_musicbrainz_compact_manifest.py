#!/usr/bin/env python3
"""Research-only deterministic manifest encoding. No private-key handling or distribution."""
import base64
import hashlib
import struct
from dataclasses import dataclass
from pathlib import Path
from uuid import UUID
from catalog_musicbrainz_compact_shard import TARGETS, MAX_BYTES, synthetic_fixture, valid_id

MAX_ENTRIES = 8192
MAX_MANIFEST_BYTES = 4_000_000
MAX_LONG = 2**63-1

@dataclass(frozen=True)
class Entry:
    genre: UUID
    tag: str
    target: int
    size: int
    digest: bytes

def encode(generation, snapshot, entries):
    if type(generation) is not int or not 1 <= generation <= MAX_LONG:
        raise ValueError("invalid generation")
    if type(snapshot) is not int or not 0 <= snapshot <= MAX_LONG:
        raise ValueError("invalid snapshot")
    entries = list(entries)
    if not 1 <= len(entries) <= MAX_ENTRIES:
        raise ValueError("invalid entry count")
    by_genre, by_name, scopes = {}, {}, set()
    encoded = []
    for entry in entries:
        if not isinstance(entry, Entry) or not valid_id(entry.genre):
            raise ValueError("invalid genre")
        tag = entry.tag
        if (not isinstance(tag, str) or not tag or tag.strip() != tag or tag.lower() != tag
                or any(ord(c)<32 or 127<=ord(c)<=159 for c in tag)):
            raise ValueError("invalid exact tag")
        raw = tag.encode("utf-8")
        if not 1 <= len(raw) <= 256:
            raise ValueError("invalid tag length")
        if (type(entry.target) is not int or entry.target not in TARGETS
                or type(entry.size) is not int or not 1 <= entry.size <= MAX_BYTES
                or not isinstance(entry.digest, bytes) or len(entry.digest) != 32):
            raise ValueError("invalid shard descriptor")
        scope = (entry.genre, entry.target)
        if (scope in scopes or by_genre.setdefault(entry.genre, tag) != tag
                or by_name.setdefault(tag, entry.genre) != entry.genre):
            raise ValueError("ambiguous or duplicate scope")
        scopes.add(scope)
        encoded.append((entry.genre.bytes, entry.target,
            struct.pack(">16sH", entry.genre.bytes, len(raw)) + raw
            + struct.pack(">Hi", entry.target, entry.size) + entry.digest))
    data = struct.pack(">8sHqqH", b"ARIAMBMF", 1, generation, snapshot, len(entries))
    data += b"".join(row[2] for row in sorted(encoded))
    if len(data) > MAX_MANIFEST_BYTES:
        raise ValueError("manifest exceeds byte contract")
    return data

def fixture_bytes():
    genre, tag, snapshot, _, shard = synthetic_fixture()
    return encode(2, snapshot, [Entry(genre, tag, 12, len(shard.payload),
                                      hashlib.sha256(shard.payload).digest())])

def fixture_properties():
    data = fixture_bytes()
    return ("manifest_base64=" + base64.b64encode(data).decode("ascii") + "\n"
            + "manifest_sha256=" + hashlib.sha256(data).hexdigest() + "\n")

if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description="Generate synthetic manifest fixture only")
    parser.add_argument("--synthetic-output", required=True, type=Path)
    args = parser.parse_args()
    with args.synthetic_output.open("x", encoding="ascii") as output:
        output.write(fixture_properties())
