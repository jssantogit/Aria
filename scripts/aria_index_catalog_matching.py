#!/usr/bin/env python3
"""Study-only MusicBrainz↔AMS identity matching. Does not change production proof."""
from __future__ import annotations

import re
import unicodedata
from typing import Any

ISRC_RE = re.compile(r"[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
# Vietnamese đ/Đ and horned vowels do not decompose under NFD.
VIETNAMESE_MAP = str.maketrans({
    "đ": "d", "Đ": "D",
    "ơ": "o", "Ơ": "O",
    "ư": "u", "Ư": "U",
})
FEAT_RE = re.compile(
    r"\s+(?:feat\.?|ft\.?|featuring|with|prod\.?|produced by)\s+",
    re.IGNORECASE,
)
FEAT_TITLE_RE = re.compile(
    r"\s*[\(\[]\s*(?:feat\.?|ft\.?|featuring)\b[^)\]]*[\)\]]",
    re.IGNORECASE,
)
LEADING_ARTICLE_RE = re.compile(r"^(?:the|a|an)\s+", re.IGNORECASE)
CREDIT_SPLIT_RE = re.compile(
    r"\s+(?:feat\.?|ft\.?|featuring|with|and|e|&|x|vs\.?|/|,)\s+",
    re.IGNORECASE,
)
VERSION_RE = re.compile(
    r"""(?ix)
    \s*[\(\[][^)\]]*(?:
        remaster(?:ed)?|remix|live|instrumental|acoustic|akustik|
        radio(?:\s+edit)?|edit|mix|version|deluxe|mono|stereo|
        take\s*\d+|demo|karaoke|clean|explicit
    )[^)\]]*[\)\]]
    |\s+-\s+(?:
        remaster(?:ed)?(?:\s+\d{4})?|remix|live|instrumental|acoustic|
        radio\s+edit|\d{4}\s+remaster(?:ed)?
    )
    """
)
NON_ALNUM_RE = re.compile(r"[^\w\s]+", re.UNICODE)
SPACE_RE = re.compile(r"\s+")
DURATION_STRONG_MS = 3000
DURATION_META_MS = 2000

STRONG = {"AMS_ISRC_MATCH", "AMS_EXPLICIT_LINK_MATCH"}
INCONCLUSIVE = {"AMS_INCONCLUSIVE", "MB_INCONCLUSIVE"}
INFRA = {"MB_INFRA_FAILURE", "AMS_INFRA_FAILURE"}


def fold(value: str | None) -> str:
    text = unicodedata.normalize("NFKC", (value or "").strip()).translate(VIETNAMESE_MAP).casefold()
    decomposed = unicodedata.normalize("NFD", text)
    stripped = "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")
    stripped = unicodedata.normalize("NFC", stripped).translate(VIETNAMESE_MAP)
    stripped = NON_ALNUM_RE.sub(" ", stripped)
    return SPACE_RE.sub(" ", stripped).strip()


def compact(value: str | None) -> str:
    return fold(value).replace(" ", "")


def normalized_isrc(raw: str | None) -> str | None:
    if not raw:
        return None
    code = raw.strip().upper()
    return code if ISRC_RE.fullmatch(code) else None


def primary_credit(credit: str | None) -> str:
    text = (credit or "").strip()
    if not text:
        return ""
    return FEAT_RE.split(text, maxsplit=1)[0].strip()


def credit_parts(credit: str | None) -> set[str]:
    folded = fold(credit)
    if not folded:
        return set()
    parts = {fold(part) for part in CREDIT_SPLIT_RE.split(credit or "")}
    parts.add(fold(primary_credit(credit)))
    parts.add(folded)
    return {part for part in parts if part}


def title_core(title: str | None) -> str:
    text = FEAT_TITLE_RE.sub(" ", title or "")
    return fold(VERSION_RE.sub(" ", text))


def duration_close(left: Any, right: Any, window: int) -> bool:
    if left in (None, "", 0) or right in (None, "", 0):
        return True
    try:
        return abs(int(left) - int(right)) <= window
    except (TypeError, ValueError):
        return True


