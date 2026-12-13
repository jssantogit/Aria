#!/usr/bin/env python3
"""Select bounded live proof by signed descriptor tag, not editorial route spelling."""
import argparse
import json
from pathlib import Path

PREFERRED = ("indie pop", "alternative rock", "neo soul", "jazz fusion", "death metal",
             "baroque", "dark ambient", "trap", "house", "black metal", "indie folk", "post-punk")


def select(properties, inventory, diversity, live_count=12, diversity_count=3):
    count = int(properties["entries"])
    if not 1 <= diversity_count <= live_count <= count:
        raise ValueError("invalid live sample size")
    by_route = {r["route"]: r for r in diversity["categories"]}
    if len(by_route) != len(diversity["categories"]):
        raise ValueError("duplicate diversity route")
    tags = {}
    inventory_routes = set()
    for item in inventory["categories"]:
        route = item["route"]
        if route in inventory_routes or route not in by_route:
            raise ValueError("duplicate or missing inventory route")
        inventory_routes.add(route)
        row = by_route[route]
        if row.get("matched") is not (item.get("mbid") is not None):
            raise ValueError("inventory/diversity match mismatch")
        target = row.get("recommended_target")
        if target is None:
            continue
        tag = item["mb_query_candidate"]
        if not tag or "|" in tag or "\n" in tag or "\r" in tag or tag in tags:
            raise ValueError("ambiguous or invalid official descriptor tag")
        tags[tag] = row
    if inventory_routes != set(by_route):
        raise ValueError("inventory/diversity route mismatch")
    order = []
    for i in range(count):
        prefix = f"entry.{i}."
        tag = properties[prefix + "tag"]
        if tag not in tags or tag in order:
            raise ValueError("unexpected or duplicate bundle tag")
        row = tags[tag]
        if (int(properties[prefix + "target"]) != row["recommended_target"]
                or int(properties[prefix + "rows"]) != row["recommended_candidate_rows"]):
            raise ValueError("descriptor disagrees with selected recommendation")
        order.append(tag)
    if set(order) != set(tags):
        raise ValueError("bundle omitted selected recommendation")
    preferred = [tag for tag in PREFERRED if tag in tags]
    ranked = preferred + sorted(set(order) - set(preferred))
    eligible = [tag for tag in ranked
                if tags[tag].get("recommended_artist_floor_reached") is True
                and tags[tag]["recommended_distinct_artists"] >= 8]
    eligible.sort(key=lambda tag: (tag not in preferred, -tags[tag]["recommended_distinct_artists"], tag))
    diversity_tags = eligible[:diversity_count]
    if len(diversity_tags) != diversity_count:
        raise ValueError("insufficient live diversity-floor genres")
    live = (diversity_tags + [tag for tag in ranked if tag not in diversity_tags])[:live_count]
    return live, diversity_tags


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ("properties", "inventory", "diversity", "env"):
        p.add_argument("--" + name, type=Path, required=True)
    p.add_argument("--live-count", type=int, default=12)
    p.add_argument("--diversity-count", type=int, default=3)
    args = p.parse_args()
    properties = dict(line.split("=", 1) for line in args.properties.read_text(encoding="ascii").splitlines())
    inventory = json.loads(args.inventory.read_text(encoding="utf-8"))
    diversity = json.loads(args.diversity.read_text(encoding="utf-8"))
    if inventory["snapshot"] != diversity["snapshot"]:
        raise ValueError("inventory/diversity snapshot mismatch")
    live, diverse = select(properties, inventory, diversity, args.live_count, args.diversity_count)
    with args.env.open("a", encoding="utf-8") as env:
        env.write("ARIA_MB_SHARD_BUNDLE_COUNT=" + properties["entries"] + "\n")
        env.write(f"ARIA_MB_SHARD_LIVE_COUNT={len(live)}\n")
        env.write("ARIA_MB_SHARD_LIVE_TAGS=" + "|".join(live) + "\n")
        env.write(f"ARIA_MB_SHARD_DIVERSITY_COUNT={len(diverse)}\n")
        env.write("ARIA_MB_SHARD_DIVERSITY_TAGS=" + "|".join(diverse) + "\n")
    print("MB_ADAPTIVE_LIVE_SAMPLE " + json.dumps({"entries":int(properties["entries"]),
          "live_sample_size":len(live),"diversity_sample_size":len(diverse)}, sort_keys=True))


if __name__ == "__main__":
    main()
