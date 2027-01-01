"""Private artist audit. Retain one vote per source and recording."""
from collections import Counter, defaultdict
from contextlib import closing
import sqlite3


def rank(item):
    pos, size = item["position"], item["size"]
    if type(pos) != int or type(size) != int or not 1 <= pos <= size or size < 2:
        raise ValueError("invalid artist rank")
    return (size-pos)/(size-1)


def linked(db, kind, ids, providers):
    choices = defaultdict(set)
    for mbid in sorted(ids):
        for provider, native in db.execute(
                "SELECT provider,native_id FROM candidate_links WHERE kind=? AND mbid=?", (kind, mbid)):
            if provider in providers and native:
                choices[provider, native].add(mbid)
    result = {p: {} for p in providers}
    for (provider, native), targets in choices.items():
        if len(targets) == 1:
            result[provider][native] = next(iter(targets))
    return result


def match(data, songs, artists, tracks):
    stats = Counter()
    verified = defaultdict(list)
    def fold(s):
        return " ".join(s.casefold().split())
    for group in ("artist_rows", "rows"):
        for item in data[group]:
            src = item["provider"]
            if group == "rows" and src != "spotify":
                continue
            rid = tracks[src].get(item["id"])
            ref = songs.get(rid)
            if not ref or (group == "artist_rows" and artists[src].get(item["artist"]) != ref["artist"]):
                stats[src+"_unlinked"] += 1
                continue
            if fold(item["title"]) != fold(ref["title"]):
                stats[src+"_title"] += 1
                continue
            if not ref["duration"] or not item.get("duration") or abs(ref["duration"]-item["duration"]) > 2000:
                stats[src+"_duration"] += 1
                continue
            if src == "spotify":
                value = item.get("plays")
                if type(value) != int or not 0 <= value < 2**63 or ref["spotify"] is not None:
                    continue
            else:
                value = rank(item)
            verified[rid, src].append(value)
    updates = defaultdict(dict)
    for (rid, src), values in verified.items():
        if len(values) != 1:
            stats[src+"_ambiguous"] += 1
            continue
        updates[rid]["ytm" if src == "youtube_music" else src] = values[0]
        stats[src+"_verified"] += 1
    print("ARTIST_MATCH", dict(stats))
    return updates


def observe(root, pools, sample):
    from aria_chart_pipeline import collect, inventory, save
    songs = {r["rid"]: r for pool in pools for r in pool
             if r["size"] == 1 and r["year"] and r["group"] and not r["version"]}
    prior = defaultdict(dict)
    for row in sample.get("artist_relative", []):
        rid = row["recording_mbid"]
        if rid not in songs or row["artist_mbid"] != songs[rid]["artist"]:
            continue
        for src, field in (("ams", "ams"), ("youtube_music", "ytm")):
            if src in row and row[src]["market"] == "BR":
                prior[rid][field] = rank(row[src])
    inventory(root)
    path = root/"reference-links-candidate.sqlite"
    with closing(sqlite3.connect(path.as_uri()+"?mode=ro", uri=True)) as db:
        artists = linked(db, "artist", {r["artist"] for r in songs.values()}, ("ams","youtube_music"))
        tracks = linked(db, "recording", songs, ("ams","youtube_music","spotify"))
    path.unlink()
    # Round robin among artists, excluding previously measured recordings.
    queues = defaultdict(list)
    for native, rid in sorted(tracks["spotify"].items()):
        if songs[rid]["spotify"] is None:
            queues[songs[rid]["artist"]].append(native)
    spotify = [q[i] for i in range(max(map(len,queues.values()), default=0))
               for q in queues.values() if i < len(q)][:240]
    inputs = dict(spotify=spotify, **{s:sorted(ids) for s,ids in artists.items()})
    print("ARTIST_INPUT", {s:len(ids) for s,ids in inputs.items()}, "prior", len(prior))
    save(root, "native-input.json", inputs)
    data, = collect(root, "AriaPopularityCoverageLiveTest", "native-output.json")
    print("ARTIST_PROBES", data["yt_diagnostics"], "spotify_attempts", data["spotify_attempts"],
          "returned", dict(Counter(i["provider"] for i in data["artist_rows"])))
    return prior, match(data, songs, artists, tracks)


def overlay(pool, prior, live):
    result = []
    for row in pool:
        rid = row["rid"]
        # A national rank keeps priority. Live artist evidence supersedes a cached rank.
        extra = {**prior.get(rid, {}), **live.get(rid, {})}
        result.append(dict(row, **{k:v for k,v in extra.items() if row[k] is None}))
    return result