def titles_compatible(mb_title: str | None, ams_title: str | None) -> bool:
    if compact(mb_title) and compact(mb_title) == compact(ams_title):
        return True
    core_mb, core_ams = title_core(mb_title), title_core(ams_title)
    return bool(core_mb) and core_mb == core_ams


def credit_key(credit: str | None) -> str:
    return LEADING_ARTICLE_RE.sub("", fold(credit or "")).strip()


def credits_compatible(mb_credit: str | None, ams_credit: str | None) -> bool:
    if compact(mb_credit) and compact(mb_credit) == compact(ams_credit):
        return True
    if credit_key(mb_credit) and credit_key(mb_credit) == credit_key(ams_credit):
        return True
    mb_parts, ams_parts = credit_parts(mb_credit), credit_parts(ams_credit)
    mb_parts = {LEADING_ARTICLE_RE.sub("", part).strip() for part in mb_parts}
    ams_parts = {LEADING_ARTICLE_RE.sub("", part).strip() for part in ams_parts}
    if not mb_parts or not ams_parts:
        return False
    if credit_key(primary_credit(mb_credit)) and credit_key(primary_credit(mb_credit)) == credit_key(primary_credit(ams_credit)):
        return True
    return bool(mb_parts & ams_parts)


def album_compatible(release_titles: list[str] | set[str] | None, album: str | None) -> bool:
    if not album or not release_titles:
        return False
    target = fold(album)
    return any(fold(title) == target or title_core(title) == title_core(album) for title in release_titles)


def search_queries(title: str | None, credit: str | None, isrcs: list[str] | None) -> list[str]:
    queries: list[str] = []
    title = (title or "").strip()
    credit = (credit or "").strip()
    primary = primary_credit(credit)
    for raw in (
        f"{title} {credit}".strip(),
        f"{title} {primary}".strip(),
        title,
        *(normalized_isrc(code) or "" for code in (isrcs or [])[:2]),
        fold(f"{title} {primary}"),
    ):
        query = SPACE_RE.sub(" ", raw).strip()[:120]
        if query and query not in queries:
            queries.append(query)
    return queries


def _candidate_id(row: dict[str, Any]) -> str:
    return str(row.get("id") or "")


