"""Private incremental recording index. Never grants publication or playback."""
from collections import defaultdict, Counter
import json
import sqlite3
from uuid import UUID

from aria_recording_identity import agrees, isrc, duration_matches
from aria_chart_queue import chart_index
from aria_chart_pipeline import checksum

SOURCES = {"ams", "spotify", "youtube_music"}
ACCEPT = {"supported_recording", "new_recording_candidate"}


def empty():
    return dict(schema=1, generation=None, batches={}, recordings={}, conflicts={}, publish=False)


def read_batch(root):
    def read(name):
        return json.loads((root/name).read_bytes())
    report = read("enrichment.json")
    baseline = read("reverse-report.json")
    files = {"charts.json","reverse-report.json","gap-search.json","editions.json",
             "pending.json","locales.json","local-search.json","reference.json"}
    if (report["publish"] is not False or set(report["inputs"]) != files
            or any(checksum(root/name) != report["inputs"][name] for name in files)
            or report["generation"] != baseline["generation"]
            or report["chart_digest"] != baseline["chart_digest"]
            or report["chart_digest"] != report["inputs"]["charts.json"]):
        raise ValueError("Mixed or modified catalog evidence")
    chart = chart_index(read("charts.json"))
    base = {(r["market"],r["ams"]):r for r in baseline["rows"]}
    if set(chart) != set(base) or len(base) != len(baseline["rows"]):
        raise ValueError("Incomplete baseline")
    pending = {k for k,b in base.items() if not b["status"].startswith("verified_")}
    hits = defaultdict(list)
    for name in ("gap-search.json","local-search.json"):
        for row in read(name):
            if row["state"] == "ok":
                for h in row["hits"]:
                    hits[row["market"],row["ams"],row["provider"],h["id"]].append(h)
    labels = defaultdict(list)
    for v in read("locales.json")["rows"]:
        labels[v["id"],isrc(v["isrc"])].append(v)
    for row in report["rows"]:
        x = row["metadata"]
        k = row["market"],row["providers"]["ams"]
        if k not in pending or row["baseline"] != base[k]["status"]:
            raise ValueError("Unexpected or duplicate enrichment position")
        pending.remove(k)
        raw = dict(chart[k],isrc=isrc(chart[k]["isrc"]))
        if x != raw or not x["isrc"]:
            raise ValueError("Changed chart identity")
        if row["status"] not in ACCEPT:
            continue
        candidates = [x] + [v for v in labels[x["id"],x["isrc"]]
                             if duration_matches(x["duration_ms"],v["duration_ms"],1000)]
        for source,ident in row["providers"].items():
            if source == "ams":
                continue
            found = hits[k[0],k[1],source,ident]
            if not any(agrees(v,h) and duration_matches(x["duration_ms"],h["duration_ms"])
                       and (not h["isrc"] or isrc(h["isrc"]) == x["isrc"])
                       for h in found for v in candidates):
                raise ValueError("Missing independent audio evidence")
    if pending:
        raise ValueError("Missing enrichment positions")
    return report, [(dict(chart[k],isrc=isrc(chart[k]["isrc"])),b) for k,b in base.items()]


