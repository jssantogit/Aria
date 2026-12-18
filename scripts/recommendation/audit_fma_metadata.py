"""Aggregate-only FMA metadata audit; no audio access, training or license approval."""
import argparse
import csv
import hashlib
import io
import json
import re
import unicodedata
import zipfile
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlsplit

from plan_acoustic_corpus import FIELDS, license_candidate

FMA_SHA1 = "f0df49ffe5f2a6008d7dc83c6915b31835dfe733"
FREETZAN_SHA256 = "e003ec4b7684932ff051594e53b6d87e7158757f1623ec0c2e83e9f3cbf364c8"
MAX_ARCHIVE = 400 * 1024 * 1024
MAX_MEMBER = 512 * 1024 * 1024
MAX_ROWS = 200_000
PHASES = {"training": "CALIBRATION", "validation": "VALIDATION"}
GENRES = {"Blues", "Classical", "Country", "Easy Listening", "Electronic", "Experimental", "Folk",
          "Hip-Hop", "Instrumental", "International", "Jazz", "Old-Time / Historic", "Pop", "Rock",
          "Soul-RnB", "Spoken"}
RAW_FIELDS = {"track_id", "artist_id", "artist_name", "track_title", "track_url", "license_url", "license_title"}
CURATED_FIELDS = {("artist", "id"), ("artist", "name"), ("set", "split"), ("track", "title"),
                  ("track", "license"), ("track", "genre_top"), ("track", "duration")}


def identity(value):
    if not re.fullmatch(r"[1-9][0-9]{0,8}", value.strip()):
        raise ValueError("invalid source identifier")
    return int(value)


def normalized(value):
    return " ".join(unicodedata.normalize("NFKC", value).casefold().split())


def dict_rows(stream, fields):
    reader = csv.DictReader(stream)
    if not reader.fieldnames or len(reader.fieldnames) != len(set(reader.fieldnames)) or not fields <= set(reader.fieldnames):
        raise ValueError("missing or duplicate source columns")
    for i, row in enumerate(reader, 1):
        if i > MAX_ROWS or None in row or any(v is None for v in row.values()):
            raise ValueError("invalid or oversized source table")
        yield row


def denylist(stream):
    tracks, artists, names = set(), set(), set()
    for row in dict_rows(stream, FIELDS):
        track, artist = identity(row["track_id"]), identity(row["artist_id"])
        if track in tracks:
            raise ValueError("duplicate FreeTZAN identity")
        tracks.add(track)
        artists.add(artist)
        name = normalized(row["artist_name"])
        if name:
            names.add(name)
    if not tracks:
        raise ValueError("empty FreeTZAN exclusion inventory")
    return tracks, artists, names


def curated_rows(stream):
    reader = csv.reader(stream)
    top, bottom, index = next(reader), next(reader), next(reader)
    if len(top) != len(bottom) or len(top) != len(index) or index[0] != "track_id" or any(index[1:]):
        raise ValueError("unexpected FMA multiheader")
    keys = list(zip(top[1:], bottom[1:]))
    if len(keys) != len(set(keys)) or not CURATED_FIELDS <= set(keys):
        raise ValueError("missing or duplicate FMA curated columns")
    seen = set()
    for i, row in enumerate(reader, 1):
        if i > MAX_ROWS or len(row) != len(top):
            raise ValueError("invalid or oversized FMA curated table")
        track = identity(row[0])
        if track in seen:
            raise ValueError("duplicate FMA track identity")
        seen.add(track)
        yield track, dict(zip(keys, row[1:]))


def source_reference(value):
    try:
        url = urlsplit(value.strip())
        return (url.scheme in {"http", "https"} and url.hostname in {"freemusicarchive.org", "www.freemusicarchive.org"}
                and not url.username and not url.password and not url.port and url.path.startswith("/music/")
                and len(url.path) > len("/music/") and not url.query and not url.fragment)
    except ValueError:
        return False


def compatible_license(title, value):
    """Conservative positive title agreement; never infer license from a title alone."""
    try:
        if not license_candidate(value):
            return False
        path = urlsplit(value.strip()).path.rstrip("/")
        label = normalized(title)
        if path.startswith("/licenses/by/"):
            version = path.rsplit("/", 1)[-1]
            match = re.fullmatch(r"attribution(?: (2\.0|2\.5|3\.0|4\.0)(?: (?:international|unported|generic))?)?", label)
            return bool(match and (match[1] is None or match[1] == version))
        return label in {"cc0", "cc0 1.0", "cc0 1.0 universal", "public domain dedication", "cc0 1.0 universal (cc0 1.0) public domain dedication"}
    except ValueError:
        return False


