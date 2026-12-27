#!/usr/bin/env python3
"""Stage an externally signed community index into Android generated assets.

The trust anchor is independent of the bundle. No private keys, network access,
fixture fallback, or signing occurs here. Fail before publishing any assets.
"""
import argparse
import hashlib
import os
import shutil
import struct
import subprocess
import tempfile
import time
from pathlib import Path
from uuid import UUID
from catalog_musicbrainz_compact_manifest import Entry, encode, MAX_MANIFEST_BYTES
from catalog_musicbrainz_compact_shard import MAX_BYTES

MAX_AGE_SECONDS = 14 * 24 * 60 * 60
MAX_TOTAL_BYTES = 32_000_000


def read_bounded(path, cap):
    if path.is_symlink() or not path.is_file():
        raise ValueError("missing or nonregular index input")
    with path.open("rb") as stream:
        data = stream.read(cap + 1)
    if not 0 < len(data) <= cap:
        raise ValueError("index input exceeds bounds")
    return data


def decode_manifest(data, now, allow_aged=False):
    header_size = struct.calcsize(">8sHqqH")
    magic, version, generation, snapshot, count = struct.unpack_from(">8sHqqH", data)
    if magic != b"ARIAMBMF" or version != 1 or not 1 <= count <= 8192:
        raise ValueError("invalid index manifest header")
    if snapshot < 0 or snapshot > now or (not allow_aged and now - snapshot > MAX_AGE_SECONDS):
        raise ValueError("expired or future index snapshot")
    offset, entries = header_size, []
    for _ in range(count):
        genre, length = struct.unpack_from(">16sH", data, offset)
        offset += 18
        if not 1 <= length <= 256:
            raise ValueError("invalid index tag length")
        tag = data[offset:offset + length].decode("utf-8")
        offset += length
        target, size = struct.unpack_from(">Hi", data, offset)
        offset += 6
        digest = data[offset:offset + 32]
        offset += 32
        entries.append(Entry(UUID(bytes=genre), tag, target, size, digest))
    if offset != len(data) or encode(generation, snapshot, entries) != data:
        raise ValueError("noncanonical index manifest")
    if sum(entry.size for entry in entries) > MAX_TOTAL_BYTES:
        raise ValueError("index bundle exceeds total size")
    return entries


def stage_remote_trust(trusted_key, destination):
    """Remote-only APK: pin a named P-256 public key, never a private credential."""
    trusted_key,destination=map(Path,(trusted_key,destination))
    if destination.exists():raise ValueError("destination must be new")
    key=read_bounded(trusted_key,512)
    destination.parent.mkdir(parents=True,exist_ok=True)
    scratch=Path(tempfile.mkdtemp(prefix=".mb-trust-",dir=destination.parent))
    try:
        trust=scratch/"musicbrainz-index-trust";trust.mkdir()
        path=trust/"public.der";path.write_bytes(key)
        details=subprocess.run(["openssl","pkey","-pubin","-inform","DER","-in",str(path),"-text","-noout"],check=True,stdout=subprocess.PIPE,stderr=subprocess.PIPE).stdout
        if b"ASN1 OID: prime256v1" not in details.splitlines():raise ValueError("index trust anchor must be named P-256")
        os.rename(scratch,destination)
        return 0
    finally:
        if scratch.exists():shutil.rmtree(scratch)

def stage(bundle, trusted_key, destination, now=None, *, allow_aged=False):
    bundle, trusted_key, destination = map(Path, (bundle, trusted_key, destination))
    now = int(time.time()) if now is None else now
    if trusted_key.resolve().is_relative_to(bundle.resolve()):
        raise ValueError("trust anchor must be independent of the data bundle")
    if destination.exists():
        raise ValueError("destination must be new")
    key = read_bounded(trusted_key, 512)
    manifest = read_bounded(bundle / "manifest.bin", MAX_MANIFEST_BYTES)
    signature = read_bounded(bundle / "signature.der", 80)
    if len(signature) < 8:
        raise ValueError("invalid signature size")
    destination.parent.mkdir(parents=True, exist_ok=True)
    scratch = Path(tempfile.mkdtemp(prefix=".mb-assets-", dir=destination.parent))
    try:
        trust = scratch / "musicbrainz-index-trust"
        data = scratch / "musicbrainz-index"
        trust.mkdir()
        data.mkdir()
        (trust / "public.der").write_bytes(key)
        (data / "manifest.bin").write_bytes(manifest)
        (data / "signature.der").write_bytes(signature)
        # Verify exactly the staged bytes, not a mutable external input.
        def openssl(*args):
            return subprocess.run(["openssl", *map(str, args)], check=True,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE).stdout
        pem = scratch / "verify.pem"
        pem.write_bytes(openssl("pkey", "-pubin", "-inform", "DER", "-in", trust / "public.der"))
        details = openssl("pkey", "-pubin", "-in", pem, "-text", "-noout")
        if b"ASN1 OID: prime256v1" not in details.splitlines():
            raise ValueError("index trust anchor must be named P-256")
        openssl("dgst", "-sha256", "-verify", pem, "-signature", data / "signature.der",
                data / "manifest.bin")
        pem.unlink()
        entries = decode_manifest(manifest, now, allow_aged)
        for i, entry in enumerate(entries):
            name = f"shard-{i}.bin"
            payload = read_bounded(bundle / name, min(entry.size, MAX_BYTES))
            if len(payload) != entry.size or hashlib.sha256(payload).digest() != entry.digest:
                raise ValueError("index shard digest or length mismatch")
            (data / name).write_bytes(payload)
        os.rename(scratch, destination)
        return len(entries)
    finally:
        if scratch.exists():
            shutil.rmtree(scratch)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path)
    parser.add_argument("--trusted-key", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--allow-aged", action="store_true", help="Reuse authenticated existing snapshot as candidate seed")
    args = parser.parse_args()
    entries=stage(args.bundle,args.trusted_key,args.output,allow_aged=args.allow_aged) if args.bundle is not None else stage_remote_trust(args.trusted_key,args.output)
    print("MB_INDEX_ASSETS_VERIFIED entries="+str(entries))
