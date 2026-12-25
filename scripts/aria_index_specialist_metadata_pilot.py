#!/usr/bin/env python3
"""Bounded specialist metadata crosswalk: no scraping, media, or promotion."""
from __future__ import annotations

import argparse
import json
import re
import time
import unicodedata
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import Request, urlopen
from urllib.error import HTTPError, URLError
from uuid import UUID

from aria_index_catalog_mb_client import MusicBrainzClient

UA = "AriaSpecialistMetadataPilot/1.0 (https://github.com/jssantogit/Aria)"
SOURCES = {"progarchives": "P7670", "metal_archives": "P1952", "vocadb": "P11077"}
SAMPLE = 12
JAZZ = (
    ("Blue Note", "BLP 1513", "Detroit-New York Junction", "Thad Jones"),
    ("Blue Note", "BLP 1517", "Patterns In Jazz", "Gil Melle"),
    ("Blue Note", "BLP 1530", "Jutta Hipp With Zoot Sims", "Jutta Hipp"),
    ("Blue Note", "BLP 1535", "Afro-Cuban", "Kenny Dorham"),
    ("Prestige", "PRLP 7010", "Meditations", "Elmo Hope Trio"),
    ("Prestige", "PRLP 7018", "Woodlore", "Phil Woods Quartet"),
    ("Prestige", "PRLP 7037", "Fontainebleau", "Tadd Dameron"),
    ("Prestige", "PRLP 7098", "Piano Piano Piano", "Ray Bryant Trio"),
)


def mbid(value):
    try:
        parsed = UUID(str(value))
        return str(parsed) if parsed.int and str(parsed) == str(value) else None
    except (ValueError, TypeError):
        return None


def text_key(value):
    normalized = unicodedata.normalize("NFKD", str(value or "").casefold())
    return "".join(c for c in normalized if c.isalnum() and not unicodedata.combining(c))


def specialist_id(source, url):
    try:
        p = urlsplit(url)
        if p.scheme not in {"http", "https"} or p.username or p.password or p.port:
            return None
        host = (p.hostname or "").removeprefix("www.")
    except ValueError:
        return None
    if source == "progarchives" and host == "progarchives.com" and p.path.lower() == "/artist.asp":
        ids = parse_qs(p.query).get("id", [])
        value = ids[0] if len(ids) == 1 else None
    elif source == "metal_archives" and host == "metal-archives.com":
        hit = re.fullmatch(r"/bands/[^/]+/([0-9]+)/?", p.path)
        value = hit.group(1) if hit else None
    elif source == "vocadb" and host == "vocadb.net":
        hit = re.fullmatch(r"/ar/([0-9]+)/?", p.path, re.I)
        value = hit.group(1) if hit else None
    else:
        return None
    return value if value and re.fullmatch(r"[1-9][0-9]*", value) else None


def source_urls(source, ext):
    if source == "progarchives":
        return [f"https://www.progarchives.com/artist.asp?id={ext}",
                f"http://www.progarchives.com/artist.asp?id={ext}"]
    if source == "metal_archives":
        # Search artist relationships using the Wikidata ID rather than guessing band slugs.
        return []
    return [f"https://vocadb.net/Ar/{ext}", f"http://vocadb.net/Ar/{ext}"]


def linked_urls(artist):
    return [(rel.get("url") or {}).get("resource", "") for rel in artist.get("relations", [])
            if isinstance(rel, dict) and not rel.get("ended")]


def wd_link(url, qid):
    try:
        p = urlsplit(url)
        return p.scheme in {"http", "https"} and p.hostname in {"www.wikidata.org", "wikidata.org"} and (
            p.path.rstrip("/") in {f"/wiki/{qid}", f"/entity/{qid}"}
        )
    except ValueError:
        return False


def apple_hint(url):
    try:
        p = urlsplit(url)
        return p.scheme == "https" and p.hostname in {"music.apple.com", "itunes.apple.com"} and bool(
            re.fullmatch(r"/[a-z]{2}/artist/(?:[^/]+/)?[0-9]+/?", p.path)
        )
    except ValueError:
        return False


def get_json(url):
    req = Request(url, headers={"User-Agent": UA, "Accept": "application/json"})
    try:
        with urlopen(req, timeout=30) as response:
            raw = response.read(4_000_001)
            if len(raw) > 4_000_000:
                return "oversized", None
            return "http200", json.loads(raw)
    except HTTPError as error:
        return f"http{error.code}", None
    except (URLError, TimeoutError, ValueError, OSError):
        return "transport_or_decode_error", None