def _unique(rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    seen: dict[str, dict[str, Any]] = {}
    for row in rows:
        ident = _candidate_id(row)
        if ident and ident not in seen:
            seen[ident] = row
    return list(seen.values())


def _rank(evidence: dict[str, Any], row: dict[str, Any]) -> tuple:
    album_hit = album_compatible(evidence.get("release_titles"), row.get("album"))
    duration_delta = 10**9
    if evidence.get("duration_ms") and row.get("duration_ms"):
        duration_delta = abs(int(evidence["duration_ms"]) - int(row["duration_ms"]))
    return (0 if album_hit else 1, duration_delta, _candidate_id(row))


def _tie_break(evidence: dict[str, Any], rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    unique = _unique(rows)
    if len(unique) <= 1:
        return unique
    ranked = sorted(unique, key=lambda row: _rank(evidence, row))
    best = _rank(evidence, ranked[0])
    winners = [row for row in ranked if _rank(evidence, row)[:2] == best[:2]]
    return winners


def match_identity(evidence: dict[str, Any], candidates: list[dict[str, Any]],
                   linked_rows: list[dict[str, Any]] | None = None,
                   search_complete: bool = True) -> dict[str, Any]:
    """Return study identity status. Strong proof still requires ISRC or explicit link."""
    linked_rows = linked_rows or []
    mb_isrcs = {code for code in (normalized_isrc(x) for x in evidence.get("isrcs") or []) if code}
    pool = _unique(list(candidates) + list(linked_rows))
    compatible = [
        row for row in pool
        if titles_compatible(evidence.get("title"), row.get("title"))
        and credits_compatible(evidence.get("credit"), row.get("artist"))
    ]

    # Exact ISRC is strong proof even when the store title or credit differs.
    # Duration is recorded by the caller; it does not veto a unique ISRC.
    isrc_hits = [row for row in pool if normalized_isrc(row.get("isrc")) in mb_isrcs]
    isrc_hits = _tie_break(evidence, isrc_hits)
    if isrc_hits:
        chosen = sorted(isrc_hits, key=lambda row: _rank(evidence, row))[0]
        cause = "isrc"
        if evidence.get("duration_ms") and chosen.get("duration_ms"):
            delta = abs(int(evidence["duration_ms"]) - int(chosen["duration_ms"]))
            if delta > DURATION_STRONG_MS:
                cause = "isrc_duration_disagrees"
        return _result("AMS_ISRC_MATCH", chosen, cause)

    link_ids = {str(x) for x in evidence.get("linked_song_ids") or []}
    link_hits = []
    for row in pool:
        if _candidate_id(row) not in link_ids:
            continue
        isrc_agrees = normalized_isrc(row.get("isrc")) in mb_isrcs
        duration_ok = duration_close(evidence.get("duration_ms"), row.get("duration_ms"), 5000)
        if isrc_agrees or duration_ok:
            link_hits.append(row)
    link_hits = _tie_break(evidence, link_hits)
    if link_hits:
        chosen = sorted(link_hits, key=lambda row: _rank(evidence, row))[0]
        status = "AMS_ISRC_MATCH" if normalized_isrc(chosen.get("isrc")) in mb_isrcs else "AMS_EXPLICIT_LINK_MATCH"
        return _result(status, chosen, "explicit_link")

    meta = [
        row for row in compatible
        if duration_close(evidence.get("duration_ms"), row.get("duration_ms"), DURATION_META_MS)
    ]
    meta = _tie_break(evidence, meta)
    if len(meta) == 1:
        cause = "unique_metadata"
        if mb_isrcs and normalized_isrc(meta[0].get("isrc")) and normalized_isrc(meta[0].get("isrc")) not in mb_isrcs:
            cause = "isrc_mismatch"
        elif not mb_isrcs:
            cause = "missing_isrc"
        return _result("AMS_METADATA_ONLY", meta[0], cause)
    if len(meta) > 1:
        return _result("AMS_INCONCLUSIVE", None, "ambiguous_candidates")

    if not search_complete:
        # A failed AMS lookup is infrastructure, not a catalog ambiguity.
        return _result("AMS_INFRA_FAILURE", None, "ams_search_incomplete")
    if link_ids and not linked_rows:
        # Search finished: unresolved Apple IDs are a catalog/region miss, not ambiguity.
        cause = "ams_link_unresolved" if not pool else classify_no_proof(evidence, pool)
        return _result("AMS_NO_PROOF", None, cause)
    if not pool:
        return _result("AMS_NO_PROOF", None, "catalog_br_absent")
    return _result("AMS_NO_PROOF", None, classify_no_proof(evidence, pool))


def classify_no_proof(evidence: dict[str, Any], pool: list[dict[str, Any]]) -> str:
    title_hits = [row for row in pool if titles_compatible(evidence.get("title"), row.get("title"))]
    credit_hits = [row for row in pool if credits_compatible(evidence.get("credit"), row.get("artist"))]
    if title_hits and not credit_hits:
        if any(FEAT_RE.search(evidence.get("credit") or "") or FEAT_RE.search(row.get("artist") or "")
               for row in title_hits):
            return "credit_feat_mismatch"
        if _has_diacritics(evidence.get("credit")):
            return "diacritics_or_script"
        return "credit_mismatch"
    if credit_hits and not title_hits:
        if any(title_core(evidence.get("title")) == title_core(row.get("title")) for row in credit_hits):
            return "title_version_mismatch"
        return "title_mismatch"
    if title_hits and credit_hits:
        duration_hits = [
            row for row in title_hits
            if credits_compatible(evidence.get("credit"), row.get("artist"))
            and not duration_close(evidence.get("duration_ms"), row.get("duration_ms"), DURATION_META_MS)
        ]
        if duration_hits:
            return "duration_mismatch"
        mb_isrcs = {code for code in (normalized_isrc(x) for x in evidence.get("isrcs") or []) if code}
        if mb_isrcs:
            return "isrc_mismatch"
        return "ambiguous_candidates"
    if _has_diacritics(evidence.get("title")) or _has_diacritics(evidence.get("credit")):
        return "diacritics_or_script"
    return "catalog_br_absent"


def _has_diacritics(value: str | None) -> bool:
    text = unicodedata.normalize("NFKC", value or "")
    if any(ch in "đĐơƠưƯ" for ch in text):
        return True
    decomposed = unicodedata.normalize("NFD", text)
    return any(unicodedata.category(ch) == "Mn" for ch in decomposed) or any(ord(ch) > 127 for ch in text)


def classify_baseline_inconclusive(row: dict[str, Any]) -> str:
    status = row.get("identity_status") or row.get("baseline_status")
    mb_http = str(row.get("mb_http") or "")
    if status == "MB_INCONCLUSIVE" or mb_http.startswith("http5") or mb_http in {"http429", "transport_or_decode_error"}:
        if mb_http == "http503":
            return "mb_http_503"
        if mb_http == "http429":
            return "mb_http_429"
        if mb_http.startswith("http"):
            return "mb_http_error"
        return "mb_transport"
    if status == "AMS_INCONCLUSIVE":
        if row.get("search_complete") is False:
            return "ams_search_incomplete"
        return "ams_link_unresolved"
    return "other"


def _result(status: str, row: dict[str, Any] | None, cause: str) -> dict[str, Any]:
    labels = list(row.get("genre_names") or []) if row else []
    return {
        "identity_status": status,
        "cause": cause,
        "ams_id": None if row is None else _candidate_id(row),
        "ams_title": None if row is None else row.get("title"),
        "ams_artist": None if row is None else row.get("artist"),
        "ams_album": None if row is None else row.get("album"),
        "ams_isrc": None if row is None else normalized_isrc(row.get("isrc")),
        "ams_labels": labels,
        "store_url": None if row is None else row.get("store_url"),
        "strong": status in STRONG,
    }


def summarize(rows: list[dict[str, Any]], status_key: str = "identity_status") -> dict[str, Any]:
    from collections import Counter, defaultdict
    by_tier: dict[str, Counter] = defaultdict(Counter)
    causes = Counter()
    for row in rows:
        tier = row.get("tier") or "?"
        status = row.get(status_key)
        by_tier[tier][status] += 1
        by_tier["ALL"][status] += 1
        if status in INCONCLUSIVE:
            causes[row.get("cause") or classify_baseline_inconclusive(row)] += 1
    def rates(counter: Counter, n: int) -> dict[str, Any]:
        infra = counter["MB_INFRA_FAILURE"] + counter["AMS_INFRA_FAILURE"]
        rated = n - infra
        strong = counter["AMS_ISRC_MATCH"] + counter["AMS_EXPLICIT_LINK_MATCH"]
        inconclusive = counter["AMS_INCONCLUSIVE"] + counter["MB_INCONCLUSIVE"]
        return {
            "n": n,
            "n_rated": rated,
            "infra_failure": infra,
            "strong": strong,
            "metadata_only": counter["AMS_METADATA_ONLY"],
            "no_proof": counter["AMS_NO_PROOF"],
            "inconclusive": inconclusive,
            "confirmation_rate": round(100.0 * strong / rated, 1) if rated else 0.0,
            "inconclusive_rate": round(100.0 * inconclusive / rated, 1) if rated else 0.0,
        }
    tiers = {}
    for tier, counter in sorted(by_tier.items()):
        n = sum(counter.values())
        tiers[tier] = rates(counter, n)
    return {"tiers": tiers, "inconclusive_causes": dict(causes)}
