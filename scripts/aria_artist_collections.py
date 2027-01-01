"""Extra artist collections. Only explicit recording evidence may select a version or role."""
from collections import defaultdict
from itertools import groupby
from uuid import UUID
from aria_authorial_bank_projection import identity, stable_id, attach_popularity
from aria_source_index import require

EXTERNAL = {"artist_related": "verified_similarity", "artist_influences": "documented_influence"}
VERSIONS = {"artist_live": "live", "artist_remixes": "remix", "artist_acoustic": "acoustic"}


def scores(rows):
    totals, weights = defaultdict(float), defaultdict(int)
    for source, weight in (("spotify", 35), ("ams", 30), ("ytm", 25), ("lb", 10)):
        values = sorted((r[source], r["rid"]) for r in rows if r.get(source) is not None)
        if source in ("spotify", "lb"):
            if len(values) < 2 or values[0][0] == values[-1][0]:
                continue
            start = 0
            for _, group in groupby(values, lambda pair: pair[0]):
                ids = [rid for _, rid in group]
                percentile = (start + (len(ids)-1)/2)/(len(values)-1)
                start += len(ids)
                for rid in ids:
                    totals[rid] += weight * percentile
                    weights[rid] += weight
        else:
            for value, rid in values:
                totals[rid] += weight * value
                weights[rid] += weight
    return {rid: value/weights[rid] for rid, value in totals.items()}


def spread(rows, limit=40, *, minimum=0):
    groups = defaultdict(list)
    for r in rows:
        groups[r.get("peer") or r.get("group") or r["rid"]].append(r)
    selected = [group[i] for i in range(min(3, limit)) for group in groups.values() if len(group)>i][:limit]
    # Only fill the shortfall, still rotating albums in score order.
    for i in range(3, min(minimum, limit)):
        if len(selected) >= minimum:
            break
        selected.extend([g[i] for g in groups.values() if len(g)>i][:minimum-len(selected)])
    return selected