def apply(state, report, baseline, batch, observed):
    if state["schema"] != 1 or state["publish"] is not False or observed <= 0:
        raise ValueError("Invalid catalog state")
    generation = report["generation"]
    if state["generation"] not in (None,generation):
        raise ValueError("Reconcile existing recordings before changing generation")
    if batch in state["batches"]:
        if state["batches"][batch]["digest"] != report["chart_digest"]:
            raise ValueError("Reused batch ID")
        return {"replay":1}
    if any(b["time"] > observed for b in state["batches"].values()):
        raise ValueError("Out of order catalog update")
    records = state["recordings"]
    problems = defaultdict(set)
    owners = defaultdict(set)
    groups = defaultdict(list)
    known = defaultdict(set)
    def bind(code, source, ident):
        owners[source,ident].add(code)
    for code, rec in records.items():
        for source, ids in rec["providers"].items():
            for ident in ids:
                bind(code,source,ident)
        if rec["mbid"]:
            known[code].add(rec["mbid"])
    refreshed = set()
    for x,b in baseline:
        code = x["isrc"]
        refreshed.add(code)
        bind(code,"ams",x["id"])
        if b["status"].startswith("verified_"):
            known[code].add(str(UUID(b["recording"])))
        if b["status"] in {"id_conflict","video_only_id","native_outside_snapshot"}:
            problems[code].add(b["status"])
    for row in report["rows"]:
        x = row["metadata"]
        code = x["isrc"]
        refreshed.add(code)
        if row["status"] not in ACCEPT:
            if row["status"] == "review":
                problems[code].add("identity_review")
            continue
        refs = row["providers"]
        if (not code or isrc(code) != code or row["issues"] or len(refs)<2
                or set(refs)-SOURCES or refs.get("ams") != x["id"]
                or not all(isinstance(i,str) and i.strip() for i in refs.values())
                or not agrees(x,x)):
            problems[code].add("insufficient_evidence")
            continue
        if row["status"] == "supported_recording":
            known[code].add(str(UUID(row["recording"])))
        elif row["recording"] or row["baseline"] != "no_match":
            problems[code].add("unexpected_candidate")
            continue
        groups[code].append(row)
        for s,i in refs.items():
            bind(code,s,i)
    for code, mbids in known.items():
        for mbid in mbids:
            bind(code,"mbid",mbid)
        if len(mbids)>1:
            problems[code].add("multiple_recordings")
    for (source,ident),codes in owners.items():
        if len(codes)>1:
            for code in codes:
                problems[code].add("reused_"+source)
    for code in refreshed:
        if state["conflicts"].get(code) == ["identity_review"] and code in groups and not problems[code]:
            del state["conflicts"][code]
        if code in records and not records[code]["mbid"] and known[code] and code not in groups:
            problems[code].add("existing_index_match")
    stats = Counter()
    for code, rows in sorted(groups.items()):
        old = records.get(code)
        rows.sort(key=lambda r:(r["market"],r["metadata"]["id"]))
        anchor = old["metadata"] if old else rows[0]["metadata"]
        if not all(agrees(anchor,r["metadata"]) for r in rows):
            problems[code].add("incompatible_metadata")
        if problems[code] or code in state["conflicts"]:
            continue
        rec = records.setdefault(code,dict(metadata=anchor,providers={},markets={},first=observed,
                                            last=observed,observations=0,mbid=None))
        rec.update(last=observed,observations=rec["observations"]+1,
                   mbid=next(iter(known[code]),None))
        for row in rows:
            rec["markets"][row["market"]] = row["metadata"]
            for s,i in row["providers"].items():
                rec["providers"][s] = sorted(set(rec["providers"].get(s,[])) | {i})
        stats["updated" if old else "added"]+=1
    for code, reasons in problems.items():
        if reasons:
            state["conflicts"][code] = sorted(set(state["conflicts"].get(code,[])) | reasons)
    state["generation"] = generation
    state["batches"][batch] = dict(time=observed,digest=report["chart_digest"])
    stats["quarantined"] = len(state["conflicts"])
    return dict(stats)


def materialize(state, path):
    # Replaceable private overlay. No synthetic MusicBrainz IDs or public rankings.
    db = sqlite3.connect(path)
    db.executescript("""
    CREATE TABLE recording(isrc TEXT PRIMARY KEY, mbid TEXT UNIQUE, title TEXT, credit TEXT,
                           duration_ms INTEGER, first_seen INTEGER, last_seen INTEGER, observations INTEGER);
    CREATE TABLE provider(source TEXT,native_id TEXT,isrc TEXT,PRIMARY KEY(source,native_id));
    CREATE TABLE market(isrc TEXT,country TEXT,metadata TEXT,PRIMARY KEY(isrc,country));
    CREATE INDEX provider_by_recording ON provider(isrc);
    """)
    for code,r in state["recordings"].items():
        if code in state["conflicts"]:
            continue
        x = r["metadata"]
        db.execute("INSERT INTO recording VALUES(?,?,?,?,?,?,?,?)",
                   (code,r["mbid"],x["title"],x["credit"],x["duration_ms"],r["first"],r["last"],r["observations"]))
        db.executemany("INSERT INTO provider VALUES(?,?,?)",
                       [(s,i,code) for s,ids in r["providers"].items() for i in ids])
        db.executemany("INSERT INTO market VALUES(?,?,?)",
                       [(code,m,json.dumps(v,sort_keys=True)) for m,v in r["markets"].items()])
    db.commit()
    counts = db.execute("SELECT count(*),count(mbid) FROM recording").fetchone()
    db.close()
    return dict(active=counts[0],linked=counts[1],new=counts[0]-counts[1])
