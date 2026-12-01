"""Offline FreeTZAN metadata preflight; candidates require human rights review."""
import argparse
import csv
import hashlib
import io
import json
import re
from collections import Counter
from pathlib import Path
from urllib.parse import urlsplit

REVISION = "a272f55063e6ead720fc41656f45c11cb150505c"
FIELDS = {"track_id", "artist_id", "artist_name", "track_title", "track_url",
          "path", "split", "genre", "license_url", "commercial_ok", "derivatives_ok", "sha1"}
PHASES = {"train": "CALIBRATION", "valid": "VALIDATION", "test": "HOLDOUT"}
LICENSE = re.compile(r"/(?:licenses/by/(?:2\.0|2\.5|3\.0|4\.0)|publicdomain/zero/1\.0)/?")


def license_candidate(value):
    url = urlsplit(value.strip())
    return (url.scheme in {"http", "https"} and url.netloc == "creativecommons.org"
            and not url.query and not url.fragment and LICENSE.fullmatch(url.path) is not None)


def plan(rows):
    """No audio access; preserve dataset splits, attribution and exclusion counts."""
    accepted = []
    excluded = Counter()
    seen_ids, seen_audio = set(), set()
    artist_splits = {}
    for row in rows:
        if not FIELDS <= row.keys() or any(row[k] is None for k in FIELDS):
            raise ValueError("missing metadata fields")
        track, artist = row["track_id"].strip(), row["artist_id"].strip()
        digest = row["sha1"].strip().lower()
        split = row["split"].strip()
        genre = row["genre"].strip()
        path = row["path"].strip()
        if (not re.fullmatch(r"[1-9][0-9]*", track) or not re.fullmatch(r"[1-9][0-9]*", artist)
                or not re.fullmatch(r"[0-9a-f]{40}", digest) or split not in PHASES
                or not re.fullmatch(r"[a-zA-Z0-9_-]+", genre)
                or path != f"audio/{split}/{genre}/{int(track):06d}.mp3"):
            raise ValueError("invalid source identity/path")
        if track in seen_ids or digest in seen_audio:
            raise ValueError("duplicate source identity or audio digest")
        seen_ids.add(track)
        seen_audio.add(digest)
        if artist_splits.setdefault(artist, split) != split:
            raise ValueError("artist crosses dataset phases")
        if not license_candidate(row["license_url"]):
            excluded["outside_conservative_license_subset"] += 1
            continue
        if any(row[k].strip().lower() != "true" for k in ("commercial_ok", "derivatives_ok")):
            excluded["license_flags_not_confirmed"] += 1
            continue
        if not row["track_title"].strip() or not row["artist_name"].strip():
            excluded["missing_attribution"] += 1
            continue
        source = urlsplit(row["track_url"].strip())
        if source.scheme not in {"http", "https"} or not source.hostname or source.username or source.password:
            excluded["missing_source_reference"] += 1
            continue
        accepted.append({"recording_id": "fma:" + track, "artist_group": "fma-artist:" + artist,
                         "split": PHASES[split], "genre": genre, "path": path,
                         "source_sha1": digest, "title": row["track_title"], "artist": row["artist_name"],
                         "source_url": row["track_url"], "license_url": row["license_url"],
                         "rights_review": "REQUIRED"})
    accepted.sort(key=lambda x: (x["split"], x["genre"], x["recording_id"]))
    return {"dataset": "gclef-cmu/freetzan", "expected_revision": REVISION, "revision_verified": False, "status": "CANDIDATES_ONLY",
            "review_required": True, "counts": dict(Counter(x["split"] for x in accepted)),
            "excluded": dict(sorted(excluded.items())), "candidates": accepted}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("metadata", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    with args.metadata.open("rb") as stream:
        data = stream.read(4 * 1024 * 1024 + 1)
    if len(data) > 4 * 1024 * 1024:
        raise ValueError("metadata too large")
    reader = csv.DictReader(io.StringIO(data.decode("utf-8-sig"), newline=""))
    if not reader.fieldnames or len(reader.fieldnames) != len(set(reader.fieldnames)) or not FIELDS <= set(reader.fieldnames):
        raise ValueError("missing or duplicate metadata columns")
    result = plan(reader)
    result["metadata_sha256"] = hashlib.sha256(data).hexdigest()
    with args.output.open("x", encoding="utf-8") as out:
        json.dump(result, out, ensure_ascii=False, indent=2, sort_keys=True)
        out.write("\n")


if __name__ == "__main__":
    main()
