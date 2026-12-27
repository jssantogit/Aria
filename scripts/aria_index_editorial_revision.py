#!/usr/bin/env python3
"""Reconcile an independently typed editorial genre projection with seq3.

Keep the original routes and counts, reorder artists/tracks without changing
their identities, and add new release routes from exact UUID and source types.
The format snapshot is separately authenticated; numeric IDs never cross it.
"""
import argparse,datetime as dt,itertools,json,sqlite3,tempfile,unicodedata
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_restore import download,extract_exact
from aria_index_static_projection import selected,project,sampled
from aria_index_genre_supplement_revision import attach_induction,attach_supplement,prepare,merged_rows,merged_expected,old_guards,extra_guard
from aria_index_query_bank import QUERIES,FORMS,routes,page
from aria_index_static_v2 import route_segment
from aria_index_editorial_order import ordered_rows,release_shelves,is_launch
from aria_index_home_history import prepare as prepare_home_history,independent_counts as home_history_counts,rows as home_history_rows,window_weeks,route as home_history_route

POLICY="aria_genre_editorial_v1"
NEW=("launches","editorial_albums","editorial_singles_eps","compilations","live","remixes","reissues")
GROUP_MAP={"albums":"editorial_albums","singles_eps":"editorial_singles_eps","compilations":"compilations","live":"live","remixes":"remixes"}
MASK={"compilation":1,"live":2,"remix":4}
DC_FORMS={"discogs_compilations":"compilation","discogs_live":"live","discogs_remixes":"remix","discogs_reissues":"reissue"}
DC_SCOPE="discogs_native_explicit_format_evidence_not_cross_source_identity"
DC_CSV_SHA="c2ddf507f57e4147445f6de864421260b61857b87509fe09998757309b1c8c11"

def attach_formats(db,stage,pins):
    archive=stage/"formats.zip";download(pins["artifact"],archive)
    folder=stage/"formats"
    extract_exact(archive,folder,{"release-format-evidence.sqlite","manifest.json","SHA256SUMS"});archive.unlink()
    path=folder/"release-format-evidence.sqlite";manifest=read(folder/"manifest.json")
    require(manifest["scope"]=="explicit_release_format_metadata_not_genre_assignments"
        and manifest["snapshot"]==pins["snapshot"] and manifest["core_sha256"]==pins["core_sha256"]
        and digest(path)==pins["database_sha256"]==manifest["database_sha256"]
        and digest(folder/"manifest.json")==pins["manifest_sha256"],"format evidence lineage")
    db.execute("ATTACH DATABASE ? AS formats",(path.resolve().as_uri()+"?mode=ro&immutable=1",))
    require(db.execute("SELECT count(*) FROM formats.group_identity").fetchone()[0]==manifest["counts"]["group_identities"],"format identity count")
    actual=dict(db.execute("SELECT t.label,count(*) FROM formats.group_type j JOIN formats.type t ON t.id=j.type_id GROUP BY t.label"))
    require(actual==manifest["counts"]["forms"],"format type evidence counts")
    return dict(snapshot=pins["snapshot"],core_sha256=pins["core_sha256"],artifact=pins["artifact"],
                database_sha256=pins["database_sha256"],manifest_sha256=pins["manifest_sha256"])

