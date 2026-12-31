"""Reconcile chart metadata only. Never publish or mutate the catalog."""
import re
import unicodedata
from collections import Counter, defaultdict
from uuid import UUID

SOURCES = ("spotify", "youtube_music")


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
    return (key(x["title"]) and credit(x["credit"]) and credit(item["credit"])
            and signature(x["title"], x["credit"]) == signature(item["title"], item["credit"])
            and min(x["duration_ms"], item["duration_ms"]) > 0
            and abs(x["duration_ms"] - item["duration_ms"]) <= 2000)


def evidence(x, searches):
    found = {}
    problems = set()
    for source in SOURCES:
        search = searches[source]
        if search["state"] != "ok":
            continue
        matches = {}
        for item in search["hits"]:
            if not item["id"] or not agrees(x, item):
                continue
            code = item["isrc"].upper().replace("-", "")
            if code and code != x["isrc"]:
                problems.add("isrc_conflict")
                continue
            matches[item["id"]] = item
        if len(matches) == 1:
            found[source] = next(iter(matches.values()))
        elif matches:
            problems.add("ambiguous_" + source)
    return found, problems


def classify(x, baseline, searches, pool, owners, native, linked):
    found, problems = evidence(x, searches)
    refs = {s: item["id"] for s, item in found.items()}
    mapped = {mbid for s, ident in refs.items() for mbid in linked(s, ident)}
    if len(mapped) > 1:
        problems.add("native_disagreement")
    if baseline["status"] in ("id_conflict", "native_outside_snapshot", "video_only_id"):
        problems.add(baseline["status"])
    eligible = set(pool)
    if owners:
        eligible &= owners
    if native:
        eligible &= {native}
    if mapped and not (mapped & eligible):
        problems.add("provider_link_outside_candidates")
    result = dict(providers={"ams": x["id"], **refs}, issues=sorted(problems),
                  search={s: searches[s]["state"] for s in SOURCES},
                  status="review", recording=None)
    if problems:
        return result
    if not found:
        result["status"] = "unconfirmed"
        return result
    album = key(x["album"])
    corroborated = any(item["isrc"] or (album and key(item["album"]) == album)
                       for item in found.values())
    if len(eligible) == 1:
        target = next(iter(eligible))
        if len(owners) > 1 and not (target in mapped or target == native):
            return result
        if target in mapped or target == native or len(owners) == 1 or pool[target] and corroborated:
            result.update(status="supported_recording", recording=target)
        else:
            result["status"] = "candidate_only"
    elif not owners and not native and not pool and baseline["status"] == "no_match":
        result["status"] = "new_recording_candidate" if corroborated or len(found) == 2 else "candidate_only"
    return result


def resolve_editions(x, searches, details, linked):
    """Return evidence for one release only, or withhold indistinguishable IDs."""
    search = searches["spotify"]
    hits = {h["id"]: h for h in search["hits"] if h["id"] and agrees(x, h)}
    if search["state"] != "ok" or len(hits) < 2:
        return searches, None
    note = dict(ids=sorted(hits), decision="missing_details")
    rows = []
    for ident, hit in hits.items():
        item = details.get(ident)
        if item is None:
            return searches, note
        if not agrees(x, item) or abs(item["duration_ms"] - hit["duration_ms"]) > 500:
            note["decision"] = "metadata_changed"
            return searches, note
        codes = {r["isrc"].upper().replace("-", "") for r in (item, hit) if r["isrc"]}
        if codes and codes != {x["isrc"]}:
            note["decision"] = "different_isrc"
            return searches, note
        rows.append(dict(item, isrc=next(iter(codes), "")))
    times = [r["duration_ms"] for r in rows]
    mapped = {mbid for ident in hits for mbid in linked("spotify", ident)}
    album = key(x["album"])
    same_album = [r for r in rows if album and key(r["album"]) == album]
    note.update(albums=len({r["album_id"] for r in rows if r["album_id"]}),
                album_matches=len(same_album), spread_ms=max(times)-min(times),
                isrc_matches=sum(bool(r["isrc"]) for r in rows))
    if len(mapped) > 1:
        note["decision"] = "different_recordings"
    elif len({r["explicit"] for r in rows}) > 1:
        note["decision"] = "explicit_variant"
    elif note["spread_ms"] > 500:
        note["decision"] = "duration_variant"
    elif not all(r["album_id"] and key(r["album"]) for r in rows):
        note["decision"] = "missing_album"
    elif len(same_album) == 1 and abs(same_album[0]["duration_ms"] - x["duration_ms"]) <= 1000:
        selected = same_album[0]
        if mapped and linked("spotify", selected["id"]) != mapped:
            note["decision"] = "unresolved_link"
            return searches, note
        note["decision"] = "unique_album"
        return dict(searches, spotify=dict(search, hits=[selected])), note
    elif not mapped and note["albums"] > 1 and (all(r["isrc"] for r in rows) or note["spread_ms"] == 0):
        # A tied release must not supply an invented Spotify ID or a vote.
        note["decision"] = "withhold_spotify"
        return dict(searches, spotify=dict(search, state="withheld", hits=[])), note
    else:
        note["decision"] = "unresolved_album"
    return searches, note


