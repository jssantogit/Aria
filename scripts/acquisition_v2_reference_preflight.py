"""Offline preflight of complete, independently collected catalog snapshots.

No Soulseek, no provider requests, no proof minting. A positive result is
metadata alignment only, never a verified ReconciledEdition or audio verdict.
"""
import argparse
import json
import re
import unicodedata
from pathlib import Path

CASES = {
    "seventeen_very_nice": {
        "release": "554584fc-6a1a-411d-82de-b4afe3c5f775",
        "group": "2a499ff4-0ed0-4f41-b2f5-ad001f74961f",
        "count": 15, "target": 2, "seconds": 192,
        "target_titles": ["아주 NICE (VERY NICE)", "NICE VERY NICE", "VERY NICE"],
        "target_artist": "SEVENTEEN",
        "source_candidate": "itunes:US:1130828885",
        "reference_url": "https://musicbrainz.org/release/554584fc-6a1a-411d-82de-b4afe3c5f775",
        "independent_url": "https://music.apple.com/us/album/love-letter/1130828885",
    },
    "exo_love_shot": {
        "release": "4a75fe9a-d39d-400e-ba13-b2247896fd4b",
        "group": "7f266820-472e-41c7-b77c-a4671d9d2bdd",
        "count": 15, "target": 1, "seconds": 200,
        "target_titles": ["Love Shot"], "target_artist": "EXO",
        "source_candidate": None,
        "rejected_sources": ["itunes:US:1446231540", "apple_music:US:1446231540"],
        "reference_url": "https://musicbrainz.org/release/4a75fe9a-d39d-400e-ba13-b2247896fd4b",
        "independent_url": "https://open.spotify.com/album/3r5m8utqRZYJnpep7xxVyq",
    },
}
# Exact, independently observed catalog pair, never a global title synonym.
# The release and source collection are separately checked by preflight.
TITLE_ALIASES = {
    ("seventeen_very_nice", 2,
     "e187d542-8850-4169-9544-734fa6866555",
     "802c0b08-8f2f-4a7f-ab07-40aa1e7576b0",
     "1130828898"): ("nice very nice", "very nice"),
}
UUID = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

def norm(value):
    if not isinstance(value, str) or not value or any(ord(c)<32 for c in value):
        return ""
    return " ".join(unicodedata.normalize("NFKC", value).casefold().split())

def mbid(value):
    return isinstance(value, str) and UUID.fullmatch(value) is not None

def preflight(case_id, mb, source):
    case = CASES[case_id]
    if not isinstance(mb, dict) or not isinstance(source, dict):
        return "INVALID_SNAPSHOT"
    if mb.get("release") != case["release"] or mb.get("group") != case["group"]:
        return "WRONG_CANONICAL_EDITION"
    key = source.get("release_key")
    if key in case.get("rejected_sources", []):
        return "KNOWN_PARTIAL_EDITION"
    left, right = mb.get("tracks"), source.get("tracks")
    if not isinstance(left, list) or not isinstance(right, list):
        return "INVALID_SNAPSHOT"
    if len(left) != case["count"] or len(right) != case["count"]:
        return "INCOMPLETE_EDITION"
    if not case["source_candidate"] or key != case["source_candidate"]:
        return "SOURCE_EDITION_UNVERIFIED"
    recs, tracks, sources = set(), set(), set()
    for position, (a, b) in enumerate(zip(left, right), 1):
        if not isinstance(a, dict) or not isinstance(b, dict):
            return "INVALID_SNAPSHOT"
        if any(type(x.get("disc")) is not int or x["disc"] != 1 or
               type(x.get("position")) is not int or x["position"] != position for x in (a,b)):
            return "POSITION_MISMATCH"
        rec, track, skey = a.get("recording"), a.get("track"), b.get("track_key")
        if not mbid(rec) or not mbid(track) or not isinstance(skey, str) or not norm(skey):
            return "MISSING_IDENTITY"
        if rec in recs or track in tracks or skey in sources:
            return "DUPLICATE_IDENTITY"
        recs.add(rec); tracks.add(track); sources.add(skey)
        if not norm(a.get("artist")) or norm(a.get("artist")) != norm(b.get("artist")):
            return "LABEL_MISMATCH"
        left_title, right_title = norm(a.get("title")), norm(b.get("title"))
        alias = TITLE_ALIASES.get((case_id, position, rec, track, skey))
        if not left_title or not right_title or (
            left_title != right_title and alias != (left_title, right_title)
        ):
            return "LABEL_MISMATCH"
        duration = a.get("seconds")
        peer = b.get("seconds")
        if type(duration) is not int or type(peer) is not int or not (
            15 <= duration <= 7200 and 15 <= peer <= 7200 and abs(duration-peer) <= 3
        ):
            return "DURATION_MISMATCH"
        if position == case["target"]:
            if norm(a.get("title")) not in {norm(title) for title in case["target_titles"]} or norm(a.get("artist")) != norm(case["target_artist"]):
                return "TARGET_IDENTITY_MISMATCH"
            if abs(duration-case["seconds"]) > 1:
                return "TARGET_DURATION_MISMATCH"
    return "METADATA_ALIGNED_NOT_PROOF"

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("case", choices=CASES)
    parser.add_argument("--musicbrainz", type=Path)
    parser.add_argument("--source", type=Path)
    args = parser.parse_args()
    if bool(args.musicbrainz) != bool(args.source):
        parser.error("both independent snapshots are required")
    if not args.musicbrainz:
        print(json.dumps(CASES[args.case], ensure_ascii=False, indent=2))
        return
    def load(path):
        with path.open("rb") as stream:
            raw=stream.read(1_048_577)
        if len(raw)>1_048_576:
            raise ValueError("oversized snapshot")
        return json.loads(raw)
    status = preflight(args.case, load(args.musicbrainz), load(args.source))
    print(json.dumps({"case": args.case, "status": status, "authorizes_probe": False}))
    if status != "METADATA_ALIGNED_NOT_PROOF":
        raise SystemExit(1)

if __name__ == "__main__":
    main()