def prepare_formats(db,reissue_contract=None):
    prior=db.execute("PRAGMA query_only").fetchone()[0]
    db.execute("PRAGMA query_only=OFF")
    try:
        db.executescript("""
        CREATE TEMP TABLE editorial_form_mask(mbid BLOB PRIMARY KEY,mask INTEGER NOT NULL) WITHOUT ROWID;
        INSERT INTO editorial_form_mask
        SELECT g.mbid,coalesce(f.mask,0) FROM formats.group_identity g
          LEFT JOIN (SELECT group_mbid,
              MAX(CASE WHEN lower(type)='compilation' THEN 1 ELSE 0 END)
             +MAX(CASE WHEN lower(type)='live' THEN 2 ELSE 0 END)
             +MAX(CASE WHEN lower(type)='remix' THEN 4 ELSE 0 END) AS mask
              FROM formats.explicit_group_forms GROUP BY group_mbid) f ON f.group_mbid=g.mbid;
        CREATE TEMP TABLE editorial_reissue(group_mbid BLOB,edition_mbid BLOB,title TEXT NOT NULL,
              PRIMARY KEY(group_mbid,edition_mbid)) WITHOUT ROWID;
        """)
        # Direction must be pinned after the actual relationship vocabulary has
        # been checked. A remaster alone or a later date never proves a reissue.
        if reissue_contract is not None:
            name=reissue_contract["name"];forward=reissue_contract["forward"];reverse=reissue_contract["reverse"]
            target=reissue_contract["target"]
            require(name.casefold()=="reissue" and target in ("entity0","entity1") and forward and reverse
                and db.execute("SELECT count(*) FROM formats.relationship_type WHERE name=? AND forward_phrase=? AND reverse_phrase=?",(name,forward,reverse)).fetchone()[0]==1,"unverified reissue direction")
            db.execute(f"""INSERT OR IGNORE INTO editorial_reissue
                SELECT {target}_group_mbid,{target}_mbid,{target}_title FROM formats.typed_edition_relations
                WHERE name=? AND forward_phrase=? AND reverse_phrase=?
                  AND entity0_group_mbid=entity1_group_mbid AND lower(entity0_status)='official' AND lower(entity1_status)='official'
                  AND entity0_mbid<>entity1_mbid""",(name,forward,reverse))
        known=db.execute("SELECT count(*) FROM editorial_form_mask").fetchone()[0]
        require(known==db.execute("SELECT count(*) FROM formats.group_identity").fetchone()[0],
            "materialized exact group identity count")
        proof=dict(known_group_identities=known,
                   secondary_groups=db.execute("SELECT count(*) FROM editorial_form_mask WHERE mask>0").fetchone()[0],
                   reissue_editions=db.execute("SELECT count(*) FROM editorial_reissue").fetchone()[0],
                   reissue_contract=reissue_contract)
        db.commit()
        # The full signed revision attaches ten independent SQLite databases.
        # Keep the complete verified UUID universe (including known zero-mask
        # groups) and explicit edition evidence in connection-local tables,
        # then release the source slot before adding CAA/other compact hints.
        # Unknown UUIDs remain unknown, not implicitly ordinary albums.
        db.execute("DETACH DATABASE formats")
        return proof
    finally:db.execute("PRAGMA query_only="+("ON" if prior else "OFF"))

def group_form_lookup(db,rows):
    """One batched exact UUID lookup per 400 source rows, no numeric joins."""
    ids=[UUID(r["identity"]["id"]).bytes for r in rows]
    placeholders=",".join("?" for _ in ids)
    actual={bytes(i):int(mask) for i,mask in db.execute(
        f"SELECT mbid,mask FROM editorial_form_mask WHERE mbid IN ({placeholders})",ids)}
    reissues={}
    for g,e,title in db.execute(f"SELECT group_mbid,edition_mbid,title FROM editorial_reissue WHERE group_mbid IN ({placeholders})",ids):
        reissues.setdefault(bytes(g),[]).append((str(UUID(bytes=e)),title))
    return actual,reissues

def typed_rows(db,groups,as_of):
    it=iter(groups)
    while True:
        rows=list(itertools.islice(it,400))
        if not rows:return
        matched,reissues=group_form_lookup(db,rows)
        for r in rows:
            key=UUID(r["identity"]["id"]).bytes
            require(r["identity"]["namespace"]=="musicbrainz_release_group","release group identity")
            if is_launch(r,as_of):yield "launches",dict(r,editorial_form="launches")
            # Missing from newer format snapshot is not a negative type result.
            # Historical legacy routes retain such groups; do not relabel them.
            if key not in matched:continue
            mask=matched[key];labels=[label for label,bit in MASK.items() if mask&bit]
            for form in release_shelves(r.get("primary_type"),labels):
                route=GROUP_MAP[form]
                yield route,dict(r,editorial_form=route,secondary_types=labels,format_evidence="exact_release_group_uuid")
            for edition,title in reissues.get(key,[]):
                # Only the exact positively identified official edition is routed.
                e=dict(identity=dict(namespace="musicbrainz_release",id=edition),title=title,
                       group_mbid=r["identity"]["id"],credit=r.get("credit"),credit_context="release_group",
                       primary_type=r.get("primary_type"),evidence=r.get("evidence"),editorial_form="reissues",
                       format_evidence="explicit_official_reissue_relationship")
                yield "reissues",e

