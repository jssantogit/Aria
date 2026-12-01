#!/usr/bin/env python3
"""Bounded public API observation, not a catalogue or semantic ranking gate."""
import argparse
import json
import os
from collections import Counter
from pathlib import Path
from uuid import UUID
from catalog_178_musicbrainz_live_probe import PublicMusicBrainz
from urllib.error import HTTPError

TAGS = ("indie pop", "alternative rock", "trap", "house", "neo soul", "jazz fusion",
        "death metal", "black metal", "baroque", "indie folk", "dark ambient", "post-punk")
LIMIT = 50
FOLLOWUP_TAGS = ("alternative rock", "house", "neo soul", "indie folk", "post-punk")

def mbid(value):
    if not isinstance(value, str):
        return False
    try:
        return str(UUID(value)) == value.lower()
    except ValueError:
        return False

def exact_vote(row, tag):
    entries = row.get("tags")
    if not isinstance(entries, list):
        return None
    exact = [t.get("count") for t in entries if isinstance(t, dict)
             and isinstance(t.get("name"), str) and t["name"].strip().casefold() == tag]
    return exact[0] if len(exact) == 1 and type(exact[0]) is int else None

def artist_ids(row):
    credits = row.get("artist-credit")
    if not isinstance(credits, list) or not credits:
        return None
    ids = []
    for c in credits:
        artist = c.get("artist") if isinstance(c, dict) else None
        if not isinstance(artist, dict) or not mbid(artist.get("id")):
            return None
        ids.append(artist["id"].lower())
    return tuple(ids)

def audio_release(row):
    return row.get("video") is not True and any(
        isinstance(r, dict) and mbid(r.get("id")) and
        str(r.get("status", "")).casefold() == "official" and
        isinstance(r.get("release-group"), dict) and
        str(r["release-group"].get("primary-type", "")).casefold() in {"album", "ep", "single"}
        for r in row.get("releases", []) or [])

def summarize(rows, tag):
    counts = Counter(r.get("id").lower() for r in rows if isinstance(r, dict) and mbid(r.get("id")))
    admitted = [r for r in rows if isinstance(r, dict) and mbid(r.get("id"))
                and counts[r["id"].lower()] == 1 and isinstance(r.get("title"), str)
                and r["title"].strip() and artist_ids(r) and r.get("video") is not True]
    positive = [(r, exact_vote(r, tag)) for r in admitted]
    positive = [(r, n) for r, n in positive if n is not None and n > 0]
    official = [(r, n) for r, n in positive if audio_release(r)]
    return {
        "raw_rows": len(rows), "duplicate_mbid_rows": sum(n for n in counts.values() if n > 1),
        "valid_unique_recordings": len(admitted),
        "positive_exact_tag": len(positive),
        "tag_missing_or_invalid": sum(exact_vote(r, tag) is None for r in admitted),
        "vote_histogram": dict(sorted(Counter(n for _, n in positive).items())),
        "at_least_two_votes": sum(n >= 2 for _, n in positive),
        "distinct_artist_credits": len({artist_ids(r) for r, _ in positive}),
        "official_audio_with_positive_tag": len(official),
        "official_audio_two_votes": sum(n >= 2 for _, n in official),
        "positive_with_isrc": sum(isinstance(r.get("isrcs"), list) and bool(r["isrcs"])
                                  for r, _ in positive),
        "target_12_met": len(official) >= 12,
    }

def read_page(client, query, offset):
    d = client.get("recording", "", query=query, dismax="false", limit=str(LIMIT), offset=str(offset))
    rows, total = d.get("recordings"), d.get("count")
    if not isinstance(rows, list) or len(rows) > LIMIT or type(total) is not int or total < 0 or d.get("offset") != offset:
        raise ValueError("Invalid search page")
    if offset + len(rows) > total or (not rows and offset < total):
        raise ValueError("Inconsistent page")
    return rows, total

def failure(stage, exc):
    return {"stage": stage, "error_type": type(exc).__name__,
            "http_status": exc.code if isinstance(exc, HTTPError) else None}

def observe(client, tag):
    query = f'tag:"{tag}"'
    official_query = query + " AND status:official"
    report = {"tag": tag, "status": "partial", "errors": [],
              "total_search_hits": None, "official_search_hits": None,
              "official_pages": 0, "unrestricted_sample": None,
              "official_sample": None, "lookup": None}
    official = []
    # Prioritize the actual requirement. Preserve successful pages even if
    # a later page, comparison query, or lookup is temporarily unavailable.
    try:
        official, total = read_page(client, official_query, 0)
        report["official_search_hits"] = total
        report["official_pages"] = 1
        report["official_sample"] = summarize(official, tag)
    except Exception as exc:
        report["errors"].append(failure("official_page_1", exc))
    if report["official_pages"] and len(official) < report["official_search_hits"]:
        try:
            more, total = read_page(client, official_query, len(official))
            if total != report["official_search_hits"]:
                raise ValueError("Search count changed during pagination")
            official += more
            report["official_pages"] += 1
            report["official_sample"] = summarize(official, tag)
        except Exception as exc:
            report["errors"].append(failure("official_page_2", exc))
    sample = next((r for r in official if isinstance(r, dict) and mbid(r.get("id"))
                   and exact_vote(r, tag) is not None and exact_vote(r, tag) > 0
                   and audio_release(r) and artist_ids(r)), None)
    if sample is not None:
        try:
            detail = client.get("recording", sample["id"], inc="tags+artist-credits+isrcs")
            same = (detail.get("id") == sample["id"] and detail.get("title") == sample.get("title")
                    and artist_ids(detail) == artist_ids(sample))
            vote = exact_vote(detail, tag)
            report["lookup"] = {"same_identity": bool(same), "positive_exact_tag": bool(vote is not None and vote > 0),
                                "same_vote_count": vote == exact_vote(sample, tag)}
            if not all(report["lookup"].values()):
                report["errors"].append({"stage": "lookup", "error_type": "EvidenceMismatch", "http_status": None})
        except Exception as exc:
            report["errors"].append(failure("lookup", exc))
    try:
        raw, total = read_page(client, query, 0)
        report["total_search_hits"] = total
        report["unrestricted_sample"] = summarize(raw, tag)
    except Exception as exc:
        report["errors"].append(failure("unrestricted_page", exc))
    if not report["errors"]:
        report["status"] = "observed"
    elif report["official_sample"] is None and report["unrestricted_sample"] is None:
        report["status"] = "error"
    return report

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--followup", action="store_true", help="Only five unresolved scenarios from run 46768010310")
    args = parser.parse_args()
    tags = FOLLOWUP_TAGS if args.followup else TAGS
    client = PublicMusicBrainz(interval=2.5, timeout=20, max_http_requests=30 if args.followup else 60)
    reports = []
    for tag in tags:
        result = observe(client, tag)
        reports.append(result)
        print("MB_RECORDING_TAG " + json.dumps(result, sort_keys=True), flush=True)
    report = {"scope": "public_musicbrainz_recording_tag_observation",
              "head_sha": os.getenv("GITHUB_SHA"), "requests": len(client.requests),
              "followup_of": 46768010310 if args.followup else None,
              "scenarios": reports}
    Path("recording-tag-audit.json").write_text(json.dumps(report, indent=2) + "\\n", encoding="utf-8")
    return 0 if all(r["status"] == "observed" for r in reports) else 1

if __name__ == "__main__":
    raise SystemExit(main())
