#!/usr/bin/env python3
"""Full artist and global authorial eligibility, on the authenticated Index.
Compact per-artist recipe profiles are generated for ALL credited artists,
not a sample. They bind exact existing discography routes; a profile is not
a prevalidated stream or a claim of popularity. Dates are ordinary release
group years, not recording dates."""
import argparse,collections,itertools,json,os,sqlite3,tempfile
from pathlib import Path
from uuid import UUID
from aria_source_index import read,require
from aria_index_static_projection import selected,NEEDED
from aria_index_editorial_revision import attach_formats
from aria_index_static_v2 import build,get_page
from aria_authorial_bank_projection import prepare_years,stable_id,identity,curated,decade_members,playlist,sha,enc

MIN=6
POLICY="aria-artist-authorial-profile-v1"

def prepare_profiles(db):
    db.execute("PRAGMA query_only=OFF")
    db.executescript("""
      CREATE TEMP TABLE cp(credit INTEGER PRIMARY KEY,n INTEGER NOT NULL);
      INSERT INTO cp SELECT credit_id,count(*) FROM base.disc_recording
      WHERE is_video=0 AND trim(title)<>'' GROUP BY credit_id;
      CREATE TEMP TABLE ca(credit INTEGER,artist INTEGER,PRIMARY KEY(credit,artist)) WITHOUT ROWID;
      INSERT INTO ca SELECT DISTINCT credit,artist FROM base.disc_credit_artist
      WHERE credit IN(SELECT credit FROM cp);
      CREATE INDEX ca_artist ON ca(artist,credit);
      CREATE TEMP TABLE cs(credit INTEGER PRIMARY KEY,n INTEGER NOT NULL);
      INSERT INTO cs SELECT credit,count(*) FROM ca GROUP BY credit;
      CREATE TEMP TABLE at(artist INTEGER PRIMARY KEY,n INTEGER NOT NULL,solo INTEGER NOT NULL,collab INTEGER NOT NULL);
      INSERT INTO at SELECT ca.artist,sum(cp.n),
      sum(CASE WHEN cs.n=1 THEN cp.n ELSE 0 END),
      sum(CASE WHEN cs.n BETWEEN 2 AND 5 THEN cp.n ELSE 0 END)
      FROM ca JOIN cp USING(credit) JOIN cs USING(credit) GROUP BY ca.artist;
      CREATE TEMP TABLE cy(credit INTEGER,year INTEGER,n INTEGER NOT NULL,PRIMARY KEY(credit,year)) WITHOUT ROWID;
      INSERT INTO cy SELECT r.credit_id,y.year,count(*) FROM rec_year y
      JOIN base.disc_recording r ON r.id=y.recording
      WHERE r.is_video=0 AND trim(r.title)<>'' GROUP BY r.credit_id,y.year;
      CREATE TEMP TABLE ay(artist INTEGER,year INTEGER,n INTEGER NOT NULL,PRIMARY KEY(artist,year)) WITHOUT ROWID;
      INSERT INTO ay SELECT ca.artist,cy.year,sum(cy.n)
      FROM ca JOIN cy USING(credit) GROUP BY ca.artist,cy.year;
      CREATE TEMP TABLE ad(artist INTEGER,decade INTEGER,n INTEGER NOT NULL,PRIMARY KEY(artist,decade)) WITHOUT ROWID;
      INSERT INTO ad SELECT artist,year/10*10,sum(n) FROM ay GROUP BY artist,year/10;
      CREATE TEMP TABLE pair(artist INTEGER,neighbor INTEGER,PRIMARY KEY(artist,neighbor)) WITHOUT ROWID;
      INSERT INTO pair SELECT DISTINCT a.artist,b.artist FROM cs
      JOIN ca a ON a.credit=cs.credit JOIN ca b ON b.credit=cs.credit
      WHERE cs.n BETWEEN 2 AND 5 AND a.artist<>b.artist;
      CREATE TEMP TABLE ar(artist INTEGER PRIMARY KEY,neighbors INTEGER NOT NULL,solo_candidates INTEGER NOT NULL);
      INSERT INTO ar SELECT p.artist,count(*),sum(at.solo)
      FROM pair p JOIN at ON at.artist=p.neighbor WHERE at.solo>0 GROUP BY p.artist;
    """)
    count=lambda q:db.execute(q).fetchone()[0]
    total=count("SELECT count(*) FROM base.disc_artist")
    eligible=count("SELECT count(*) FROM at")
    pair_count=count("SELECT coalesce(sum(n),0) FROM at")
    require(pair_count==count("SELECT coalesce(sum(cp.n*cs.n),0) FROM cp JOIN cs USING(credit)"),"artist credit reconciliation")
    dates=count("SELECT coalesce(sum(n),0) FROM ay")
    require(dates==count("SELECT coalesce(sum(cy.n*cs.n),0) FROM cy JOIN cs USING(credit)") and dates==count("SELECT coalesce(sum(n),0) FROM ad"),"date membership reconciliation")
    require(count("SELECT count(*) FROM ay JOIN at USING(artist) WHERE ay.n>at.n")==0,"date bound")
    summary=dict(artists_total=total,artists_with_audio=eligible,artists_without_audio=total-eligible,
      direct_recording_artist_pairs=pair_count,dated_recording_artist_pairs=dates,
      artist_station_seed_eligible=eligible,artist_station_self_sufficient=count("SELECT count(*) FROM at WHERE n>=6"),
      artist_station_with_verified_related_pool=count("SELECT count(*) FROM at LEFT JOIN ar USING(artist) WHERE at.n+COALESCE(ar.solo_candidates,0)>=6"),
      artist_discovery_eligible=count("SELECT count(*) FROM ar WHERE solo_candidates>=6"),
      artist_station_20plus=count("SELECT count(*) FROM at WHERE n>=20"),artist_station_40plus=count("SELECT count(*) FROM at WHERE n>=40"),
      artist_panorama_eligible=count("SELECT count(*) FROM at WHERE n>=6"),
      artist_collaborations_eligible=count("SELECT count(*) FROM at WHERE collab>=6"),
      artist_year_playlists_eligible=count("SELECT count(*) FROM ay WHERE n>=6"),
      artist_decade_playlists_eligible=count("SELECT count(*) FROM ad WHERE n>=6"))
    # Explicitly distinguish a seed from a station with six or more directly
    # credited recordings. Related-mode and popularity need further proof.
    db.commit();db.execute("PRAGMA query_only=ON")
    print("ARIA_ARTIST_AUTHORIAL_COVERAGE",json.dumps(summary,sort_keys=True),flush=True)
    return summary