def membership_sql():
    return """SELECT b.route,b.release_group AS entity FROM bank.route_release_group b
        UNION ALL SELECT i.route,i.release_group FROM induction.induced_group i WHERE """+old_guards()["groups"]+"""
        UNION ALL SELECT s.route,s.entity FROM supp.supp_group s WHERE """+extra_guard("groups")

def editorial_expected(db,family,as_of,native_formats=False,home_history=False):
    # Independent aggregate query, not counting the streaming output.
    out=merged_expected(db,family)
    for item in routes(db):
        prefix="genre/"+route_segment(item["id"])+"/"
        for sec in NEW:out[prefix+sec]=0
    def recent(y,m,d):
        try:return int(as_of-dt.timedelta(days=180)<=dt.date(y,m,d)<=as_of)
        except (TypeError,ValueError):return 0
    db.create_function("aria_recent_exact",3,recent,deterministic=True)
    cte="WITH member AS ("+membership_sql()+") "
    sql=cte+"""SELECT x.route,
       SUM(aria_recent_exact(g.first_year,g.first_month,g.first_day)),
       SUM(CASE WHEN mask.mbid IS NOT NULL AND mask.mask=0 AND lower(t.name)='album' THEN 1 ELSE 0 END),
       SUM(CASE WHEN mask.mbid IS NOT NULL AND mask.mask=0 AND lower(t.name) IN ('single','ep') THEN 1 ELSE 0 END),
       SUM(CASE WHEN mask.mask&1 THEN 1 ELSE 0 END),
       SUM(CASE WHEN mask.mask&2 THEN 1 ELSE 0 END),
       SUM(CASE WHEN mask.mask&4 THEN 1 ELSE 0 END)
       FROM member x JOIN base.disc_group g ON g.id=x.entity
       LEFT JOIN base.disc_group_type t ON t.id=g.primary_type
       LEFT JOIN editorial_form_mask mask ON mask.mbid=g.mbid GROUP BY x.route"""
    for route,*counts in db.execute(sql):
        for sec,n in zip(NEW[:-1],counts):out["genre/"+route_segment(route)+"/"+sec]=n
    for route,n in db.execute(cte+"""SELECT x.route,count(*) FROM member x
        JOIN base.disc_group g ON g.id=x.entity JOIN editorial_reissue e ON e.group_mbid=g.mbid GROUP BY x.route"""):
        out["genre/"+route_segment(route)+"/reissues"]=n
    if native_formats:out=discogs_native_expected(db,out)
    if home_history:out.update(home_history_counts(db,as_of))
    return out

def attach_discogs_formats(db,stage,pin):
    archive=stage/"discogs-formats.zip";download(pin["artifact"],archive)
    folder=stage/"discogs-formats";extract_exact(archive,folder,{"discogs-formats.sqlite","manifest.json"});archive.unlink()
    path=folder/"discogs-formats.sqlite";manifest=read(folder/"manifest.json")
    require(manifest["scope"]==DC_SCOPE and manifest["csv_sha256"]==DC_CSV_SHA==pin["csv_sha256"]
        and manifest["csv_bytes"]==33024619121 and manifest["counts"]["release_rows"]==19658112
        and digest(path)==pin["database_sha256"]==manifest["database_sha256"]
        and digest(folder/"manifest.json")==pin["manifest_sha256"],"Discogs native format lineage")
    db.execute("ATTACH DATABASE ? AS dcformat",(path.resolve().as_uri()+"?mode=ro&immutable=1",))
    observed=dict(db.execute("SELECT form,count(*) FROM dcformat.release_format GROUP BY form"))
    require(observed==manifest["counts"]["forms"],"Discogs type counts")
    require(db.execute("""SELECT count(*) FROM dcformat.master_evidence f LEFT JOIN base.dc_release r ON r.id=f.release_id
        WHERE r.id IS NULL OR r.master_id IS NOT f.master_id OR r.main_release!=f.main_release""").fetchone()[0]==0,"Discogs source release/master mismatch")
    return dict(artifact=pin["artifact"],database_sha256=pin["database_sha256"],manifest_sha256=pin["manifest_sha256"],
                csv_sha256=DC_CSV_SHA,counts=manifest["counts"])

