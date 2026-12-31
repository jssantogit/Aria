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


class Enrichment:
    def __init__(self, rows, links):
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
        result = classify(x, baseline, group, pool, owners, native, self.linked)
        self.results.append(dict(market=x["market"], baseline=baseline["status"],
                                 metadata=x, **result))

    def report(self):
        if self.searches:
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
            print("ENRICH", market, dict(Counter(r["status"] for r in rows)),
                  "sources", dict(Counter(s for r in rows for s in r["providers"])),
                  "issues", dict(Counter(i for r in rows for i in r["issues"])))
        return self.results