def recipe(kind,scope,n):
    return dict(id=stable_id("aria_editorial_playlist",kind,scope),recipe=kind,scope=scope,eligible_recordings=n,
        member_policy="select_from_verified_artist_credit",ready_for_runtime=False)

def profiles(db,generation,observed,extras=()):
    from aria_artist_collections import compile_artist
    extras=iter(extras)
    extra=next(extras,None)
    years=iter(itertools.groupby(db.execute("SELECT artist,year,n FROM ay WHERE n>=6 ORDER BY artist,year"),lambda r:r["artist"]))
    decades=iter(itertools.groupby(db.execute("SELECT artist,decade,n FROM ad WHERE n>=6 ORDER BY artist,decade"),lambda r:r["artist"]))
    y=next(years,None);d=next(decades,None)
    for row in db.execute("SELECT a.id,a.mbid,a.name,t.n,t.solo,t.collab,COALESCE(ar.neighbors,0) neighbors,COALESCE(ar.solo_candidates,0) related FROM at t JOIN base.disc_artist a ON a.id=t.artist LEFT JOIN ar ON ar.artist=t.artist ORDER BY a.id"):
        artist=row["id"];uid=str(UUID(bytes=row["mbid"]));scope=f"entity/musicbrainz_artist/{uid}/artist_recordings"
        require(y is None or y[0]>=artist,"orphan year profile");require(d is None or d[0]>=artist,"orphan decade profile")
        yr=[];dec=[]
        if y is not None and y[0]==artist:
            yr=[dict(year=r["year"],**recipe("artist_year",scope+":year:"+str(r["year"]),r["n"])) for r in y[1]];y=next(years,None)
        if d is not None and d[0]==artist:
            dec=[dict(decade=r["decade"],**recipe("artist_decade",scope+":decade:"+str(r["decade"]),r["n"])) for r in d[1]];d=next(decades,None)
        station=dict(id=stable_id("aria_station_recipe","artist",scope),recipe="artist",scope=scope,
            seed_route=scope,eligible_recordings=row["n"],self_sufficient=row["n"]>=MIN,verified_related_solo_pool=row["related"],
            verified_pool_sufficient=row["n"]+row["related"]>=MIN,
            queue_policy=dict(seed="exact_artist_credit",availability="resolve_at_use",buffer=20,repeat_same_recording=False,
              related_policy="requires_exact_collaboration_or_verified_similarity",seed_artist_cooldown_exempt=True))
        panorama=recipe("artist_panorama",scope,row["n"]) if row["n"]>=MIN else None
        collaboration=recipe("artist_collaborations",scope,row["collab"]) if row["collab"]>=MIN else None
        discovery=recipe("artist_discovery",scope,row["related"]) if row["related"]>=MIN else None
        if discovery:discovery["member_policy"]="solo_recordings_of_exact_small_credit_collaborators_excluding_seed_artist"
        profile=dict(identity=identity("musicbrainz_artist",uid),title=row["name"],generation=generation,policy=POLICY,
            evidence="exact_direct_nonvideo_artist_credit",source_route=scope,recordings=row["n"],solo_recordings=row["solo"],
            small_credit_collaboration_recordings=row["collab"],station=station,panorama=panorama,collaborations=collaboration,
            discovery=discovery,related_artist_count=row["neighbors"],related_solo_candidates=row["related"],years=yr,decades=dec,year_policy="earliest_known_ordinary_group_year",popularity_policy="not_inferred_from_count")
        if extra is not None and extra[0]==artist:
            definitions=[]
            for kind,pid,members in compile_artist(uid,scope,extra[1]):
                definition=recipe(kind,scope,len(members))
                definition["member_policy"]="verified_artist_recipe_v1"
                definitions.append(definition)
                observed[kind]+=1
                observed["extended_routes"]+=1
                yield f"entity/aria_editorial_playlist/{pid}/members",members
            if definitions:profile["collections"]=definitions
            extra=next(extras,None)
        observed["artists"]+=1;observed["years"]+=len(yr);observed["decades"]+=len(dec)
        observed["stations_self_sufficient"]+=int(station["self_sufficient"]);observed["panoramas"]+=int(panorama is not None);observed["collaborations"]+=int(collaboration is not None);observed["discoveries"]+=int(discovery is not None);observed["stations_verified_pool"]+=int(station["verified_pool_sufficient"])
        yield f"entity/musicbrainz_artist/{uid}/aria_authorial_profile",[profile]
    require(extra is None and y is None and d is None,"unconsumed date profiles")

