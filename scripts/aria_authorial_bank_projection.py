#!/usr/bin/env python3
"""Full effective genre membership -> Aria-owned collections, using authenticated
Index components. Produces additive UNSIGNED candidate packs (never a channel
update). A dated recording means its earliest known ordinary release group year,
not a proven recording date. Optional public popularity signals. No audio or personal history.
"""
import argparse, collections, hashlib, json, os, sqlite3, tempfile, time
from pathlib import Path
from uuid import UUID, uuid5, NAMESPACE_DNS
from aria_index_static_projection import selected, NEEDED
from aria_index_genre_revision import attach_induction
from aria_index_genre_supplement_revision import (
    attach_supplement, prepare, old_guards, extra_guard, CONTEXT_GUARD, DIRECT_SQL,
)
from aria_index_editorial_revision import attach_formats
from aria_index_query_bank import routes
from aria_index_static_v2 import build, get_page, route_segment
from aria_source_index import read, require

VERSION="aria-authorial-bank-v1"
NAMESPACE=uuid5(NAMESPACE_DNS,"aria.editorial.collection.identity.v1")
TOTAL_TRACKS=48_460_141
TOTAL_CONTEXT=26_225_394+2_075_817

def enc(x):return json.dumps(x,ensure_ascii=False,sort_keys=True,separators=(",",":")).encode()
def sha(x):return hashlib.sha256(x).hexdigest()
def identity(kind,id):return {"namespace":kind,"id":id}
def stable_id(kind,recipe,scope):return str(uuid5(NAMESPACE,enc([kind,recipe,scope]).decode()))

def prepare_years(db, *, keep_formats=False):
    # Every recording is considered across its ordinary official release
    # groups; group identity and primary type must match the pinned snapshot.
    # No secondary type and no edition-year substitution.
    db.execute("PRAGMA query_only=OFF")
    db.executescript("""
        CREATE TEMP TABLE ordinary_group(id INTEGER PRIMARY KEY,year INTEGER NOT NULL);
        INSERT INTO ordinary_group
        SELECT g.id,g.first_year FROM base.disc_group g
        JOIN formats.group_identity f ON f.mbid=g.mbid AND f.primary_type=g.primary_type
        JOIN base.disc_group_type t ON t.id=g.primary_type
        WHERE lower(t.name) IN ('album','single','ep') AND g.first_year BETWEEN 1900 AND 2026
        AND NOT EXISTS(SELECT 1 FROM formats.group_type l WHERE l.group_id=f.id);
        CREATE TEMP TABLE rec_year(recording INTEGER PRIMARY KEY,year INTEGER NOT NULL);
        INSERT INTO rec_year
        SELECT x.recording,MIN(o.year) FROM base.disc_group_recording x
        JOIN ordinary_group o ON o.id=x.release_group GROUP BY x.recording;
    """)
    counts=dict(groups=db.execute("SELECT count(*) FROM ordinary_group").fetchone()[0],
                recordings=db.execute("SELECT count(*) FROM rec_year").fetchone()[0])
    require(counts["groups"]>0 and counts["recordings"]>0,"ordinary release dates empty")
    db.commit()
    if not keep_formats:
        db.execute("DETACH DATABASE formats")
    db.execute("PRAGMA query_only=ON")
    print("ARIA_AUTHORIAL_YEARS",json.dumps(counts,sort_keys=True),flush=True)
    return counts

