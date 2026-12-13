"""Bounded, uncompressed transport for an already signed index; not a trust anchor."""
import re
import struct
from pathlib import Path
from stage_musicbrainz_index_assets import read_bounded, MAX_TOTAL_BYTES
from catalog_musicbrainz_compact_manifest import MAX_MANIFEST_BYTES
from catalog_musicbrainz_compact_shard import MAX_BYTES

MAGIC = b"ARIAMBPK"
MAX_ENTRIES = 8192
MAX_PACKED_BYTES = MAX_TOTAL_BYTES + MAX_MANIFEST_BYTES + 80 + 20 + 4 * MAX_ENTRIES
NAME = re.compile(r"bundle-([1-9][0-9]{0,3})\.bin\Z")


def packed_count(name):
    match = NAME.fullmatch(name)
    return int(match[1]) if match and int(match[1]) <= MAX_ENTRIES else None


def pack(source, destination, count):
    if packed_count(destination.name) != count or not 1 <= count <= MAX_ENTRIES:
        raise ValueError("invalid packed index name/count")
    manifest = read_bounded(source / "manifest.bin", MAX_MANIFEST_BYTES)
    signature = read_bounded(source / "signature.der", 80)
    total = 0
    with destination.open("xb") as out:
        try:
            out.write(struct.pack(">8sHHII", MAGIC, 1, count, len(manifest), len(signature)))
            out.write(manifest)
            out.write(signature)
            for i in range(count):
                payload = read_bounded(source / f"shard-{i}.bin", MAX_BYTES)
                total += len(payload)
                if total > MAX_TOTAL_BYTES:
                    raise ValueError("packed index payload exceeds bounds")
                out.write(struct.pack(">I", len(payload)))
                out.write(payload)
        except BaseException:
            out.close()
            destination.unlink()
            raise


def unpack(source, destination, count):
    if packed_count(source.name) != count or not 1 <= count <= MAX_ENTRIES:
        raise ValueError("invalid packed index name/count")
    if source.is_symlink() or not source.is_file() or not 20 <= source.stat().st_size <= MAX_PACKED_BYTES:
        raise ValueError("invalid packed index size")
    destination.mkdir()
    try:
        with source.open("rb") as inp:
            def exact(n):
                data = inp.read(n)
                if len(data) != n:
                    raise ValueError("truncated packed index")
                return data
            magic, version, declared, msize, ssize = struct.unpack(">8sHHII", exact(20))
            if (magic != MAGIC or version != 1 or declared != count
                    or not 1 <= msize <= MAX_MANIFEST_BYTES or not 1 <= ssize <= 80):
                raise ValueError("invalid packed index header")
            (destination / "manifest.bin").write_bytes(exact(msize))
            (destination / "signature.der").write_bytes(exact(ssize))
            total = 0
            for i in range(count):
                size, = struct.unpack(">I", exact(4))
                total += size
                if not 1 <= size <= MAX_BYTES or total > MAX_TOTAL_BYTES:
                    raise ValueError("invalid packed shard size")
                (destination / f"shard-{i}.bin").write_bytes(exact(size))
            if inp.read(1):
                raise ValueError("trailing packed index bytes")
    except BaseException:
        import shutil
        shutil.rmtree(destination)
        raise

if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--destination", type=Path, required=True)
    parser.add_argument("--count", type=int, required=True)
    args = parser.parse_args()
    pack(args.source, args.destination, args.count)
    print(f"MB_PACKED_PROOF entries={args.count} bytes={args.destination.stat().st_size}")