def discogs_native_typed_rows(db,m,route,section):
    form=DC_FORMS[section];queries=dict(QUERIES)
    template=queries["discogs_releases"]
    target="ORDER BY x.release_id LIMIT ?"
    require(template.count(target)==1,"native release query contract")
    queries["discogs_releases"]=template.replace(target,"AND EXISTS(SELECT 1 FROM dcformat.release_format f WHERE f.release_id=x.release_id AND f.form='"+form+"') "+target)
    cursor=None
    while True:
        result=page(db,m,route,"discogs_releases",100,cursor,queries=queries)
        for row in result["rows"]:
            require(row["identity"]["namespace"]=="discogs_release","native edition identity")
            yield dict(row,editorial_form=section,format_evidence="discogs_explicit_format_description")
        cursor=result["next"]
        if cursor is None:break

def discogs_native_expected(db,out):
    for item in routes(db):
        for sec in DC_FORMS:out["genre/"+route_segment(item["id"])+"/"+sec]=0
    mapping={v:k for k,v in DC_FORMS.items()}
    for route,form,n in db.execute("""SELECT x.route,f.form,count(*) FROM dcctx.dc_route_release x
        JOIN dcformat.release_format f ON f.release_id=x.release_id WHERE f.form IN ('compilation','live','remix','reissue')
        GROUP BY x.route,f.form"""):
        out["genre/"+route_segment(route)+"/"+mapping[form]]=n
    return out

def attach_artwork_hints(db,m,full_sha,stage,pin):
    archive=stage/"artwork-hints.zip";download(pin["artifact"],archive)
    folder=stage/"artwork-hints";extract_exact(archive,folder,{"artwork-hints.sqlite","manifest.json"});archive.unlink()
    path=folder/"artwork-hints.sqlite";manifest=read(folder/"manifest.json")
    require(manifest["scope"]=="compact_genre_artwork_identity_hints_not_provider_matches"
        and manifest["generation"]==m["generation"] and manifest["full_proof_sha256"]==full_sha
        and manifest["source_components"]=={k:m["components"][k] for k in ("base","plan")}
        and digest(path)==pin["database_sha256"]==manifest["database_sha256"]
        and digest(folder/"manifest.json")==pin["manifest_sha256"],"artwork hints lineage")
    db.execute("ATTACH DATABASE ? AS hints",(path.resolve().as_uri()+"?mode=ro&immutable=1",))
    for table,key in (("recording_hint","recording_hints"),("group_hint","group_hints")):
        require(db.execute("SELECT count(*) FROM hints."+table).fetchone()[0]==manifest["counts"][key],"artwork hint count")
    return dict(artifact=pin["artifact"],database_sha256=pin["database_sha256"],manifest_sha256=pin["manifest_sha256"],
                limits=manifest["limits"],counts=manifest["counts"])

def attach_recording_album_hints(db,m,full_sha,stage,pin):
    archive=stage/"recording-album-hints.zip";download(pin["artifact"],archive)
    folder=stage/"recording-album-hints";extract_exact(archive,folder,{"recording-album-hints.sqlite","manifest.json"});archive.unlink()
    path=folder/"recording-album-hints.sqlite";manifest=read(folder/"manifest.json")
    require(manifest["scope"]=="recording_official_edition_artwork_candidates_not_provider_matches"
        and manifest["policy"]=="unique_edition_gtin_exact_occurrence_same_credit_v1"
        and manifest["generation"]==m["generation"] and manifest["full_proof_sha256"]==full_sha
        and manifest["source_components"]=={k:m["components"][k] for k in ("base","plan")}
        and digest(path)==pin["database_sha256"]==manifest["database_sha256"]
        and digest(folder/"manifest.json")==pin["manifest_sha256"],"recording album hints lineage")
    db.execute("ATTACH DATABASE ? AS recalbum",(path.resolve().as_uri()+"?mode=ro&immutable=1",))
    for table,key in (("recording_album_hint","recordings"),("edition_hint","editions")):
        require(db.execute("SELECT count(*) FROM recalbum."+table).fetchone()[0]==manifest["counts"][key],"recording album hint count")
    return dict(artifact=pin["artifact"],database_sha256=pin["database_sha256"],manifest_sha256=pin["manifest_sha256"],
                policy=manifest["policy"],counts=manifest["counts"])