def effective(db,route):
    # The same effective membership union and exclusions as the verified full
    # signed genre draft. Keep it route-local to avoid a second 48M row bank.
    db.execute("PRAGMA query_only=OFF")
    db.executescript("""
       DROP TABLE IF EXISTS temp.effective_members;
       DROP TABLE IF EXISTS temp.effective_context;
       CREATE TEMP TABLE effective_members(recording INTEGER PRIMARY KEY,tier INTEGER NOT NULL,evidence TEXT NOT NULL,eligible INTEGER NOT NULL);
       CREATE TEMP TABLE effective_context(recording INTEGER PRIMARY KEY,tier INTEGER NOT NULL,evidence TEXT NOT NULL,eligible INTEGER NOT NULL);
    """)
    db.execute("""
       INSERT INTO effective_members SELECT recording,0,'direct_recording_membership',
       CASE WHEN direct_votes>0 OR prior_confirmed>0 THEN 1 ELSE 0 END
       FROM bank.route_recording WHERE route=?""",(route,))
    db.execute("""INSERT INTO effective_members SELECT i.recording,1,i.evidence,
       CASE WHEN i.evidence LIKE 'inferred_from_%' AND (i.artist_votes>0 OR i.artist_support>0)
         AND i.artist_mbid IS NOT NULL THEN 1 ELSE 0 END
       FROM induction.induced_recording i WHERE i.route=? AND """+old_guards()["tracks"],(route,))
    db.execute("""INSERT INTO effective_members SELECT s.entity,
       CASE WHEN s.evidence IN """+DIRECT_SQL+""" THEN 0 ELSE 1 END,s.evidence,
       CASE WHEN s.source_votes>0 AND (s.evidence IN """+DIRECT_SQL+""" OR
         (s.evidence LIKE 'inferred_from_%' AND s.artist_mbid IS NOT NULL)) THEN 1 ELSE 0 END
       FROM supp.supp_recording s WHERE s.route=? AND """+extra_guard("tracks"),(route,))
    db.execute("""INSERT INTO effective_context SELECT x.recording,2,
         CASE WHEN x.tagged_official_groups>0 THEN 'official_tagged_release_context' ELSE 'solo_artist_discography_context' END,1
         FROM mbctx.route_recording_context x WHERE x.route=? AND x.existing_recording_membership=0
         AND (x.tagged_official_groups>0 OR (x.tagged_official_groups=0 AND x.solo_artist IS NOT NULL))
         AND """+CONTEXT_GUARD,(route,))
    require(db.execute("SELECT count(*) FROM effective_members m JOIN effective_context c USING(recording)").fetchone()[0]==0,"context leaked into membership")
    out=(db.execute("SELECT count(*) FROM effective_members").fetchone()[0],
         db.execute("SELECT count(*) FROM effective_context").fetchone()[0])
    db.commit();db.execute("PRAGMA query_only=ON")
    return out

def attach_popularity(db,snapshot,generation,previous=None):
    from aria_popularity_history import growth
    gains,coverage=growth(previous,snapshot) if previous is not None else ({},{})
    require(snapshot["scope"]=="aria_recording_popularity_v1" and snapshot["generation"]==generation,"popularity lineage")
    db.execute("PRAGMA query_only=OFF")
    try:
        db.execute("CREATE TEMP TABLE aria_popularity(mbid BLOB PRIMARY KEY,spotify INTEGER,ams REAL,ytm REAL,lb INTEGER,gain REAL) WITHOUT ROWID")
        for row in snapshot["rows"]:
            rid=row["recording_mbid"]
            require(str(UUID(rid))==rid and UUID(rid).int>0,"noncanonical recording")
            counts=[row.get(k) for k in ("spotify_plays","listenbrainz_listens")]
            require(all(v is None or type(v)==int and 0<=v<2**63 for v in counts),"invalid total")
            charts=[]
            for name in ("ams","ytm"):
                chart=row.get(name)
                if chart is None:
                    charts.append(None)
                    continue
                pos,size=chart["position"],chart["size"]
                require(chart["market"]=="BR" and type(pos)==type(size)==int and 1<=pos<=size and size>1,"chart scope")
                charts.append((size-pos)/(size-1))
            db.execute("INSERT INTO aria_popularity VALUES(?,?,?,?,?,?)",(UUID(rid).bytes,counts[0],*charts,counts[1],gains.get(rid)))
        db.commit()
    finally:
        db.execute("PRAGMA query_only=ON")

    return coverage

