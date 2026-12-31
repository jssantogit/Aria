#!/usr/bin/env python3
"""Aggregate, offline pilot; artist credit is candidate evidence, not genre proof."""
import argparse
import json
from collections import Counter, defaultdict
from pathlib import Path

from catalog_musicbrainz_editorial_inventory import read_label_crosswalk
from catalog_recording_tag_global_eligibility import fields, ident, optional_id, boolean, tables
from catalog_recording_tag_taxonomy_capacity import copy_name

ROUTES = ("progressive metal", "thrash metal", "djent", "v-pop", "rnb",
          "classical", "ambient", "folk", "country", "funk", "disco")
ARTIST_CAP = 30
TAG_TABLES = {"artist_tag", "release_group_tag", "recording_tag"}


def collect_tags(derived, root):
    crosswalk = read_label_crosswalk(root)
    labels = {crosswalk.get(route, route): route for route in ROUTES}
    tag_ids = {}
    for _, stream in tables(derived, {"tag"}):
        for p in fields(stream, "tag"):
            name = copy_name(p[1]) if b"\\" in p[1] else p[1].decode("utf-8")
            if name in labels:
                tag_ids[ident(p[0])] = labels[name]
    results = {table: defaultdict(dict) for table in TAG_TABLES}
    for table, stream in tables(derived, TAG_TABLES):
        for pos, raw in enumerate(stream, 1):
            p = raw.rstrip(b"\n").split(b"\t")
            if len(p) != 4:
                raise ValueError(f"{table} schema mismatch at row {pos}")
            route = tag_ids.get(ident(p[1]))
            if route is not None:
                entity = ident(p[0])
                if entity in results[table][route]:
                    raise ValueError("duplicate tag association")
                results[table][route][entity] = int(p[2])
    return results


def select_artists(votes, cap=ARTIST_CAP):
    return {i for i, count in sorted(votes.items(), key=lambda item: (-item[1], item[0]))
            if count > 0} if cap is None else {
        i for i, _ in sorted(((i, c) for i, c in votes.items() if c > 0),
                             key=lambda item: (-item[1], item[0]))[:cap]}


def invert(by_route):
    inverted = defaultdict(set)
    for route, ids in by_route.items():
        for i in ids:
            inverted[i].add(route)
    return inverted


def evidence(votes, has_credit):
    if votes > 0:
        return "direct_and_credit" if has_credit else "direct_only"
    if has_credit:
        return "credit_conflicting" if votes < 0 else "credit_only_candidate"
    return None


def audit(core, derived, root, snapshot):
    tag_votes = collect_tags(derived, root)
    artists = {route: select_artists(tag_votes["artist_tag"][route]) for route in ROUTES}
    artist_routes = invert(artists)
    credit_routes = defaultdict(set)
    statuses, types = {}, {}
    matched_artists = set()
    for table, stream in tables(core, {"artist", "artist_credit_name", "release_status",
                                      "release_group_primary_type"}):
        for p in fields(stream, table):
            if table == "artist":
                i = ident(p[0])
                if i in artist_routes:
                    matched_artists.add(i)
            elif table == "artist_credit_name":
                routes = artist_routes.get(ident(p[2]))
                if routes:
                    credit_routes[ident(p[0])].update(routes)
            elif table == "release_status":
                statuses[ident(p[0])] = p[1].decode("utf-8")
            else:
                types[ident(p[0])] = p[1].decode("utf-8")
    official_ids = {i for i, name in statuses.items() if name == "Official"}
    if len(official_ids) != 1 or not {"Album", "Single", "EP"} <= set(types.values()):
        raise ValueError("missing release status or primary type control")
    if matched_artists != set(artist_routes):
        raise ValueError("tagged artist identity missing from pinned core")

    group_routes = invert({route: {i for i,v in tag_votes["release_group_tag"][route].items() if v > 0}
                           for route in ROUTES})
    recording_routes = invert({route: {i for i,v in tag_votes["recording_tag"][route].items() if v > 0}
                               for route in ROUTES})
    group_candidates = {}
    official_groups = set()
    recording_counts = defaultdict(Counter)
    for table, stream in tables(core, {"release_group", "release", "recording"}):
        for p in fields(stream, table):
            if table == "release":
                if optional_id(p[5]) in official_ids:
                    official_groups.add(ident(p[4]))
                continue
            i, credit = ident(p[0]), ident(p[3])
            credit_matches = credit_routes.get(credit, set())
            direct = group_routes.get(i, set()) if table == "release_group" else recording_routes.get(i, set())
            if not direct and not credit_matches:
                continue
            if table == "recording":
                if boolean(p[8]) != 0:
                    continue
                for route in direct | credit_matches:
                    category = evidence(tag_votes["recording_tag"][route].get(i,0), route in credit_matches)
                    recording_counts[route][category] += 1
            else:
                group_candidates[i] = (types.get(optional_id(p[4]), "unknown"),
                    {route: evidence(tag_votes["release_group_tag"][route].get(i,0), route in credit_matches)
                     for route in direct | credit_matches})
    per_route = defaultdict(lambda: defaultdict(Counter))
    for group, (kind, matches) in group_candidates.items():
        if group not in official_groups:
            continue
        if kind not in ("Album", "Single", "EP"):
            kind = "other_or_unknown"
        for route, category in matches.items():
            per_route[route][kind][category] += 1
    rows = []
    for route in ROUTES:
        rows.append({"route": route, "selected_artists": len(artists[route]),
                     "official_release_groups": dict(per_route[route]),
                     "nonvideo_recordings_pre_eligibility": dict(recording_counts[route])})
    return {"snapshot": snapshot, "scope": "aggregate candidate expansion pilot",
            "attribution": "MusicBrainz contributors", "artist_cap_per_route": ARTIST_CAP,
            "limitations": ["Artist-credit-only candidates do not establish genre membership.",
                            "Direct positive tags are community evidence, not genre or storefront certainty.",
                            "Official release-group membership is not per-recording audio eligibility.",
                            "No AMS matching or ranking measured; no entity identifiers exported."],
            "rows": rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "derived", "output"):
        parser.add_argument("--"+name, type=Path, required=True)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--snapshot", required=True)
    a = parser.parse_args()
    result = audit(a.core,a.derived,a.root,a.snapshot)
    a.output.write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
    print("| Route | Artists sampled | Direct albums/EPs/singles | Credit-only release candidates | Direct nonvideo recordings | Credit-only nonvideo candidates |")
    print("| --- | ---: | ---: | ---: | ---: | ---: |")
    for r in result["rows"]:
        groups = Counter()
        for kind in ("Album", "EP", "Single"):
            groups.update(r["official_release_groups"].get(kind,{}))
        recordings = r["nonvideo_recordings_pre_eligibility"]
        print(f'| {r["route"]} | {r["selected_artists"]} | {groups["direct_only"]+groups["direct_and_credit"]} | '
              f'{groups["credit_only_candidate"]} | {recordings.get("direct_only",0)+recordings.get("direct_and_credit",0)} | '
              f'{recordings.get("credit_only_candidate",0)} |')


if __name__ == "__main__":
    main()
