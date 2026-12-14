#!/usr/bin/env python3
"""Private release distribution. No embedded credentials, no overwrite of generations."""
import argparse
import json
import os
import re
import struct
import subprocess
import tempfile
from pathlib import Path
from stage_musicbrainz_index_assets import stage
from catalog_musicbrainz_compact_shard import MAX_BYTES
from aria_index_packed_transport import packed_count, pack, unpack, MAX_PACKED_BYTES

REPO = "jssantogit/Aria-Index"
TAG = re.compile(r"musicbrainz-([1-9][0-9]{0,18})\Z")
FIELDS = "tagName,isDraft,isPrerelease,assets"

def gh(*args):
    return subprocess.run(["gh", *args, "--repo", REPO], check=True,
                          stdout=subprocess.PIPE, text=True).stdout

def generation_tag(manifest):
    magic, version, generation, snapshot, count = struct.unpack_from(">8sHqqH", manifest)
    if magic != b"ARIAMBMF" or version != 1 or generation <= 0:
        raise ValueError("invalid generation header")
    return f"musicbrainz-{generation}"

def asset_names(info):
    tag = info["tagName"]
    if not TAG.fullmatch(tag) or info["isPrerelease"]:
        raise ValueError("unexpected release scope")
    assets = info["assets"]
    names = [a["name"] for a in assets]
    if len(names) == 1 and packed_count(names[0]) is not None:
        size = assets[0]["size"]
        if type(size) is not int or not 20 <= size <= MAX_PACKED_BYTES:
            raise ValueError("invalid packed asset size")
        return set(names)
    if len(names) != len(set(names)) or not 3 <= len(names) <= 8194:
        raise ValueError("invalid release assets")
    expected = {"manifest.bin", "signature.der"} | {f"shard-{i}.bin" for i in range(len(names)-2)}
    if set(names) != expected:
        raise ValueError("unexpected or missing assets")
    total = 0
    for a in assets:
        cap = 4_000_000 if a["name"] == "manifest.bin" else 80 if a["name"] == "signature.der" else MAX_BYTES
        size = a["size"]
        if type(size) is not int or not 0 < size <= cap:
            raise ValueError("invalid asset size")
        total += size
    if total > 36_000_080:
        raise ValueError("release too large")
    return expected

def download(info, destination, trusted_key, allow_draft=False):
    if info["isDraft"] and not allow_draft:
        raise ValueError("draft not available")
    names = asset_names(info)
    destination = Path(destination)
    if destination.exists():
        raise ValueError("destination already exists")
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as tmp:
        root = Path(tmp)
        raw = root / "raw"
        raw.mkdir()
        gh("release", "download", info["tagName"], "--dir", str(raw))
        if {p.name for p in raw.iterdir()} != names:
            raise ValueError("download asset set mismatch")
        for asset in info["assets"]:
            path = raw / asset["name"]
            if path.is_symlink() or not path.is_file() or path.stat().st_size != asset["size"]:
                raise ValueError("download asset size or type mismatch")
        if len(names) == 1:
            name = next(iter(names))
            expected_count = packed_count(name)
            unpack(raw / name, root / "unpacked", expected_count)
            raw = root / "unpacked"
        else:
            expected_count = len(names) - 2
        count = stage(raw, trusted_key, root / "verified", allow_aged=True)
        if count != expected_count:
            raise ValueError("release asset count differs from signed manifest")
        if generation_tag((raw / "manifest.bin").read_bytes()) != info["tagName"]:
            raise ValueError("release generation mismatch")
        os.rename(root / "verified" / "musicbrainz-index", destination)

def latest():
    return json.loads(gh("release", "view", "--json", FIELDS))

def needs_generation(generation):
    if type(generation) is not int or not 0 < generation < 2**63:
        raise ValueError("invalid generation")
    tags = json.loads(gh("release", "list", "--limit", "100", "--json", "tagName,isDraft,isPrerelease"))
    requested = f"musicbrainz-{generation}"
    if any(row["tagName"] == requested and row["isDraft"] for row in tags):
        raise ValueError("incomplete draft for requested generation; inspect before retry")
    generations = [int(TAG.fullmatch(row["tagName"]).group(1)) for row in tags
                   if TAG.fullmatch(row["tagName"]) and not row["isDraft"] and not row["isPrerelease"]]
    return not generations or generation > max(generations)

def publish(bundle, trusted_key, provenance, *, packed=False):
    bundle = Path(bundle)
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        count = stage(bundle, trusted_key, root / "verified")
        verified = root / "verified" / "musicbrainz-index"
        tag = generation_tag((verified / "manifest.bin").read_bytes())
        # Fail closed on any existing tag, including a stranded draft. Never clobber.
        tags = json.loads(gh("release", "list", "--limit", "100", "--json", "tagName,isDraft,isPrerelease"))
        if any(row["tagName"] == tag for row in tags):
            raise ValueError("generation already exists; inspect before retry")
        generations = [int(TAG.fullmatch(row["tagName"]).group(1)) for row in tags
                       if TAG.fullmatch(row["tagName"]) and not row["isDraft"] and not row["isPrerelease"]]
        if generations and int(TAG.fullmatch(tag).group(1)) <= max(generations):
            raise ValueError("publication would not advance generation")
        notes = "MusicBrainz contributors; core CC0, supplementary CC BY-NC-SA 3.0.\n" \
                "https://musicbrainz.org/doc/MusicBrainz_Database/Download\n" \
                "https://creativecommons.org/licenses/by-nc-sa/3.0/\n" \
                "Modified: eligibility-filtered compact catalog candidates.\n" + provenance
        if packed:
            asset = root / f"bundle-{count}.bin"
            pack(verified, asset, count)
            upload = [asset]
        else:
            upload = sorted(verified.iterdir())
        # Complete all local preparation before creating a remote draft.
        gh("release", "create", tag, "--draft", "--title", tag, "--notes", notes)
        gh("release", "upload", tag, *map(str, upload))
        info = json.loads(gh("release", "view", tag, "--json", FIELDS))
        if not info["isDraft"] or info["tagName"] != tag:
            raise ValueError("expected unpublished draft")
        if asset_names(info) != {p.name for p in upload}:
            raise ValueError("draft transport differs from requested upload")
        download(info, root / "readback", trusted_key, allow_draft=True)
        for p in verified.iterdir():
            if p.read_bytes() != (root / "readback" / p.name).read_bytes():
                raise ValueError("draft readback differs")
        gh("release", "edit", tag, "--draft=false", "--latest")
        print("ARIA_INDEX_PUBLISHED " + tag)

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="mode", required=True)
    check = sub.add_parser("check")
    check.add_argument("--generation", type=int, required=True)
    read = sub.add_parser("download")
    read.add_argument("--output", type=Path, required=True)
    write = sub.add_parser("publish")
    write.add_argument("--bundle", type=Path, required=True)
    write.add_argument("--provenance", required=True)
    write.add_argument("--packed", action="store_true", help="Use the bounded single-asset transport")
    for p in (read, write):
        p.add_argument("--trusted-key", type=Path, required=True)
    args = parser.parse_args()
    if args.mode == "check":
        print("generate" if needs_generation(args.generation) else "skip")
    elif args.mode == "download":
        download(latest(), args.output, args.trusted_key)
        print("ARIA_INDEX_REUSED")
    else:
        publish(args.bundle, args.trusted_key, args.provenance, packed=args.packed)