def popularity_sql(discovery,trending=False):
    def percentile(col):
        w="PARTITION BY bucket"
        return f"""CASE WHEN {col} IS NOT NULL AND MIN({col}) OVER({w})<MAX({col}) OVER({w})
         THEN (RANK() OVER({w} ORDER BY {col} NULLS LAST)-1+
              (COUNT(*) OVER({w},{col})-1)*0.5)/(COUNT({col}) OVER({w})-1) END"""
    target="gain" if trending else ("-abs(score-0.55)+0.20*ifnull(gain,0)" if discovery else "score")
    return f"""
    normalized AS (
        SELECT pool.*,p.ams,p.ytm,p.gain,{percentile('spotify')} AS sp,{percentile('lb')} AS listens
        FROM pool LEFT JOIN temp.aria_popularity p ON p.mbid=pool.mbid
    ), scored AS (
        SELECT *, (35*ifnull(sp,0)+30*ifnull(ams,0)+25*ifnull(ytm,0)+10*ifnull(listens,0)) /
            (35*(sp IS NOT NULL)+30*(ams IS NOT NULL)+25*(ytm IS NOT NULL)+10*(listens IS NOT NULL)) AS score
        FROM normalized
    ), prioritized AS (
        SELECT *,{target} AS priority FROM scored {"WHERE gain>0" if trending else ""}
    ),"""

def candidates(db,table,scope,bucket=False,limit=40,trending=False,essentials=False):
    require(table in ("effective_members","effective_context") and 6<=limit<=100,"candidate params")
    year="y.year" if bucket else "0"
    join="JOIN rec_year y ON y.recording=e.recording" if bucket else "LEFT JOIN rec_year y ON y.recording=e.recording"
    ranked=db.execute("SELECT 1 FROM sqlite_temp_master WHERE name='aria_popularity'").fetchone() is not None
    if trending and not ranked:return {}
    extra=popularity_sql(table=="effective_context",trending) if ranked else ""
    source="prioritized" if ranked else "pool"
    priority="priority DESC NULLS LAST," if ranked else ""
    within = f"tier,{priority}rank,recording" if essentials else f"{priority}tier,rank,recording"
    across = f"tier,credit_rank,{priority}rank,recording" if essentials else f"{priority}tier,credit_rank,rank,recording"
    salt=int(sha(scope.encode())[:8],16)
    sql=f"""
    WITH pool AS (
      SELECT r.id recording,r.mbid,r.title,c.name credit,r.credit_id,r.duration_ms,e.evidence,e.tier,
             {year} bucket,y.year original_year,((r.id*1103515245+?)%2147483647) rank
      FROM {table} e JOIN base.disc_recording r ON r.id=e.recording
      JOIN base.disc_credit c ON c.id=r.credit_id {join}
      WHERE e.eligible=1 AND r.is_video=0 AND trim(r.title)<>'' AND trim(c.name)<>''
    ), {extra} credit_order AS (
      SELECT *,row_number() OVER(PARTITION BY bucket,credit_id ORDER BY {within}) credit_rank FROM {source}
    ), recipe_order AS (
      SELECT *,row_number() OVER(PARTITION BY bucket ORDER BY {across}) recipe_rank
      FROM credit_order WHERE credit_rank<=3
    )
    SELECT * FROM recipe_order WHERE recipe_rank<=? ORDER BY bucket,recipe_rank
    """
    grouped=collections.defaultdict(list)
    for r in db.execute(sql,(salt,limit)):
        item=dict(identity=identity("musicbrainz_recording",str(UUID(bytes=r["mbid"]))),
            title=r["title"],credit=r["credit"],credit_id=r["credit_id"],duration_ms=r["duration_ms"],
            evidence=r["evidence"],tier=r["tier"],original_year=r["original_year"],
            year_evidence="earliest_known_ordinary_group_year" if r["original_year"] is not None else None)
        grouped[r["bucket"]].append(item)
    return grouped

def curated(rows,exclude=(),limit=40):
    seen=set(exclude);credits=collections.Counter();result=[]
    for item in rows:
        rid=item["identity"]["id"];credit=item["credit_id"]
        if rid in seen or credits[credit]>=3:continue
        seen.add(rid);credits[credit]+=1;result.append(item)
        if len(result)==limit:break
    return result if len(result)>=6 and len(credits)>=2 else []