def global_collections(db,generation):
    sql="""
    WITH pool AS (
    SELECT r.id recording,r.mbid,r.title,c.name credit,r.credit_id,r.duration_ms,y.year,
       ((r.id*1103515245+12345)%2147483647) rank
    FROM rec_year y JOIN base.disc_recording r ON r.id=y.recording
    JOIN base.disc_credit c ON c.id=r.credit_id
    WHERE r.is_video=0 AND trim(r.title)<>'' AND trim(c.name)<>''
    ),credit_order AS (
    SELECT *,row_number() OVER(PARTITION BY year,credit_id ORDER BY rank,recording) cr FROM pool
    ),chosen AS (
    SELECT *,row_number() OVER(PARTITION BY year ORDER BY cr,rank,recording) rn FROM credit_order WHERE cr<=3
    )
    SELECT * FROM chosen WHERE rn<=40 ORDER BY year,rn
    """
    grouped=collections.defaultdict(list)
    for r in db.execute(sql):
        grouped[r["year"]].append(dict(identity=identity("musicbrainz_recording",str(UUID(bytes=r["mbid"]))),title=r["title"],credit=r["credit"],
            credit_id=r["credit_id"],duration_ms=r["duration_ms"],evidence="exact_ordinary_release_group_year",
            original_year=r["year"],year_evidence="earliest_known_ordinary_group_year"))
    desc=[];members={}
    for kind,buckets in [("global_year",sorted(grouped.items())),("global_decade",decade_members(grouped))]:
        for y,rows in buckets:
            suffix="year" if kind=="global_year" else "decade"
            title=f"Música em {y}" if suffix=="year" else f"Anos {y}"
            pair=playlist(kind,f"catalog/recordings:{suffix}:{y}",title,rows,generation)
            if pair:
                info,items=pair;desc.append(info);members[info["member_route"]]=items
    return desc,members

def save_recording_years(db,path,generation):
    # Reusable exact year evidence, so future membership projection need not
    # download and compute the entire release-format snapshot again.
    db.execute("PRAGMA query_only=OFF")
    db.execute("ATTACH DATABASE ? AS datebank",(str(path),))
    db.executescript("""
    CREATE TABLE datebank.recording_year(recording INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,year INTEGER NOT NULL);
    INSERT INTO datebank.recording_year SELECT r.id,r.mbid,y.year FROM rec_year y
    JOIN base.disc_recording r ON r.id=y.recording WHERE r.is_video=0;
    CREATE TABLE datebank.info(generation TEXT NOT NULL,policy TEXT NOT NULL);
    """)
    db.execute("INSERT INTO datebank.info VALUES(?,?)",(generation,"earliest_known_ordinary_group_year"))
    n=db.execute("SELECT count(*) FROM datebank.recording_year").fetchone()[0]
    db.commit();db.execute("DETACH DATABASE datebank");db.execute("PRAGMA query_only=ON")
    return n

