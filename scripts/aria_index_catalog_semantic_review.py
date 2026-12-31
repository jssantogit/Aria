#!/usr/bin/env python3
"""Independent genre adjudication for the frozen catalog-depth sample.

MusicBrainz defines genre. AMS labels are never ground truth. Recording
folksonomy tags that selected tier A are reported separately from independent
release-group, work, official genre and Wikidata evidence.
"""
from __future__ import annotations

import argparse
import json
import os
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter, defaultdict
from pathlib import Path

from aria_index_catalog_matching import fold
from aria_index_catalog_mb_client import MusicBrainzClient

UA = "AriaCatalogDepthStudy/1.0 (https://github.com/jssantogit/Aria)"
PRIORITY = {"djent", "thrash metal", "v-pop"}
ALIASES = {
    "progressive metal": {"progressive metal", "prog metal"},
    "thrash metal": {"thrash metal", "thrash"},
    "djent": {"djent"},
    "v-pop": {"v-pop", "vpop", "vietnamese pop", "nhac pop viet", "pop viet nam"},
    "rnb": {"rnb", "r&b", "rhythm and blues", "contemporary r&b", "r and b"},
    "classical": {"classical", "classical music"},
    "ambient": {"ambient", "ambient music"},
    "folk": {"folk", "folk music"},
    "country": {"country", "country music"},
    "funk": {"funk"},
    "disco": {"disco"},
}
PARENTS = {
    "djent": {"progressive metal", "metal"},
    "thrash metal": {"metal", "speed metal"},
    "v-pop": {"pop", "vietnamese music"},
    "progressive metal": {"metal"},
}


def compatible(route: str, label: str | None) -> bool:
    folded = fold(label)
    if not folded:
        return False
    aliases = {fold(x) for x in ALIASES.get(route, {route})}
    return folded in aliases or folded == fold(route)


def parent_only(route: str, label: str | None) -> bool:
    return fold(label) in {fold(x) for x in PARENTS.get(route, set())}


_MB: MusicBrainzClient | None = None


def mb_get(path: str, retries: int = 6) -> dict | None:
    client = _MB or MusicBrainzClient(Path(tempfile_dir()), min_interval=1.05)
    status, body, _ = client.get(path, retries=retries)
    return body if status in {"http200", "cache"} else None


def tempfile_dir() -> str:
    return str(Path(os.environ.get("ARIA_MB_CACHE", "/tmp/aria-mb-cache")))


def wikidata_get(qid: str) -> dict | None:
    cache_dir = Path(tempfile_dir()) / "wikidata"
    cache_dir.mkdir(parents=True, exist_ok=True)
    cached = cache_dir / f"{qid}.json"
    if cached.exists():
        try:
            return json.loads(cached.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            pass
    url = "https://www.wikidata.org/wiki/Special:EntityData/" + urllib.parse.quote(qid) + ".json"
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=20) as response:
            payload = json.loads(response.read().decode("utf-8"))
        entity = payload.get("entities", {}).get(qid)
        if entity:
            cached.write_text(json.dumps(entity, ensure_ascii=False), encoding="utf-8")
        return entity
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, urllib.error.HTTPError):
        return None


def names_from_mb(entity: dict | None) -> list[str]:
    if not entity:
        return []
    labels = []
    for key in ("genres", "tags"):
        for row in entity.get(key) or []:
            name = row.get("name")
            count = row.get("count", 1)
            if name and (count is None or int(count) > 0):
                labels.append(name)
    return labels


def wikidata_labels(entity: dict | None) -> list[str]:
    if not entity:
        return []
    labels = []
    for claim in (entity.get("claims") or {}).get("P136") or []:
        snak = ((claim.get("mainsnak") or {}).get("datavalue") or {}).get("value") or {}
        qid = snak.get("id")
        if not qid:
            continue
        related = wikidata_get(qid)
        if not related:
            continue
        for lang in ("en", "pt", "vi"):
            value = ((related.get("labels") or {}).get(lang) or {}).get("value")
            if value:
                labels.append(value)
                break
    return labels