def wd_sample(property_id):
    # Fixed bounded sample by entity ID; not representative of all directory entries.
    query = f"""
SELECT ?item ?itemLabel ?ext ?mb ?genreLabel WHERE {{
  {{ SELECT DISTINCT ?item ?ext WHERE {{ ?item wdt:{property_id} ?ext . }}
     ORDER BY ?item ?ext LIMIT {SAMPLE} }}
  OPTIONAL {{ ?item wdt:P434 ?mb . }}
  OPTIONAL {{ ?item wdt:P136 ?genre . }}
  SERVICE wikibase:label {{ bd:serviceParam wikibase:language "en,ja,pt". }}
}}
"""
    status, body = get_json("https://query.wikidata.org/sparql?" + urlencode({"query": query, "format": "json"}))
    if not body:
        return status, []
    items = {}
    for row in body.get("results", {}).get("bindings", []):
        def value(k):
            return row.get(k, {}).get("value", "")
        qid = value("item").rsplit("/", 1)[-1]
        ext = value("ext")
        if not re.fullmatch(r"Q[1-9][0-9]*", qid) or not re.fullmatch(r"[1-9][0-9]*", ext):
            continue
        item = items.setdefault(qid, {"qid": qid, "label": value("itemLabel"),
                                      "ids": set(), "mbids": set(), "genres": set()})
        item["ids"].add(ext)
        if mbid(value("mb")):
            item["mbids"].add(value("mb"))
        if value("genreLabel") and not re.fullmatch(r"Q[0-9]+", value("genreLabel")):
            item["genres"].add(value("genreLabel"))
    return status, [{**row, **{k: sorted(row[k]) for k in ("ids", "mbids", "genres")}}
                    for row in items.values()]


def reverse_lookup(source, ext, mb):
    urls = source_urls(source, ext)
    found = set()
    statuses = []
    for url in urls:
        status, body, _ = mb.get("url?" + urlencode({"resource": url, "inc": "artist-rels", "fmt": "json"}), retries=1)
        statuses.append(status)
        if body and specialist_id(source, body.get("resource", "")) == ext:
            for rel in body.get("relations", []):
                if not rel.get("ended") and mbid((rel.get("artist") or {}).get("id")):
                    found.add(rel["artist"]["id"])
        if status in {"http429", "http403"}:
            break
    return found, statuses


def evaluate_artist(source, row, mb):
    result = {"source": source, "qid": row["qid"], "label": row["label"],
              "source_ids": row["ids"], "wikidata_genres": row["genres"]}
    if len(row["ids"]) != 1 or len(row["mbids"]) > 1:
        return {**result, "status": "ambiguous_identifiers"}
    ext = row["ids"][0]
    seeds = set(row["mbids"])
    if not seeds:
        seeds, tries = reverse_lookup(source, ext, mb)
        result["reverse_status"] = tries
    if len(seeds) != 1:
        status = "ambiguous_identifiers" if seeds else "no_exact_mbid"
        return {**result, "status": status}
    selected = next(iter(seeds))
    status, artist, _ = mb.get(f"artist/{selected}?fmt=json&inc=url-rels+genres+tags", retries=1)
    result["mb_http"] = status
    if not artist:
        return {**result, "status": "mb_unavailable"}
    if artist.get("id") != selected:
        return {**result, "status": "redirect_or_identity_conflict"}
    urls = linked_urls(artist)
    same_source = any(specialist_id(source, u) == ext for u in urls)
    qid_match = any(wd_link(u, row["qid"]) for u in urls)
    other_source = {specialist_id(source, u) for u in urls} - {None, ext}
    if other_source:
        return {**result, "status": "source_id_conflict"}
    if not (same_source or (qid_match and selected in row["mbids"])):
        return {**result, "status": "uncorroborated_wikidata_mbid"}
    genres = sorted({g["name"] for g in artist.get("genres", []) if g.get("count", 0) > 0 and g.get("name")})
    tags = sorted({g["name"] for g in artist.get("tags", []) if g.get("count", 0) > 0 and g.get("name")})
    result.update({"status": "corroborated", "mbid": selected, "mb_name": artist.get("name"),
                   "source_backlink": same_source, "wikidata_backlink": qid_match,
                   "mb_genres": genres, "mb_tags": tags,
                   "wd_genre_not_in_mb": sorted(g for g in row["genres"]
                       if text_key(g) not in {text_key(x) for x in genres + tags}),
                   "apple_artist_link": any(apple_hint(u) for u in urls)})
    return result


