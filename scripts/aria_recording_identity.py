"""Recording evidence shared by country charts and retrospective playlists."""
import json
import re
import unicodedata
from collections import defaultdict


def isrc(value):
    if not isinstance(value, str):
        return None
    value = value.strip().upper()
    if not re.fullmatch(r"[A-Z]{2}-?[A-Z0-9]{3}-?[0-9]{2}-?[0-9]{5}", value):
        return None
    return value.replace("-", "")


def owners_by_isrc(db, codes):
    # Never eliminate a conflicting edition or video before testing uniqueness.
    # A single JSON parameter avoids SQLite's bound-variable limit.
    codes = sorted({isrc(c) for c in codes} - {None})
    result = defaultdict(set)
    if codes:
        for rid, code in db.execute(
                "SELECT recording,isrc FROM base.disc_isrc WHERE isrc IN "
                "(SELECT value FROM json_each(?))", (json.dumps(codes),)):
            result[code].add(rid)
    return result


def duration_matches(a, b, tolerance=2000):
    return type(a) is int and type(b) is int and min(a, b) > 0 and abs(a-b) <= tolerance


def key(value):
    value = unicodedata.normalize("NFKC", value or "").casefold()
    return " ".join("".join(c if unicodedata.category(c)[0] in "LMNS" else " " for c in value).split())


def credit(value):
    # Keep the principal artist, every guest, and their order.
    return key(re.sub(r"\s+(?:&|feat\.?|ft\.?|featuring)\s+", ", ", value or "", flags=re.I))


def signature(title, artist):
    # Handle a featured credit moved between the title and the artist field.
    # Never discard a guest or a version qualifier.
    m = re.fullmatch(r"(.+?)\s*[\[(](?:feat\.?|ft\.?|featuring)\s+([^()\[\]]+)[\])]", title, re.I)
    if m and credit(m[2]):
        return key(m[1]), credit(artist) + " " + credit(m[2])
    return key(title), credit(artist)


def agrees(x, item):
    left = signature(x["title"] or "", x["credit"])
    right = signature(item["title"] or "", item["credit"])
    return bool(all(left) and credit(x["credit"]) and credit(item["credit"])
                and left == right and duration_matches(x["duration_ms"], item["duration_ms"]))


def decide(owners,native,linked,verified,similar,videos):
    if linked and native is None:return "native_outside_snapshot"
    if native is not None and owners and native not in owners:return "id_conflict"
    if len(owners)>1:return "shared_isrc"
    target=next(iter(owners),native)
    if target is not None:
        if target in videos:return "video_only_id"
        if target in verified:return "verified_isrc" if owners else "verified_native"
        return "id_metadata_disagreement"
    if len(verified)>1:return "multiple_metadata_candidates"
    if verified:return "unique_metadata_candidate"
    return "partial_metadata" if similar else "no_match"

def catalog_identity(evidence, candidates):
    """Separate the study's identifier evidence from a recording decision."""
    codes = {isrc(v) for v in evidence.get("isrcs", [])} - {None}
    explicit = {str(v) for v in evidence.get("linked_song_ids", []) if v}
    owners, verified, videos, seen = set(), set(), set(), {}
    if evidence.get("is_video"):
        return "video_only_id"
    if len(explicit) > 1:
        return "ambiguous_native"
    for row in candidates:
        ident = str(row.get("id") or "")
        if not ident:
            continue
        code = isrc(row.get("isrc"))
        if row.get("isrc") and not code:
            return "invalid_isrc"
        item = dict(title=row.get("title"),credit=row.get("artist"),duration_ms=row.get("duration_ms"))
        fingerprint = (code, item, bool(row.get("is_video")))
        if ident in seen and seen[ident] != fingerprint:
            return "id_conflict"
        seen[ident] = fingerprint
        if code in codes:
            owners.add(ident)
        elif code and codes and ident in explicit:
            return "id_conflict"
        if row.get("is_video"):
            videos.add(ident)
        elif agrees(evidence, item):
            verified.add(ident)
    native = next(iter(explicit & seen.keys()), None)
    return decide(owners, native, bool(explicit), verified, set(), videos)