def attach_caa_front_hints(db,m,full_sha,stage,pin):
    archive=stage/"caa-hints.zip";download(pin["artifact"],archive)
    folder=stage/"caa-hints";extract_exact(archive,folder,{"caa-front-hints.sqlite","manifest.json"});archive.unlink()
    path=folder/"caa-front-hints.sqlite";manifest=read(folder/"manifest.json")
    edition=m["components"]["editions"]
    require(manifest["scope"]=="caa_front_typed_official_recording_edition_candidates_not_approved_or_images"
        and manifest["license"]=="CC BY-NC-SA 3.0"
        and manifest["snapshot"]==edition["edition_snapshot"] and manifest["core_sha256"]==edition["core_sha256"]
        and manifest["caa_dump_sha256"]==pin["caa_dump_sha256"]
        and manifest["generation"]==m["generation"] and manifest["full_proof_sha256"]==full_sha
        and manifest["source_components"]=={"editions":edition}
        and digest(path)==pin["database_sha256"]==manifest["database_sha256"]
        and digest(folder/"manifest.json")==pin["manifest_sha256"],"CAA hint lineage")
    db.execute("ATTACH DATABASE ? AS caahints",(path.resolve().as_uri()+"?mode=ro&immutable=1",))
    for table,key in (("recording_hint","recording_hints"),("edition_hint","edition_hints")):
        require(db.execute("SELECT count(*) FROM caahints."+table).fetchone()[0]==manifest["counts"][key],"CAA hint count")
    return dict(artifact=pin["artifact"],database_sha256=pin["database_sha256"],manifest_sha256=pin["manifest_sha256"],
                caa_dump_sha256=pin["caa_dump_sha256"],license=manifest["license"],attribution=manifest["attribution"],counts=manifest["counts"])

def hint_credit(value):
    return " ".join(unicodedata.normalize("NFKC",str(value or "")).casefold().split())