def vocadb_check(row):
    if len(row["ids"]) != 1:
        return {"status": "ambiguous_identifiers"}
    ext = row["ids"][0]
    status, body = get_json(f"https://vocadb.net/api/artists/{ext}?fields=Tags,WebLinks")
    if not body:
        return {"status": status}
    if str(body.get("id")) != ext:
        return {"status": "identity_mismatch"}
    kind = body.get("artistType", "")
    # A source can include labels, illustrators and other nonperformers.
    musical = kind in {"Producer", "CoverArtist", "Band", "Circle", "Vocaloid", "UTAU",
                       "SynthesizerV", "CeVIO", "OtherVoiceSynth", "VoiceSynthesizer"}
    return {"status": "metadata_observed", "artist_type": kind, "musical_candidate": musical,
            "name": body.get("name", ""), "tags": sorted({(r.get("tag") or {}).get("name", "")
                for r in body.get("tags", []) if (r.get("tag") or {}).get("name")})}


def jazz_match(seed, releases):
    label, catalog, title, artist = seed
    matched, unresolved = {}, 0
    for release in releases:
        if release.get("status") != "Official":
            continue
        label_ok = any(text_key(info.get("catalog-number")) == text_key(catalog)
                       and text_key(info.get("label", {}).get("name")) == text_key(label)
                       for info in release.get("label-info", []) if isinstance(info.get("label"), dict))
        if not label_ok:
            continue
        names = {text_key(c.get("name")) for c in release.get("artist-credit", []) if isinstance(c, dict)}
        names |= {text_key((c.get("artist") or {}).get("name")) for c in release.get("artist-credit", [])
                  if isinstance(c, dict)}
        if text_key(title) != text_key(release.get("title")) or text_key(artist) not in names:
            unresolved += 1
            continue
        group = mbid((release.get("release-group") or {}).get("id"))
        edition = mbid(release.get("id"))
        if group and edition:
            matched.setdefault(group, set()).add(edition)
    if len(matched) != 1:
        return {"status": "ambiguous_group" if len(matched) > 1 else (
            "catalog_metadata_conflict" if unresolved else "no_exact_release")}
    group, editions = next(iter(matched.items()))
    return {"status": "confirmed_release_group", "release_group_mbid": group,
            "edition_count": len(editions)}


def audit(cache):
    mb = MusicBrainzClient(cache)
    rows, source_status = [], {}
    for source, prop in SOURCES.items():
        status, sample = wd_sample(prop)
        source_status[source] = {"wikidata_http": status, "sample": len(sample)}
        print(f"{source}: {status}, sample={len(sample)}", flush=True)
        for row in sample:
            result = evaluate_artist(source, row, mb)
            if source == "vocadb":
                result["vocadb_metadata"] = vocadb_check(row)
                time.sleep(1.1)
            rows.append(result)
        time.sleep(1.1)
    jazz_rows = []
    for seed in JAZZ:
        label, cat, title, artist = seed
        query = f'catno:"{cat}" AND label:"{label}"'
        status, body, _ = mb.get("release?" + urlencode({"query": query, "fmt": "json", "limit": 25}), retries=1)
        jazz_rows.append({"label": label, "catalog": cat, "title": title, "artist": artist,
                          "mb_http": status, **(jazz_match(seed, body.get("releases", []))
                          if body else {"status": "mb_unavailable"})})
    summary = {}
    for source in SOURCES:
        candidates = [row for row in rows if row["source"] == source]
        confirmed = [row for row in candidates if row["status"] == "corroborated"]
        summary[source] = {**source_status[source], "outcomes": dict(Counter(r["status"] for r in candidates)),
                           "distinct_confirmed_mbids": len({row["mbid"] for row in confirmed}),
                           "with_external_source_backlink": sum(r["source_backlink"] for r in confirmed),
                           "with_genre_gap": sum(bool(r["wd_genre_not_in_mb"]) for r in confirmed),
                           "with_apple_link_hint": sum(r["apple_artist_link"] for r in confirmed)}
        if source == "vocadb":
            summary[source]["vocadb_metadata"] = dict(Counter(r.get("vocadb_metadata", {}).get("status") for r in candidates))
    summary["jazz_discography"] = {"sample": len(jazz_rows),
                                  "outcomes": dict(Counter(r["status"] for r in jazz_rows))}
    return {"summary": summary, "artists": rows, "jazz_releases": jazz_rows,
            "limitations": ["Bounded deterministic samples, not population estimates.",
             "External identity links are not a specific genre classification or proof of AMS BR availability.",
             "Wikidata CC0; MusicBrainz contributor data subject to its respective licenses; VocaDB metadata CC BY.",
             "Jazz seed facts from Jazz Discography Project, GFDL 1.3+. No reviews, artwork, audio or video imported."]}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = audit(args.cache)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report["summary"], ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