def genre_pair(db, scope):
    # Keep enough candidates to replace every recording reserved for Essentials.
    pool = candidates(db, "effective_members", scope, limit=60).get(0, [])
    if len(pool) < 46:
        return curated(pool), []
    ranked = candidates(db, "effective_members", scope, limit=len(pool)-40, essentials=True)
    essentials = curated(ranked.get(0, []), limit=20)
    return curated(pool, {r["identity"]["id"] for r in essentials}), essentials


def decade_members(years):
    # Balanced across actual year-qualified windows, not a byte-for-byte
    # copy of a single year or of another provider's chart.
    groups=collections.defaultdict(list)
    for year,rows in years.items():
        if year:groups[year//10*10].append((year,rows))
    for decade,ordered in sorted(groups.items()):
        ordered.sort()
        woven=[rows[i] for i in range(max(map(lambda x:len(x[1]),ordered))) for _,rows in ordered if i<len(rows)]
        yield decade,curated(woven)

def playlist(recipe,scope,title,rows,generation):
    rows=curated(rows)
    if not rows:return None
    pid=stable_id("aria_editorial_playlist",recipe,scope)
    members=[dict({k:v for k,v in r.items() if k not in ("credit_id","tier")},position=i,origin="index")
             for i,r in enumerate(rows)]
    revision=sha(enc([VERSION,recipe,scope,members]))
    descriptor=dict(identity=identity("aria_editorial_playlist",pid),recipe=recipe,scope=scope,title=title,
        recipe_version=VERSION,editorial_revision=revision,generation=generation,
        member_count=len(members),artwork_ref=None,ownership="aria",publication_state="unsigned_candidate",
        member_route=f"entity/aria_editorial_playlist/{pid}/members")
    return descriptor,members

def main():
    ap=argparse.ArgumentParser();ap.add_argument("--output",type=Path,required=True);ap.add_argument("--reference",type=Path,required=True);ap.add_argument("--popularity",type=Path);ap.add_argument("--previous-popularity",type=Path);a=ap.parse_args()
    require(not a.previous_popularity or a.popularity,"missing current popularity")
    a.output.mkdir(exist_ok=True,parents=True)
    here=a.reference
    fmt=read(here/"aria_index_editorial_format_pins.json")
    NEEDED["authorial"]=("base","bank","mbctx")
    families={"catalog":{},"genre":{},"entities":{}}
    playlists=[];stations=[];counts=collections.Counter();recipe_counts=collections.Counter()
    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as td:
        stage=Path(td);db,m,full_sha=selected(stage,"authorial",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        generation=m["generation"]
        try:
            attach_induction(db,m,full_sha,stage)
            attach_supplement(db,m,full_sha,stage,read(here/"aria_index_genre_supplement_pins.json"))
            prepare(db)
            require(fmt["snapshot"]==m["components"]["editions"]["edition_snapshot"] and fmt["core_sha256"]==m["components"]["editions"]["core_sha256"],"format lineage")
            attach_formats(db,stage,fmt);year_counts=prepare_years(db)
            popularity_digest=None
            if a.popularity:
                payload=a.popularity.read_bytes()
                prior=a.previous_popularity.read_bytes() if a.previous_popularity else None
                growth_coverage=attach_popularity(db,json.loads(payload),generation,json.loads(prior) if prior else None)
                popularity_digest=sha(payload)
            for item in routes(db):
                rid,label=item["id"],item["title"];scope="genre/"+route_segment(rid)+"/tracks"
                genre_route="genre/"+route_segment(rid)
                n,context=effective(db,rid);counts["track_memberships"]+=n;counts["context_memberships"]+=context
                own=[]
                panorama,essentials=genre_pair(db,scope)
                discovery=curated(candidates(db,"effective_context",scope+"|discovery").get(0,[]),
                    [r["identity"]["id"] for r in panorama+essentials])
                def emit(recipe,key,title,rows):
                    pair=playlist(recipe,key,title,rows,generation)
                    if pair is None:return
                    meta,members=pair;require(meta["member_route"] not in families["entities"],"duplicate descriptor")
                    families["entities"][meta["member_route"]]=members
                    own.append(meta);playlists.append(meta);recipe_counts[recipe]+=1
                emit("genre_panorama",scope,"Panorama: "+label,panorama)
                emit("genre_essentials",scope,"Essenciais: "+label,essentials)
                emit("genre_discovery",scope,"Descobertas: "+label,discovery)
                if panorama:
                    sid=stable_id("aria_station_recipe","genre",scope)
                    policy=dict(buffer=20,repeat_same_recording=False,availability="resolve_at_use",
                        artist_cooldown=3,artist_cooldown_scope="all")
                    station=dict(identity=identity("aria_station_recipe",sid),title="Estação: "+label,
                        recipe="genre",scope=scope,seed_route=scope,recipe_version="aria-station-v1",
                        editorial_revision=sha(enc([scope,policy])),generation=generation,ownership="aria",
                        artwork_ref=None,publication_state="unsigned_candidate",queue_policy=policy,
                        detail_route=f"entity/aria_station_recipe/{sid}/descriptor")
                    stations.append(station);families["entities"][station["detail_route"]]=[station]
                    families["genre"][genre_route+"/aria_station_recipes"]=[station]
                years=candidates(db,"effective_members",scope+"|year",bucket=True) if n>=6 else {}
                for year,rows in sorted(years.items()):
                    if year:emit("genre_year",scope+":year:"+str(year),label+" em "+str(year),rows)
                for decade,rows in decade_members(years):
                    emit("genre_decade",scope+":decade:"+str(decade),label+": anos "+str(decade),rows)
                if own:families["genre"][genre_route+"/aria_editorial_playlists"]=own
                counts["routes_checked"]+=1
                print("ARIA_AUTHORIAL_BANK_ROUTE",json.dumps(dict(route=rid,tracks=n,context=context,collections=len(own))),flush=True)
            require(counts["track_memberships"]==TOTAL_TRACKS and counts["context_memberships"]==TOTAL_CONTEXT,"full signed draft membership reconciliation")
        finally:db.close()
    families["catalog"]["catalog/aria_editorial_playlists"]=playlists
    families["catalog"]["catalog/aria_station_recipes"]=stations
    require(len({x["identity"]["id"] for x in playlists+stations})==len(playlists)+len(stations),"identifier collision")
    report={}
    for name,paths in families.items():
        dest=a.output/name
        root=build(dest,generation,paths.items(),dict(family=name,source_generation=generation,scope="authorial_unsigned_full_membership_projection"))
        require(root["route_count"]==len(paths),"route count")
        for route,rows in paths.items():
            first=get_page(dest,root,route,None)
            require(first["total"]==len(rows) and first["rows"]==rows[:50],"first page")
            last=get_page(dest,root,route,dict(generation=generation,route=route,page=(len(rows)-1)//50))
            require(last["next"] is None and last["rows"]==rows[((len(rows)-1)//50)*50:],"tail page")
        report[name]=dict(routes=len(paths),rows=sum(map(len,paths.values())),root_sha=sha((dest/"catalog-root-v2.json").read_bytes()))
    receipt=dict(scope="unsigned_additive_candidate_not_published",generation=generation,full_proof=full_sha,
        effective=dict(counts),dates=year_counts,recipes=dict(recipe_counts),playlists=len(playlists),
        stations=len(stations),members=sum(p["member_count"] for p in playlists),families=report,lookup="unchanged",
        evidence_policy="full_route_membership_credit_diversity_earliest_known_ordinary_release_year",
        reference_editorial_root="75811437801c2eae9af8c3e4c729a042ddc01d462fbcfea7e824d166e3be1cda")
    if popularity_digest:
        receipt["popularity_sha256"]=popularity_digest
        if prior:
            receipt["previous_popularity_sha256"]=sha(prior)
            receipt["growth_coverage"]=growth_coverage
    (a.output/"authorial-proof.json").write_bytes(enc(receipt)+b"\n")
    print("ARIA_AUTHORIAL_BANK_COMPLETE",json.dumps(receipt,sort_keys=True),flush=True)
if __name__=="__main__":main()
