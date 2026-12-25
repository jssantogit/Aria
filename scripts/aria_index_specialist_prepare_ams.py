#!/usr/bin/env python3
"""Prepare artist-equivalent hints from the corroborated specialist pilot."""
from __future__ import annotations

import argparse
import json
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlencode, urlsplit

from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_specialist_metadata_pilot import get_json, linked_urls, apple_hint, mbid


def claim_values(entity, prop):
    claims = [x for x in entity.get("claims", {}).get(prop, []) if x.get("rank") != "deprecated"]
    preferred = [x for x in claims if x.get("rank") == "preferred"]
    values = {x.get("mainsnak", {}).get("datavalue", {}).get("value")
              for x in (preferred or claims) if isinstance(
                  x.get("mainsnak", {}).get("datavalue", {}).get("value"), str)}
    return values


def apple_ids(links):
    return {urlsplit(link).path.rstrip("/").rsplit("/", 1)[-1] for link in links if apple_hint(link)}


def reconcile_ids(direct, wikidata):
    if len(direct) > 1 or len(wikidata) > 1 or (direct and wikidata and direct != wikidata):
        return None, "ambiguous_apple_id"
    if direct:
        return next(iter(direct)), "musicbrainz_apple_link"
    if wikidata:
        return next(iter(wikidata)), "wikidata_apple_id"
    return None, "no_exact_apple_id"


def prepare(raw, cache):
    groups = defaultdict(list)
    excluded = Counter()
    for row in raw["artists"]:
        if row.get("status") != "corroborated":
            continue
        if row["source"] == "vocadb" and not row.get("vocadb_metadata", {}).get("musical_candidate"):
            excluded["vocadb_nonmusical_or_unverified_role"] += 1
            continue
        if mbid(row.get("mbid")):
            groups[row["mbid"]].append(row)
    qids = sorted({row["qid"] for group in groups.values() for row in group})
    wd_status, payload = get_json("https://www.wikidata.org/w/api.php?" + urlencode({
        "action": "wbgetentities", "ids": "|".join(qids), "props": "claims", "format": "json",
    })) if qids else ("no_candidates", None)
    entities = (payload or {}).get("entities", {})
    mb = MusicBrainzClient(cache)
    candidates = []
    outcomes = []
    for identity, rows in sorted(groups.items()):
        scopes = sorted({r["source"] for r in rows})
        q = {row["qid"] for row in rows}
        names = {row.get("mb_name") for row in rows if row.get("mb_name")}
        item = {"mbid": identity, "sources": scopes}
        if len(q) != 1 or len(names) != 1:
            outcomes.append({**item, "status": "conflicting_crosswalk"}); continue
        entity = entities.get(next(iter(q)), {})
        ids = set()
        # Exact reciprocal MusicBrainz identity is required for a Wikidata hint.
        if claim_values(entity, "P434") == {identity}:
            ids = {x for x in claim_values(entity, "P2850") if x.isascii() and x.isdigit()}
        direct = set()
        if any(row.get("apple_artist_link") for row in rows):
            status, artist, _ = mb.get(f"artist/{identity}?fmt=json&inc=url-rels", retries=1)
            if not artist or artist.get("id") != identity:
                outcomes.append({**item, "status": "mb_link_revalidation_unavailable", "mb_http": status})
                continue
            direct = apple_ids(linked_urls(artist))
            if not direct:
                outcomes.append({**item, "status": "mb_link_no_longer_observed"}); continue
        aid, provenance = reconcile_ids(direct, ids)
        if not aid:
            outcomes.append({**item, "status": provenance}); continue
        candidates.append({**item, "apple_id": aid, "name": next(iter(names)), "proof": provenance})
    # Cross-entity ID collisions are not accepted even with coincident labels.
    multiplicity = Counter(x["apple_id"] for x in candidates)
    final = []
    for row in candidates:
        if multiplicity[row["apple_id"]] > 1:
            outcomes.append({"mbid": row["mbid"], "sources": row["sources"], "status": "shared_apple_id"})
        else:
            final.append(row)
    return {"metadata_only": True, "wikidata_http": wd_status, "corroborated_unique_artists": len(groups),
            "excluded": dict(excluded), "outcomes": outcomes, "candidates": final}


def main():
    p = argparse.ArgumentParser()
    for name in ("input", "cache", "output"):
        p.add_argument("--" + name, type=Path, required=True)
    a = p.parse_args()
    result = prepare(json.loads(a.input.read_text(encoding="utf-8")), a.cache)
    a.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("Distinct corroborated musical candidates:", result["corroborated_unique_artists"])
    print("Exact Apple ID candidates:", len(result["candidates"]))
    print("Excluded/unresolved:", result["excluded"], dict(Counter(x["status"] for x in result["outcomes"])))


if __name__ == "__main__":
    main()