def audit(curated, raw, excluded, *, candidate_sink=None):
    deny_tracks, deny_artists, deny_names = excluded
    rows, artist_splits, name_splits = {}, defaultdict(set), defaultdict(set)
    source_count = 0
    for track, row in curated_rows(curated):
        source_count += 1
        split = row["set", "split"].strip()
        if split not in {"training", "validation", "test"}:
            raise ValueError("unknown FMA split")
        artist = identity(row["artist", "id"])
        name = normalized(row["artist", "name"])
        artist_splits[artist].add(split)
        if name:
            name_splits[name].add(split)
        if split == "test":
            continue  # no title, rights details or test identity retained in candidates
        rows[track] = (artist, name, split, row["track", "title"], row["track", "license"],
                       row["track", "genre_top"], row["track", "duration"])

    counts = Counter()
    accepted = {}
    raw_seen = set()
    for raw_row in dict_rows(raw, RAW_FIELDS):
        track = identity(raw_row["track_id"])
        if track in raw_seen:
            raise ValueError("duplicate FMA raw identity")
        raw_seen.add(track)
        if track not in rows:
            continue
        artist, name, split, title, license_title, genre, duration = rows[track]
        if track in deny_tracks or artist in deny_artists or name in deny_names:
            counts["freetzan_overlap"] += 1
            continue
        if len(artist_splits[artist]) != 1 or (name and len(name_splits[name]) != 1):
            counts["cross_phase_artist_or_name"] += 1
            continue
        if not name or name in {"various artists", "various", "unknown", "unknown artist"} or not normalized(title):
            counts["ambiguous_attribution"] += 1
            continue
        if (raw_row["artist_id"].strip() != str(artist) or normalized(raw_row["artist_name"]) != name
                or normalized(raw_row["track_title"]) != normalized(title)
                or not normalized(license_title) or normalized(raw_row["license_title"]) != normalized(license_title)):
            counts["raw_curated_disagreement"] += 1
            continue
        if not compatible_license(license_title, raw_row["license_url"]):
            counts["outside_conservative_license_subset"] += 1
            continue
        if not source_reference(raw_row["track_url"]):
            counts["missing_source_reference"] += 1
            continue
        if genre not in GENRES or not duration.isdigit() or int(duration) < 30:
            counts["missing_genre_or_short_duration"] += 1
            continue
        accepted[track] = (PHASES[split], artist, name, normalized(title), genre)
    counts["missing_raw_identity"] = len(rows.keys() - raw_seen)
    # Duplicate title/artist labels are not proof of equivalence: withhold all
    # members instead of choosing a purported canonical recording.
    labels = Counter((name, title) for _, _, name, title, _ in accepted.values())
    phases = {}
    # The optional in-process sink is exclusively for a numeric feature benchmark.
    # Retain only accepted non-test identities after ALL metadata exclusions.
    retained_candidates = {track: (phase, artist, name, genre)
                           for track, (phase, artist, name, title, genre) in accepted.items()
                           if labels[name, title] == 1}
    for phase in PHASES.values():
        retained = [r for r in retained_candidates.values() if r[0] == phase]
        phases[phase] = {"candidates": len(retained), "artist_groups": len({r[1] for r in retained}),
                         "genres": dict(sorted(Counter(r[3] for r in retained).items()))}
    counts["ambiguous_duplicate_label"] = sum(labels[r[2], r[3]] > 1 for r in accepted.values())
    if sum(counts.values()) + sum(p["candidates"] for p in phases.values()) != len(rows):
        raise ValueError("candidate denominator mismatch")
    if candidate_sink is not None:
        candidate_sink(retained_candidates.copy())
    return {"status": "METADATA_AUDIT_ONLY", "audio_authorized": False, "rights_review_required": True,
            "source_tracks": source_count, "non_test_tracks": len(rows), "phases": phases,
            "excluded": dict(sorted(counts.items())), "test_sealed": True,
            "limitations": ["metadata_does_not_verify_recording_identity_or_audio_hash",
                            "artist_aliases_and_audio_duplicates_require_review",
                            "no_holdout_expansion_or_selection"]}


def archive_digests(path):
    sha1, sha256, size = hashlib.sha1(), hashlib.sha256(), 0
    with path.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            size += len(chunk)
            if size > MAX_ARCHIVE:
                raise ValueError("FMA metadata archive too large")
            sha1.update(chunk)
            sha256.update(chunk)
    if sha1.hexdigest() != FMA_SHA1:
        raise ValueError("FMA published archive checksum mismatch")
    return sha256.hexdigest()


def member(archive, name, max_bytes=MAX_MEMBER):
    matches = [x for x in archive.infolist() if x.filename == name]
    if len(matches) != 1 or matches[0].is_dir() or not 0 < matches[0].file_size <= max_bytes:
        raise ValueError("missing, duplicate or oversized FMA CSV member")
    return io.TextIOWrapper(archive.open(matches[0]), encoding="utf-8-sig", newline="")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fma_metadata_zip", type=Path)
    parser.add_argument("freetzan_metadata_csv", type=Path)
    args = parser.parse_args()
    csv.field_size_limit(2 * 1024 * 1024)
    with args.freetzan_metadata_csv.open("rb") as stream:
        data = stream.read(4 * 1024 * 1024 + 1)
    if len(data) > 4 * 1024 * 1024 or hashlib.sha256(data).hexdigest() != FREETZAN_SHA256:
        raise ValueError("FreeTZAN exclusion inventory digest mismatch")
    denied = denylist(io.StringIO(data.decode("utf-8-sig"), newline=""))
    if len(denied[0]) != 1200:
        raise ValueError("unexpected FreeTZAN exclusion inventory size")
    digest = archive_digests(args.fma_metadata_zip)
    with zipfile.ZipFile(args.fma_metadata_zip) as archive:
        with member(archive, "fma_metadata/tracks.csv") as curated, member(archive, "fma_metadata/raw_tracks.csv") as raw:
            result = audit(curated, raw, denied)
    if result["source_tracks"] != 106574:
        raise ValueError("unexpected FMA curated inventory size")
    result["archive_sha256"] = digest
    result["published_archive_sha1"] = FMA_SHA1
    result["freetzan_exclusion_sha256"] = FREETZAN_SHA256
    print("ARIA_FMA_METADATA_AUDIT " + json.dumps(result, sort_keys=True, allow_nan=False))


if __name__ == "__main__":
    main()