def annotate_artwork_hints(db,rows,stats,recording_album_hints=False,caa_front_hints=False):
    # The numeric hints come from the same authenticated base/plan lineage.
    # Every outward subject is mapped from the exact UUID in the base. No artist,
    # release group or edition may inherit another entity's identity.
    it=iter(rows)
    while True:
        batch=list(itertools.islice(it,200))
        if not batch:return
        rec_ids={UUID(r["identity"]["id"]).bytes for r in batch if r["identity"]["namespace"]=="musicbrainz_recording"}
        group_ids={UUID(r["identity"]["id"] if r["identity"]["namespace"]=="musicbrainz_release_group" else r["group_mbid"]).bytes
                   for r in batch if r["identity"]["namespace"]=="musicbrainz_release_group" or
                    (r["identity"]["namespace"]=="musicbrainz_release" and r.get("group_mbid"))}
        track_hints={};group_hints={};track_albums={};track_caa={}
        if rec_ids:
            args=tuple(sorted(rec_ids))
            for mbid,isrc in db.execute("SELECT b.mbid,h.isrc FROM base.disc_recording b JOIN hints.recording_hint h ON h.recording=b.id WHERE b.mbid IN ("+",".join("?" for _ in args)+") ORDER BY b.mbid,h.isrc",args):
                track_hints.setdefault(bytes(mbid),[]).append(isrc)
            if recording_album_hints:
                for mbid,gtin,edition,title,credit in db.execute("""SELECT b.mbid,e.gtin,e.edition_mbid,e.title,c.name
                    FROM base.disc_recording b JOIN recalbum.recording_album_hint h ON h.recording=b.id
                    JOIN recalbum.edition_hint e ON e.edition=h.edition
                    JOIN base.disc_credit c ON c.id=e.credit_id AND c.id=b.credit_id
                    WHERE b.is_video=0 AND b.mbid IN ("""+",".join("?" for _ in args)+") ORDER BY b.mbid",args):
                    if title and credit and len(title)<=512 and len(credit)<=512:
                        track_albums[bytes(mbid)]=dict(recording_id=str(UUID(bytes=mbid)),edition_id=str(UUID(bytes=edition)),
                            gtin=gtin,title=title,credit=credit,evidence="official_track_in_unique_gtin_edition_same_credit")
            if caa_front_hints:
                for mbid,edition,credit in db.execute("""SELECT h.recording_mbid,e.edition_mbid,e.credit
                    FROM caahints.recording_hint h JOIN caahints.edition_hint e ON e.edition_id=h.edition_id
                    WHERE h.recording_mbid IN ("""+",".join("?" for _ in args)+") ORDER BY h.recording_mbid",args):
                    if credit and len(credit)<=512:
                        track_caa[bytes(mbid)]=dict(recording_id=str(UUID(bytes=mbid)),edition_id=str(UUID(bytes=edition)),
                            credit=credit,evidence="official_recording_occurrence_caa_front_type_candidate")
        if group_ids:
            args=tuple(sorted(group_ids))
            for mbid,gtin,edition,title,credit,barcode in db.execute("""SELECT b.mbid,h.gtin,h.edition_mbid,h.title,c.name,h.barcode_raw
                FROM base.disc_group b JOIN hints.group_hint h ON h.release_group=b.id
                JOIN base.disc_credit c ON c.id=h.credit_id WHERE b.mbid IN ("""+",".join("?" for _ in args)+") ORDER BY b.mbid,h.gtin",args):
                if title and credit and len(title)<=512 and len(credit)<=512:
                    group_hints.setdefault(bytes(mbid),[]).append(dict(gtin=gtin,edition_id=str(UUID(bytes=edition)),title=title,credit=credit,barcode=barcode))
        for r in batch:
            ns=r["identity"]["namespace"];uid=r["identity"]["id"];key=UUID(uid).bytes
            hint=dict(scope="source_identity_hint_v1",namespace=ns,id=uid)
            stats["examined"]=stats.get("examined",0)+1
            if ns=="musicbrainz_recording" and key in track_hints:hint["isrcs"]=track_hints[key]
            elif ns=="musicbrainz_release_group" and key in group_hints:hint["editions"]=group_hints[key]
            elif ns=="musicbrainz_release" and r.get("group_mbid"):
                exact=[e for e in group_hints.get(UUID(r["group_mbid"]).bytes,[]) if e["edition_id"]==uid]
                if exact:hint["editions"]=exact
            if ns=="musicbrainz_recording" and key in track_albums:
                hint["recording_album"]=track_albums[key]
                stats["recording_album"]=stats.get("recording_album",0)+1
            if ns=="musicbrainz_recording" and key in track_caa and hint_credit(r.get("credit"))==hint_credit(track_caa[key]["credit"]):
                hint["recording_caa"]=track_caa[key]
                stats["recording_caa"]=stats.get("recording_caa",0)+1
            if "isrcs" in hint or "editions" in hint or "recording_album" in hint or "recording_caa" in hint:
                stats["hinted"]=stats.get("hinted",0)+1
                yield dict(r,artwork_identity_hint=hint)
            else:yield r

def sample_iter(rows,route,samples):
    it=iter(rows)
    def fetch(_):
        part=list(itertools.islice(it,100));return dict(rows=part,next=True if len(part)==100 else None)
    return sampled(fetch,route,samples)