class Localized:
    """Collect official label pairs and the union of their catalog candidates."""
    def __init__(self, chart, labels, searches):
        self.groups = defaultdict(dict)
        self.variants = defaultdict(list)
        self.pools = defaultdict(dict)
        for row in searches:
            group = self.groups[row["market"], row["ams"]]
            if row["provider"] not in SOURCES or row["provider"] in group:
                raise ValueError("Unexpected localized provider")
            group[row["provider"]] = row
        for x in chart:
            k = x["market"], x["id"]
            if k not in self.groups:
                continue
            if set(self.groups[k]) != set(SOURCES):
                raise ValueError("Incomplete localized searches")
            seen = {(key(x["title"]), credit(x["credit"]), key(x["album"]))}
            for v in labels:
                label = key(v["title"]), credit(v["credit"]), key(v["album"])
                if (v["id"] != x["id"] or not x["isrc"] or v["isrc"] != x["isrc"]
                        or not all(label[:2]) or label in seen
                        or min(v["duration_ms"], x["duration_ms"]) <= 0
                        or abs(v["duration_ms"] - x["duration_ms"]) > 1000):
                    continue
                seen.add(label)
                self.variants[k].append(dict(x, title=v["title"], credit=v["credit"],
                                             album=v["album"], storefront=v["storefront"]))

    def add(self, x, baseline, pool, owners, native):
        merged = self.pools[x["market"], x["id"]]
        for ident, album in pool.items():
            merged[ident] = merged.get(ident, False) or album

    def retry(self, x, baseline, adjusted, pool, owners, native, linked):
        k = x["market"], x["id"]
        extra = self.groups.pop(k)
        variants = self.variants[k]
        merged = dict(pool)
        for ident, album in self.pools[k].items():
            merged[ident] = merged.get(ident, False) or album
        searches = {}
        labels = set()
        for source in SOURCES:
            if adjusted[source]["state"] == "withheld":
                searches[source] = adjusted[source]
                continue
            hits = []
            for page in (adjusted[source], extra[source]):
                if page["state"] != "ok":
                    continue
                for h in page["hits"]:
                    if agrees(x, h):
                        hits.append(h)
                        continue
                    for v in variants:
                        if agrees(v, h):
                            # Translate only a complete pair, never mix unrelated credits.
                            labels.add(v["storefront"])
                            album = x["album"] if key(v["album"]) and key(v["album"]) == key(h["album"]) else h["album"]
                            hits.append(dict(h, title=x["title"], credit=x["credit"], album=album))
                            break
            searches[source] = dict(state="ok" if hits else "no_match", hits=hits)
        result = classify(x, baseline, searches, merged, owners, native, linked)
        result["localization"] = dict(variants=len(variants), matched_labels=sorted(labels),
                                      extra_candidates=len(merged)-len(pool),
                                      search_states={s: extra[s]["state"] for s in SOURCES})
        return result


class Enrichment:
    def __init__(self, rows, links, editions=(), localized=None):
        self.localized = localized
        self.details = {r["id"]: r for r in editions}
        if len(self.details) != len(editions):
            raise ValueError("Duplicate Spotify track details")
        self.searches = defaultdict(dict)
        for row in rows:
            group = self.searches[row["market"], row["ams"]]
            if row["provider"] not in SOURCES or row["provider"] in group:
                raise ValueError("Unexpected or duplicate provider")
            group[row["provider"]] = row
        self.links = links
        self.results = []

    def linked(self, source, ident):
        return {str(UUID(r[0])) for r in self.links.execute(
            "SELECT mbid FROM candidate_links WHERE kind='recording' AND provider=? AND native_id=?",
            (source, ident))}

    def add(self, x, baseline, pool, owners, native):
        if baseline["status"].startswith("verified_"):
            return
        group = self.searches.pop((x["market"], x["id"]))
        adjusted, note = resolve_editions(x, group, self.details, self.linked)
        result = classify(x, baseline, adjusted, pool, owners, native, self.linked)
        if self.localized and (x["market"], x["id"]) in self.localized.groups:
            if result["status"] != "unconfirmed":
                raise ValueError("Localized retry outside unconfirmed baseline")
            result = self.localized.retry(x, baseline, adjusted, pool, owners, native, self.linked)
        if note:
            result["edition"] = note
        self.results.append(dict(market=x["market"], baseline=baseline["status"],
                                 metadata=x, **result))

    def report(self):
        if self.searches or (self.localized and self.localized.groups):
            raise ValueError("Search and audit inputs differ")
        reverse = defaultdict(set)
        for row in self.results:
            for source, ident in row["providers"].items():
                reverse[source, ident].add((row["metadata"]["isrc"], row["recording"]))
        for row in self.results:
            if any(len(reverse[s, i]) > 1 for s, i in row["providers"].items()):
                row.update(status="review", recording=None)
                row["issues"].append("inconsistent_cross_market_link")
        for market in ("br", "us", "jp", "kr", "all"):
            rows = [r for r in self.results if market == "all" or r["market"] == market]
            local = [r for r in rows if "localization" in r]
            if local:
                print("LOCALE", market, dict(Counter(r["status"] for r in local)),
                      "variants", sum(bool(r["localization"]["variants"]) for r in local),
                      "label_hits", sum(bool(r["localization"]["matched_labels"]) for r in local),
                      "new_pools", sum(bool(r["localization"]["extra_candidates"]) for r in local))
            editions = [r for r in rows if r.get("edition")]
            if editions:
                print("EDITIONS", market, dict(Counter(r["edition"]["decision"] for r in editions)),
                      "outcomes", dict(Counter(r["status"] for r in editions)))
            print("ENRICH", market, dict(Counter(r["status"] for r in rows)),
                  "sources", dict(Counter(s for r in rows for s in r["providers"])),
                  "issues", dict(Counter(i for r in rows for i in r["issues"])))
        return self.results