def main():
    ap=argparse.ArgumentParser();ap.add_argument("--output",type=Path,required=True);ap.add_argument("--reference",type=Path,required=True)
    ap.add_argument("--extended",action="store_true")
    ap.add_argument("--popularity",type=Path)
    ap.add_argument("--artist-facts",type=Path)
    a=ap.parse_args()
    require(a.extended or not (a.popularity or a.artist_facts),"extended projection required")
    a.output.mkdir(parents=True,exist_ok=False);here=a.reference;NEEDED["artist_authorial"]=("base",)
    fmt=read(here/"aria_index_editorial_format_pins.json")
    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as td:
        stage=Path(td);db,m,fsha=selected(stage,"artist_authorial",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            require(fmt["snapshot"]==m["components"]["editions"]["edition_snapshot"] and fmt["core_sha256"]==m["components"]["editions"]["core_sha256"],"format lineage")
            db.execute("PRAGMA temp_store=FILE")
            attach_formats(db,stage,fmt);years=prepare_years(db,keep_formats=a.extended);coverage=prepare_profiles(db)
            observed=collections.Counter()
            from aria_artist_collections import evidence_stream
            extras=evidence_stream(db,m["generation"],read(a.popularity) if a.popularity else None,
                                   read(a.artist_facts) if a.artist_facts else None) if a.extended else ()
            profile_root=build(a.output/"artist-profiles",m["generation"],profiles(db,m["generation"],observed,extras),
                dict(family="entities",policy=POLICY,full_proof_sha256=fsha,scope="artist_recipe_eligibility_not_playback"))
            require(profile_root["route_count"]-observed["extended_routes"]==observed["artists"]==coverage["artists_with_audio"] and observed["years"]==coverage["artist_year_playlists_eligible"] and observed["decades"]==coverage["artist_decade_playlists_eligible"] and observed["stations_self_sufficient"]==coverage["artist_station_self_sufficient"] and observed["panoramas"]==coverage["artist_panorama_eligible"] and observed["collaborations"]==coverage["artist_collaborations_eligible"] and observed["discoveries"]==coverage["artist_discovery_eligible"] and observed["stations_verified_pool"]==coverage["artist_station_with_verified_related_pool"],"profile count reconciliation")
            # Probe a deterministic spread by exact MBID, not artist name.
            profile_probes=0
            for r in db.execute("SELECT a.mbid,t.n FROM at t JOIN base.disc_artist a ON a.id=t.artist WHERE a.id%997=0 ORDER BY a.id"):
                uid=str(UUID(bytes=r["mbid"]));p=get_page(a.output/"artist-profiles",profile_root,f"entity/musicbrainz_artist/{uid}/aria_authorial_profile")
                require(p["total"]==1 and p["rows"][0]["recordings"]==r["n"] and p["rows"][0]["identity"]["id"]==uid,"profile probe");profile_probes+=1
            require(profile_probes>0,"no probe")
            desc,members=global_collections(db,m["generation"])
            roots={}
            for family,routes in {"catalog":{"catalog/aria_global_editorial_playlists":desc},"entities":members}.items():
                dest=a.output/("global-"+family);root=build(dest,m["generation"],routes.items(),dict(family=family,scope="global_authorial_unsigned",full_proof_sha256=fsha))
                for route,rows in routes.items():
                    require(get_page(dest,root,route)["rows"]==rows[:50],"global first page")
                    n=(len(rows)-1)//50;require(get_page(dest,root,route,dict(generation=m["generation"],route=route,page=n))["rows"]==rows[n*50:],"global tail page")
                roots[family]=dict(routes=root["route_count"],sha256=sha((dest/"catalog-root-v2.json").read_bytes()))
            date_n=save_recording_years(db,a.output/"recording-year.sqlite",m["generation"])
            summary=dict(scope="unsigned_artist_profile_and_global_collection_candidate",generation=m["generation"],full_proof=fsha,
                year_evidence=years,coverage=coverage,profile_rows=observed,profile_route_probes=profile_probes,
                profile_root_sha256=sha((a.output/"artist-profiles/catalog-root-v2.json").read_bytes()),
                global_playlists=dict(collections.Counter(x["recipe"] for x in desc)),global_members=sum(map(len,members.values())),
                global_roots=roots,recording_year_rows=date_n,artist_profiles_not_materialized_playlists=True)
            (a.output/"artist-authorial-proof.json").write_bytes(enc(summary)+b"\n")
            print("ARIA_ARTIST_AUTHORIAL_COMPLETE",json.dumps(summary,sort_keys=True),flush=True)
        finally:db.close()
if __name__=="__main__":main()