def editorial_sources(db,m,family,samples,work,as_of,hint_counts=None,native_formats=False,recording_album_hints=False,home_history=False,caa_front_hints=False):
    require(family=="genre","genre only")
    for item in routes(db):
        rid=item["id"];prefix="genre/"+route_segment(rid)+"/"
        # Route-local disk spool for new forms. Each group is typed once,
        # not repeatedly scanned for each editorial section.
        with tempfile.TemporaryDirectory(dir=work) as td,sqlite3.connect(Path(td)/"forms.sqlite") as spool:
            spool.executescript("PRAGMA journal_mode=OFF;PRAGMA synchronous=OFF;CREATE TABLE form(kind TEXT,id TEXT,payload TEXT,PRIMARY KEY(kind,id)) WITHOUT ROWID;")
            def groups():
                for sec in FORMS:yield from merged_rows(db,m,rid,sec)
            spool.executemany("INSERT INTO form VALUES(?,?,?)",((kind,row["identity"]["id"],json.dumps(row,ensure_ascii=False,separators=(",",":"))) for kind,row in typed_rows(db,groups(),as_of)))
            spool.commit()
            for sec in QUERIES:
                rows=merged_rows(db,m,rid,sec)
                if sec in ("artists","tracks"):rows=ordered_rows(rows,work)
                if hint_counts is not None and sec in ("tracks","related_releases","related_artists"):
                    rows=annotate_artwork_hints(db,rows,hint_counts.setdefault(sec,{}),recording_album_hints,caa_front_hints)
                yield prefix+sec,sample_iter(rows,prefix+sec,samples)
            for sec in NEW:
                rows=(json.loads(x[0]) for x in spool.execute("SELECT payload FROM form WHERE kind=? ORDER BY id",(sec,)))
                rows=ordered_rows(rows,work,launch=sec=="launches",as_of=as_of)
                if hint_counts is not None:rows=annotate_artwork_hints(db,rows,hint_counts.setdefault(sec,{}),recording_album_hints,caa_front_hints)
                yield prefix+sec,sample_iter(rows,prefix+sec,samples)
            if native_formats:
                for sec in DC_FORMS:yield prefix+sec,sample_iter(discogs_native_typed_rows(db,m,rid,sec),prefix+sec,samples)
            print("ARIA_EDITORIAL_ROUTE "+json.dumps({"route":rid,"counts":{sec:samples[prefix+sec]["count"] for sec in NEW+tuple(DC_FORMS if native_formats else ())}},sort_keys=True),flush=True)

    if home_history:
        for week in window_weeks(as_of):
            route=home_history_route(week);rows=home_history_rows(db,week)
            if hint_counts is not None:rows=annotate_artwork_hints(db,rows,hint_counts.setdefault('home_anniversary',{}),recording_album_hints)
            yield route,sample_iter(rows,route,samples)

def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True)
    p.add_argument("--format-pins",type=Path,required=True);p.add_argument("--as-of",required=True);a=p.parse_args()
    here=Path(__file__).parent;as_of=dt.date.fromisoformat(a.as_of);a.work.mkdir(parents=True,exist_ok=True)
    pins=read(a.format_pins)
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        stage=Path(td);db,m,full_sha=selected(stage,"genre",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            receipt=attach_induction(db,m,full_sha,stage);receipt.update(attach_supplement(db,m,full_sha,stage,read(here/"aria_index_genre_supplement_pins.json")))
            require(pins["snapshot"]==m["components"]["editions"]["edition_snapshot"] and
                    pins["core_sha256"]==m["components"]["editions"]["core_sha256"],"format/official-editions source snapshot")
            receipt["merge_counts"]=prepare(db);receipt["format_evidence"]=attach_formats(db,stage,pins)
            receipt["typed_policy"]=prepare_formats(db,pins.get("reissue_contract"))
            receipt["editorial_policy"]=POLICY;receipt["editorial_as_of"]=a.as_of
            native_formats=bool(pins.get("discogs_formats"))
            if native_formats:receipt["discogs_formats"]=attach_discogs_formats(db,stage,pins["discogs_formats"]);receipt["discogs_format_policy"]="discogs_native_explicit_v1"
            hint_counts=None
            if pins.get("artwork_hints"):
                receipt["artwork_hints"]=attach_artwork_hints(db,m,full_sha,stage,pins["artwork_hints"])
                hint_counts={};receipt["artwork_hint_counts"]=hint_counts
            recording_album_hints=bool(pins.get("recording_album_hints"))
            if recording_album_hints:
                require(hint_counts is not None,"recording album hints require base artwork hints")
                receipt["recording_album_hints"]=attach_recording_album_hints(db,m,full_sha,stage,pins["recording_album_hints"])
            caa_front_hints=bool(pins.get("caa_front_hints"))
            if caa_front_hints:
                require(hint_counts is not None,"CAA hints require base artwork hints")
                receipt["caa_front_hints"]=attach_caa_front_hints(db,m,full_sha,stage,pins["caa_front_hints"])
            home_history=pins.get("home_history") is True
            if home_history:receipt["home_history"]=prepare_home_history(db,as_of)
            print("ARIA_EDITORIAL_REVISION "+json.dumps(receipt,sort_keys=True),flush=True)
            project(db,m,full_sha,"genre",a.output,
                expected_fn=lambda db,family:editorial_expected(db,family,as_of,native_formats,home_history),
                sources_fn=lambda db,m,family,samples:editorial_sources(db,m,family,samples,stage,as_of,hint_counts,native_formats,recording_album_hints,home_history,caa_front_hints),revision=receipt)
        finally:db.close()
if __name__=="__main__":main()
