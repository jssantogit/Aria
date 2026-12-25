#!/usr/bin/env python3
"""Replay specialist metadata evidence and nominate bounded discography checks."""
from __future__ import annotations

import argparse
import json
import re
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlsplit

from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_specialist_metadata_pilot import linked_urls, text_key, mbid


def unique(rows, field):
    result = {row[field]: row for row in rows}
    if len(result) != len(rows):
        raise ValueError("duplicate evidence identity")
    return result


def prepare_artists(hints, verification):
    seeded = unique(hints["candidates"], "mbid")
    observed = unique(verification["rows"], "mbid")
    if set(seeded) != set(observed) or verification["count"] != len(seeded):
        raise ValueError("specialist AMS sample join mismatch")
    good = []
    by_source = defaultdict(Counter)
    for identity, item in observed.items():
        seed = seeded[identity]
        if set(item["sources"]) != set(seed["sources"]) or item["proof"] != seed["proof"]:
            raise ValueError("specialist source/proof mismatch")
        for source in seed["sources"]:
            by_source[source][item["status"]] += 1
        if item["status"] == "br_exact_id_and_name":
            good.append({**seed, "artwork_declared": item["artwork_declared"]})
    counts = Counter(row["status"] for row in observed.values())
    if dict(counts) != verification.get("summary"):
        raise ValueError("verification summary mismatch")
    # Round-robin specialist source scopes, do not duplicate an artist across sources.
    chosen, seen = [], set()
    queues = {source: [row for row in good if source in row["sources"]]
              for source in sorted(by_source)}
    while len(chosen) < 6:
        progress = False
        for source, queue in queues.items():
            while queue and queue[0]["mbid"] in seen:
                queue.pop(0)
            if queue:
                row = queue.pop(0)
                chosen.append(row)
                seen.add(row["mbid"])
                progress = True
                if len(chosen) == 6:
                    break
        if not progress:
            break
    return {
        "artist_ams_summary": {"tested": len(seeded), "verified": len(good), "outcomes": dict(counts),
                               "by_source": {k: dict(v) for k, v in by_source.items()},
                               "artwork_declared": sum(row["artwork_declared"] for row in good)},
        "artist_seeds": chosen,
    }


def apple_album_id(url):
    try:
        p = urlsplit(url)
        if p.scheme != "https" or p.hostname not in {"music.apple.com", "itunes.apple.com"} or p.username or p.password:
            return None
        hit = re.fullmatch(r"/[a-z]{2}/album/(?:[^/]+/)?([1-9][0-9]{0,19})/?", p.path)
        return hit.group(1) if hit else None
    except ValueError:
        return None


def prepare_jazz(pilot, cache):
    client = MusicBrainzClient(cache)
    seeds, outcomes = [], []
    for row in pilot["jazz_releases"]:
        if row.get("status") != "confirmed_release_group":
            continue
        gid = mbid(row.get("release_group_mbid"))
        if not gid:
            raise ValueError("invalid group")
        status, group, _ = client.get(f"release-group/{gid}?fmt=json&inc=url-rels+artist-credits", retries=1)
        base = {"release_group_mbid": gid, "catalog": row["catalog"]}
        if not group or group.get("id") != gid:
            outcomes.append({**base, "status": "mb_release_group_unavailable", "http": status}); continue
        names = {text_key(c.get("name")) for c in group.get("artist-credit", []) if isinstance(c, dict)}
        names |= {text_key((c.get("artist") or {}).get("name")) for c in group.get("artist-credit", []) if isinstance(c, dict)}
        if text_key(group.get("title")) != text_key(row["title"]) or text_key(row["artist"]) not in names:
            outcomes.append({**base, "status": "mb_release_group_metadata_conflict"}); continue
        ids = {x for x in (apple_album_id(url) for url in linked_urls(group)) if x}
        if len(ids) != 1:
            outcomes.append({**base, "status": "no_exact_apple_group_link" if not ids else "ambiguous_apple_group_links"}); continue
        seeds.append({**base, "apple_id": next(iter(ids)), "title": group["title"], "artist": row["artist"]})
    return {"jazz_seeds": seeds, "jazz_prepare_outcomes": outcomes}


def main():
    p = argparse.ArgumentParser()
    for name in ("hints", "verification", "pilot", "cache", "output"):
        p.add_argument("--" + name, type=Path, required=True)
    a = p.parse_args()
    def read(path):
        return json.loads(path.read_text(encoding="utf-8"))
    prepared = prepare_artists(read(a.hints), read(a.verification))
    print("SPECIALIST_AMS_REPLAY", json.dumps(prepared["artist_ams_summary"], ensure_ascii=False))
    prepared.update(prepare_jazz(read(a.pilot), a.cache))
    print("SPECIALIST_DISCOGRAPHY_SEEDS", len(prepared["artist_seeds"]), "JAZZ_LINKED_GROUPS", len(prepared["jazz_seeds"]))
    print("JAZZ_PREPARATION", dict(Counter(x["status"] for x in prepared["jazz_prepare_outcomes"])))
    a.output.write_text(json.dumps(prepared, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