def qid_from_mb(entity: dict | None) -> str | None:
    if not entity:
        return None
    for rel in entity.get("relations") or []:
        resource = ((rel.get("url") or {}).get("resource") or "")
        if "wikidata.org/wiki/Q" in resource:
            qid = resource.rsplit("/", 1)[-1]
            if qid.startswith("Q") and qid[1:].isdigit():
                return qid
    return None


def official_release_groups(recording: dict) -> list[str]:
    ids = []
    for release in recording.get("releases") or []:
        if str(release.get("status") or "").lower() != "official":
            continue
        rg = (release.get("release-group") or {}).get("id")
        if rg and rg not in ids:
            ids.append(rg)
        if len(ids) == 2:
            break
    return ids


def work_ids(recording: dict) -> list[str]:
    ids = []
    for rel in recording.get("relations") or []:
        if rel.get("type") in {"performance", "recording of"} or rel.get("target-type") == "work":
            work = (rel.get("work") or {}).get("id")
            if work and work not in ids:
                ids.append(work)
        if len(ids) == 1:
            break
    return ids


def adjudicate(route: str, tier: str, recording: dict | None, extras: dict) -> dict:
    if not recording:
        return {"verdict": "UNKNOWN", "independent_source": "", "notes": "mb_unavailable",
                "selection_tag": False, "independent_hits": []}
    recording_genres = [row.get("name") for row in recording.get("genres") or [] if row.get("name")]
    recording_tags = [row.get("name") for row in recording.get("tags") or []
                      if row.get("name") and int(row.get("count") or 0) > 0]
    selection_tag = any(compatible(route, label) for label in recording_tags)
    independent = []
    sources = []

    def consider(labels: list[str], source: str) -> None:
        hits = [label for label in labels if compatible(route, label)]
        if hits:
            independent.extend(hits)
            sources.append(source)

    consider(recording_genres, "mb_recording_genre")
    consider(extras.get("release_group_labels") or [], "mb_release_group")
    consider(extras.get("work_labels") or [], "mb_work")
    consider(extras.get("wikidata_labels") or [], "wikidata")

    contrary = []
    specific = recording_genres + (extras.get("wikidata_labels") or [])
    if specific and not any(compatible(route, label) or parent_only(route, label) for label in specific):
        contrary = specific

    if independent:
        verdict = "YES"
        notes = "independent corroboration"
    elif contrary and route in PRIORITY:
        verdict = "NO"
        notes = "independent labels disagree: " + ", ".join(contrary[:4])
    elif selection_tag and tier == "A":
        verdict = "UNKNOWN"
        notes = "tier A selection tag only; independent sources silent"
    else:
        verdict = "UNKNOWN"
        notes = "insufficient independent evidence"
    return {
        "verdict": verdict,
        "independent_source": ",".join(sources),
        "notes": notes,
        "selection_tag": selection_tag,
        "independent_hits": independent,
        "recording_genres": recording_genres,
        "recording_tags": recording_tags[:12],
    }


def precision(rows: list[dict]) -> dict:
    yes = sum(1 for row in rows if row["verdict"] == "YES")
    no = sum(1 for row in rows if row["verdict"] == "NO")
    unknown = sum(1 for row in rows if row["verdict"] == "UNKNOWN")
    adjudicated = yes + no
    return {
        "n": len(rows),
        "yes": yes,
        "no": no,
        "unknown": unknown,
        "adjudicated": adjudicated,
        "precision": None if adjudicated == 0 else round(100.0 * yes / adjudicated, 1),
    }