def compile_artist(artist, scope, recordings, *, diagnostics=None):
    direct = [r for r in recordings if not r.get("peer")]
    originals = [r for r in direct if r.get("group") and r.get("year") and not r.get("version")]
    solo = [r for r in originals if r["size"] == 1]
    popularity = scores(solo)
    measured = [dict(r, score=popularity[r["rid"]]) for r in solo if r["rid"] in popularity]
    measured.sort(key=lambda r: (-r["score"], r["rid"]))
    # Keep only one edition per normalized title in the two complementary selections.
    unique = {}
    for r in measured:
        unique.setdefault(" ".join(r["title"].casefold().split()), r)
    qualified = [r for r in unique.values() if r["score"] >= .5]
    hits = spread(qualified, 20, minimum=6)
    cuts = spread([r for r in reversed(list(unique.values())) if r["score"] < .5], 20, minimum=6)
    if diagnostics is not None:
        observed = [r for r in solo if any(r.get(k) is not None for k in ("spotify","ams","ytm","lb"))]
        stages = dict(direct=len(direct), dated_originals=len(originals), single_credit=len(solo),
                      observed=len(observed), scored=len(measured),
                      above_cutoff=sum(r["score"]>=.5 for r in measured),
                      distinct_titles=sum(r["score"]>=.5 for r in unique.values()),
                      selected=len(hits))
        diagnostics.update(stages=stages,
                           recovered=len(spread(qualified, 20))<6<=len(hits),
                           groups=len({r["group"] for r in hits}),
                           outcome=next((k for k,v in stages.items() if v<6), "eligible"),
                           sources={k:sum(r.get(k) is not None for r in solo)
                                    for k in ("spotify","ams","ytm","lb")})
    phases = {}
    for r in sorted(originals, key=lambda r: (r["year"], -popularity.get(r["rid"], -1), r["rid"])):
        phases.setdefault(r["group"], r)
    career = list(phases.values())
    if len(career) > 40:
        career = [career[i*(len(career)-1)//39] for i in range(40)]
    picks = {"artist_essentials": hits, "artist_deep_cuts": cuts if len(hits)>=6 else [],
             "artist_career": career if len({r["year"] for r in career})>=2 else [],
             "artist_guest": spread([r for r in direct if r.get("role")=="guest" and r["size"]>=2])}
    for kind, version in VERSIONS.items():
        picks[kind] = spread([r for r in direct if r.get("version")==version])
    for kind, relation in EXTERNAL.items():
        peers = [r for r in recordings if r.get("relation")==relation and r.get("peer")
                 and r["peer"]!=artist and r["size"]==1]
        picks[kind] = spread(peers) if len({r["peer"] for r in peers})>=2 else []
    for kind, selected in picks.items():
        if len(selected)<6:
            continue
        pid = stable_id("aria_editorial_playlist", kind, scope)
        members = []
        for i, r in enumerate(selected):
            item = dict(identity=identity("musicbrainz_recording", r["rid"]), artist_id=artist,
                        recipe_id=pid, position=i, origin="index", title=r["title"], credit=r["credit"],
                        duration_ms=r["duration"], credit_artist_count=r["size"],
                        evidence="verified_artist_recipe_v1", is_video=False)
            if kind in ("artist_essentials", "artist_deep_cuts", "artist_career"):
                item.update(group_id=r["group"], original_year=r["year"],
                            year_evidence="earliest_known_ordinary_group_year")
            if "score" in r:
                item["artist_percentile"] = r["score"]
            if kind in EXTERNAL:
                item.update(related_artist_id=r["peer"], relation=r["relation"])
            if kind in VERSIONS:
                item.update(version_type=r["version"], group_id=r["group"])
            if kind=="artist_guest":
                item["credit_role"]="guest"
            if r.get("source"):
                item["proof_id"]=r["source"]
            members.append(item)
        yield kind, pid, members

def evidence_stream(db, generation, popularity=None, facts=None):
    """Yield one artist at a time. No inferred guest roles or title-based version detection."""
    if popularity is not None:
        attach_popularity(db, popularity, generation)
    db.execute("PRAGMA query_only=OFF")
    if popularity is None:
        db.execute("CREATE TEMP TABLE aria_popularity(mbid BLOB PRIMARY KEY,spotify,ams,ytm,lb)")
    db.execute("CREATE TEMP TABLE artist_fact(seed INTEGER, recording INTEGER, kind TEXT, proof TEXT, PRIMARY KEY(seed,recording)) WITHOUT ROWID")
    if facts is not None:
        require(facts["generation"]==generation and facts["scope"]=="aria_artist_proofs_v1","artist lineage")
        for f in facts["rows"]:
            kind = f["kind"]
            require(kind in {"guest","verified_similarity","documented_influence"} and
                    isinstance(f["proof_id"],str) and 0<len(f["proof_id"].strip())<=256,"artist proof")
            peer = f.get("peer")
            require((kind=="guest") == (peer is None), "relationship target")
            cur = db.execute("""INSERT INTO artist_fact SELECT a.id,r.id,?,?
                FROM base.disc_artist a JOIN base.disc_recording r ON r.mbid=?
                JOIN ca ON ca.credit=r.credit_id JOIN base.disc_artist p ON p.id=ca.artist
                JOIN cs ON cs.credit=ca.credit WHERE a.mbid=? AND p.mbid=? AND r.is_video=0 AND
                ((?='guest' AND a.id=p.id AND cs.n>=2) OR (?!='guest' AND a.id!=p.id AND cs.n=1))""",
                (kind,f["proof_id"],UUID(f["recording"]).bytes,UUID(f["artist"]).bytes,
                 UUID(peer or f["artist"]).bytes,kind,kind))
            require(cur.rowcount==1,"unverified artist or recording")
    db.executescript("""
      CREATE TEMP TABLE artist_group(recording INTEGER PRIMARY KEY, gid BLOB, year INTEGER, version TEXT);
      INSERT INTO artist_group
        SELECT x.recording,min(g.mbid),y.year,NULL FROM base.disc_group_recording x
        JOIN rec_year y ON y.recording=x.recording JOIN ordinary_group o ON o.id=x.release_group AND o.year=y.year
        JOIN base.disc_group g ON g.id=o.id GROUP BY x.recording;
      INSERT OR IGNORE INTO artist_group
        SELECT x.recording,min(g.mbid),NULL,min(lower(t.label))
        FROM formats.group_type l JOIN formats.type t ON t.id=l.type_id
        JOIN formats.group_identity f ON f.id=l.group_id
        JOIN base.disc_group g ON g.mbid=f.mbid AND g.primary_type=f.primary_type
        JOIN base.disc_group_recording x ON x.release_group=g.id
        WHERE lower(t.label) IN ('live','remix','acoustic')
        GROUP BY x.recording HAVING count(DISTINCT lower(t.label))=1;
    """)
    query = """
        WITH credits AS (
          SELECT ca.artist seed,r.id rec FROM ca JOIN base.disc_recording r ON ca.credit=r.credit_id
          UNION ALL SELECT seed,recording FROM artist_fact WHERE kind!='guest'
        )
        SELECT c.seed,a.mbid artist,r.mbid rid,r.title,d.name credit,r.duration_ms duration,
               cs.n size,g.gid,g.year,g.version,p.spotify,p.lb,p.ams,p.ytm,
               f.kind,f.proof source,peer.mbid peer
        FROM credits c JOIN base.disc_artist a ON a.id=c.seed
        JOIN base.disc_recording r ON r.id=c.rec JOIN base.disc_credit d ON d.id=r.credit_id
        JOIN cs ON cs.credit=r.credit_id
        LEFT JOIN artist_group g ON g.recording=r.id LEFT JOIN aria_popularity p ON p.mbid=r.mbid
        LEFT JOIN artist_fact f ON f.seed=c.seed AND f.recording=r.id
        LEFT JOIN ca target ON target.credit=r.credit_id AND f.kind!='guest'
        LEFT JOIN base.disc_artist peer ON peer.id=target.artist
        WHERE r.is_video=0 AND trim(r.title)<>'' AND trim(d.name)<>'' AND (g.gid IS NOT NULL OR f.kind IS NOT NULL)
        ORDER BY c.seed,r.mbid"""
    for seed, rows in groupby(db.execute(query),lambda r:r["seed"]):
        pool = []
        for row in rows:
            item = dict(row)
            for key in ("artist","rid","gid","peer"):
                if item[key] is not None:
                    item[key] = str(UUID(bytes=item[key]))
            item["group"] = item.pop("gid")
            kind = item.pop("kind")
            item["role" if kind=="guest" else "relation"] = kind
            pool.append(item)
        yield seed, pool
