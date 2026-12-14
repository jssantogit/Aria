#!/usr/bin/env python3
"""Compare APK-contained data and independent trust anchor to the verified package."""
import argparse
import zipfile
from pathlib import Path

def verify(bundle, trusted_key, apk_dir):
    bundle, trusted_key, apk_dir = map(Path, (bundle, trusted_key, apk_dir))
    expected = {"assets/musicbrainz-index/" + p.name: p.read_bytes() for p in bundle.iterdir()
                if p.is_file() and (p.name in ("manifest.bin", "signature.der") or
                p.name.startswith("shard-") and p.name.endswith(".bin"))}
    expected["assets/musicbrainz-index-trust/public.der"] = trusted_key.read_bytes()
    apks = list(apk_dir.rglob("*.apk"))
    if len(expected) < 4 or not apks:
        raise ValueError("missing package or APK")
    for apk in apks:
        with zipfile.ZipFile(apk) as archive:
            names = [n for n in archive.namelist()
                     if n.startswith(("assets/musicbrainz-index/", "assets/musicbrainz-index-trust/"))
                     and not n.endswith("/")]
            if len(names) != len(expected) or set(names) != set(expected):
                raise ValueError("APK index asset set differs")
            if any(archive.read(n) != expected[n] for n in names):
                raise ValueError("APK index asset bytes differ")
    return len(apks)

if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    for arg in ("bundle", "trusted-key", "apk-dir"):
        p.add_argument("--" + arg, type=Path, required=True)
    a = p.parse_args()
    print("MB_PRODUCTION_APK_ASSETS_VERIFIED apks=" + str(verify(a.bundle, a.trusted_key, a.apk_dir)))
