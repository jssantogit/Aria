#!/usr/bin/env python3
"""Recover approved pilot archives byte-for-byte; inventory media, do not publish.
A visual concept is not a playlist identity. Never promote a title/portrait
to an Index artwork_ref from this inventory alone.
"""
import argparse
import hashlib
import io
import json
import os
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path, PurePosixPath
from PIL import Image

ROOT = Path(__file__).resolve().parent
MAX_MEMBER = 50 * 1024 * 1024
MAX_ARCHIVE = 250 * 1024 * 1024

def digest(data):
    return hashlib.sha256(data).hexdigest()

def require(ok, reason):
    if not ok:
        raise ValueError(reason)

def inventory(path, pin):
    raw = path.read_bytes()
    require(digest(raw) == pin["sha256"], "archive digest mismatch: " + pin["family"])
    files = []
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        require(sum(i.file_size for i in z.infolist()) <= MAX_ARCHIVE, "archive too large")
        seen = set()
        for item in sorted(z.infolist(), key=lambda i: i.filename):
            name = item.filename
            p = PurePosixPath(name)
            require(not p.is_absolute() and ".." not in p.parts and "\\" not in name, "unsafe member")
            require(name not in seen, "duplicate member")
            seen.add(name)
            if item.is_dir():
                continue
            require(item.file_size <= MAX_MEMBER, "member too large")
            body = z.read(item)
            row = dict(path=name, sha256=digest(body), bytes=len(body))
            if p.suffix.lower() == ".webp":
                with Image.open(io.BytesIO(body)) as im:
                    require(im.format == "WEBP", "invalid WebP: " + name)
                    require(0 < im.width <= 4096 and 0 < im.height <= 4096, "invalid dimensions")
                    row.update(width=im.width,height=im.height,frames=getattr(im,"n_frames",1))
                    im.load()
                    im.seek(row["frames"] - 1)
                    im.load()
            files.append(row)
    require(any("frames" in f for f in files), "no WebP artwork")
    require(any(f["path"].endswith("manifest.json") for f in files), "no source manifest")
    return dict(pin, archive=path.name, bytes=len(raw), files=files)

def download(pin, destination, repository):
    with destination.open("wb") as out:
        subprocess.run(["gh","api",f"repos/{repository}/actions/artifacts/{pin['artifact']}/zip"],stdout=out,check=True)

def build(pins, out, source=None, repo=None):
    require(pins["state"] == "unsigned_candidate", "unexpected publication state")
    require(not out.exists(), "output already exists")
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        stage = Path(tmp)
        receipts=[]
        for pin in pins["sources"]:
            name = pin["family"] + ".zip"
            dest = stage / name
            if source is None:
                download(pin, dest, repo)
            else:
                shutil.copyfile(source / name, dest)
            receipt=inventory(dest, pin)
            receipts.append(receipt)
            print("ARIA_ARTWORK_ARCHIVE_VERIFIED", pin["family"], len(receipt["files"]), flush=True)
        require(len({p["family"] for p in receipts}) == len(receipts), "duplicate family")
        manifest=dict(version=pins["version"],state="unsigned_candidate",sources=receipts,
            binding_state="not_bound_to_catalog",publication_state="not_published")
        (stage/"asset-pack-manifest.json").write_text(json.dumps(manifest,sort_keys=True,ensure_ascii=False,indent=2)+"\n")
        out.mkdir()
        for p in stage.iterdir():
            shutil.move(str(p), out/p.name)
    print("ARIA_ARTWORK_PACK_COMPLETE", len(receipts), "archives", flush=True)

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument("--output",type=Path,required=True)
    ap.add_argument("--source",type=Path,help="optional offline directory of pinned archives")
    ap.add_argument("--repository",default=os.environ.get("GITHUB_REPOSITORY","jssantogit/Aria"))
    a=ap.parse_args()
    build(json.loads((ROOT/"aria_authorial_artwork_pins.json").read_text()),a.output,a.source,a.repository)

if __name__=="__main__":
    main()
