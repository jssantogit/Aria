"""Private artist audit. Retain one vote per source and recording."""
from collections import Counter, defaultdict
from contextlib import closing
import sqlite3
from uuid import UUID
from aria_recording_identity import isrc, owners_by_isrc, duration_matches, credit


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


def ams_isrc_recovery(index, links, songs, artists, direct, rows):
    """Require globally unique ISRC, exact artist and metadata; veto contrary native links."""
    codes = {isrc(row.get("isrc")) for row in rows if row["provider"] == "ams"} - {None}
    owners = owners_by_isrc(index, codes)
    stats = Counter()
    resolved = {}
    for row in rows:
        if row["provider"] != "ams":
            continue
        native = row["id"]
        candidates = owners.get(isrc(row.get("isrc")), set())
        if len(candidates) != 1:
            stats["missing_or_shared_isrc"] += 1
            continue
        rec = index.execute("SELECT mbid,is_video FROM base.disc_recording WHERE id=?",
                            (next(iter(candidates)),)).fetchone()
        if not rec or rec[1]:
            stats["not_audio"] += 1
            continue
        rid = str(UUID(bytes=rec[0]))
        ref = songs.get(rid)
        if not ref or artists["ams"].get(row["artist"]) != ref["artist"]:
            stats["wrong_cohort_or_artist"] += 1
            continue
        existing = {r[0] for r in links.execute(
            "SELECT mbid FROM candidate_links WHERE kind='recording' AND provider='ams' AND native_id=?",
            (native,))}
        if existing - {rid} or (native in direct and direct[native]!=rid):
            stats["native_conflict"] += 1
            continue
        if (" ".join(row["title"].casefold().split()) != " ".join(ref["title"].casefold().split())
                or not credit(row.get("credit")) or credit(row["credit"]) != credit(ref["credit"])
                or not duration_matches(ref["duration"],row.get("duration"))):
            stats["metadata_disagreement"] += 1
            continue
        if native in resolved and resolved[native]!=rid:
            raise ValueError("Conflicting recovered AMS recording")
        resolved[native]=rid
        stats["verified_native_isrc"]+=1
    print("AMS_RECOVERY",dict(stats))
    return resolved


def observe(root, pools, sample, index):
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
    # Round robin among artists, excluding previously measured recordings.
    queues = defaultdict(list)
    for native, rid in sorted(tracks["spotify"].items()):
        if songs[rid]["spotify"] is None:
            queues[songs[rid]["artist"]].append(native)
    spotify = [q[i] for i in range(max(map(len,queues.values()), default=0))
               for q in queues.values() if i < len(q)][:240]
    inputs = dict(spotify=spotify, ams_linked=sorted(tracks["ams"]), **{s:sorted(ids) for s,ids in artists.items()})
    print("ARTIST_INPUT", {s:len(ids) for s,ids in inputs.items()}, "prior", len(prior))
    save(root, "native-input.json", inputs)
    data, = collect(root, "AriaPopularityCoverageLiveTest", "native-output.json")
    print("ARTIST_PROBES", data["yt_diagnostics"], "spotify_attempts", data["spotify_attempts"],
          "returned", dict(Counter(i["provider"] for i in data["artist_rows"])))
    baseline = match(data, songs, artists, tracks)
    recovered = data.get("recovered_rows", [])
    with closing(sqlite3.connect(path.as_uri()+"?mode=ro", uri=True)) as db:
        mapped=ams_isrc_recovery(index,db,songs,artists,tracks["ams"],recovered)
    path.unlink()
    print("RECOVERY_ROWS",dict(Counter(r["provider"] for r in recovered)))
    widened={**tracks,"ams":{**tracks["ams"],**mapped}}
    qualified=[r for r in recovered if r["provider"]=="youtube_music" or r["id"] in mapped]
    replaced={(r["provider"],r["artist"],r["id"]) for r in qualified}
    all_rows=dict(data,artist_rows=[r for r in data["artist_rows"]
        if (r["provider"],r["artist"],r["id"]) not in replaced]+qualified)
    return prior, baseline, match(all_rows,songs,artists,widened)


def overlay(pool, prior, live):
    result = []
    for row in pool:
        rid = row["rid"]
        # A national rank keeps priority. Live artist evidence supersedes a cached rank.
        extra = {**prior.get(rid, {}), **live.get(rid, {})}
        result.append(dict(row, **{k:v for k,v in extra.items() if row[k] is None}))
    return result