def review_sample(
    sample: list[dict],
    live: bool,
    cache_dir: Path | None = None,
    partial_path: Path | None = None,
) -> dict:
    global _MB
    if live:
        _MB = MusicBrainzClient(cache_dir or Path(tempfile_dir()))
        if cache_dir is not None:
            os.environ["ARIA_MB_CACHE"] = str(cache_dir)
    reviewed = []
    cache: dict[str, dict | None] = {}
    for index, row in enumerate(sample, 1):
        mbid = row["mbid"]
        recording = None
        extras = {"release_group_labels": [], "work_labels": [], "wikidata_labels": []}
        if live:
            recording = cache.get(mbid)
            if mbid not in cache:
                recording = mb_get(
                    f"recording/{mbid}?fmt=json&inc=artist-credits+releases+release-groups+url-rels+tags+genres+work-rels+isrcs"
                )
                cache[mbid] = recording
            if recording:
                for rgid in official_release_groups(recording):
                    group = mb_get(f"release-group/{rgid}?fmt=json&inc=tags+genres+url-rels")
                    extras["release_group_labels"].extend(names_from_mb(group))
                    qid = qid_from_mb(group)
                    if qid:
                        extras["wikidata_labels"].extend(wikidata_labels(wikidata_get(qid)))
                for wid in work_ids(recording):
                    extras["work_labels"].extend(names_from_mb(mb_get(f"work/{wid}?fmt=json&inc=tags+genres")))
                qid = qid_from_mb(recording)
                if qid:
                    extras["wikidata_labels"].extend(wikidata_labels(wikidata_get(qid)))
        verdict = adjudicate(row["route"], row["tier"], recording if live else row.get("fixture"), extras if live else row.get("extras") or extras)
        reviewed.append({
            "sample_id": row["sample_id"],
            "route": row["route"],
            "tier": row["tier"],
            **verdict,
        })
        if partial_path is not None:
            partial_path.write_text(json.dumps({
                "complete": False,
                "reviewed": len(reviewed),
                "samples": reviewed,
            }, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        if live and (index == 1 or index % 10 == 0 or index == len(sample)):
            print(f"semantic reviewed={index}/{len(sample)}", flush=True)
    by_tier = defaultdict(list)
    by_priority = defaultdict(list)
    for row in reviewed:
        by_tier[row["tier"]].append(row)
        by_tier["ALL"].append(row)
        if row["route"] in PRIORITY:
            by_priority[row["route"]].append(row)
            by_priority[f'{row["route"]}|{row["tier"]}'].append(row)
    return {
        "semantic_precision": {tier: precision(rows) for tier, rows in sorted(by_tier.items())},
        "priority": {key: precision(rows) for key, rows in sorted(by_priority.items())},
        "selection_tag_tier_a": sum(1 for row in reviewed if row["tier"] == "A" and row.get("selection_tag")),
        "samples": reviewed,
    }


def markdown(report: dict) -> str:
    lines = [
        "| Slice | n | YES | NO | UNKNOWN | Precision |",
        "|---|---:|---:|---:|---:|---:|",
    ]
    for key, row in list(report["semantic_precision"].items()) + list(report["priority"].items()):
        prec = "n/a" if row["precision"] is None else f"{row['precision']}%"
        lines.append(f"| {key} | {row['n']} | {row['yes']} | {row['no']} | {row['unknown']} | {prec} |")
    return "\n".join(lines) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--sample", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--live", action="store_true")
    parser.add_argument("--cache", type=Path, default=Path("/tmp/aria-mb-cache"))
    parser.add_argument("--partial", type=Path)
    args = parser.parse_args()
    corpus = json.loads(args.sample.read_text(encoding="utf-8"))
    if corpus.get("snapshot") != "20261216-002810":
        raise SystemExit("unfrozen corpus")
    partial = args.partial or args.output.with_name(args.output.stem + ".partial.json")
    report = review_sample(corpus["sample"], live=args.live, cache_dir=args.cache, partial_path=partial)
    report["snapshot"] = corpus["snapshot"]
    report["complete"] = True
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(markdown(report), end="")


if __name__ == "__main__":
    main()
