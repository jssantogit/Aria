#!/usr/bin/env python3
"""Stream all nonempty entity sections using bounded source-ID ranges.
Source IDs are traversal keys only; wire subjects are exact source UUIDs.
"""
import argparse,collections,itertools,json,tempfile,sqlite3,os
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_entity_query import SECTIONS,encode_entity_row,page_entity
from aria_index_static_projection import selected,NEEDED
from aria_index_static_v2 import build,get_page,PAGE,IndexTree,write_route,PACK_LIMIT,FANOUT
from aria_index_paged_catalog import PackWriter
from aria_index_paged_catalog import enc,sha

NEEDED["entities"]=("base","editions","aliases","plan")
BLOCK=2000
SUBJECTS={
 "artist_recordings":("base.disc_artist","a"),
 "artist_release_groups":("base.disc_artist","a"),
 "group_editions":("editions.edition_group_identity","g"),
 "edition_tracks":("editions.edition","e"),
 "recording_aliases":("base.disc_recording","r"),
 "recording_edition_titles":("base.disc_recording","r"),
 "recording_isrcs":("base.disc_recording","r"),
}
# Each partition occupies a disjoint lexicographic namespace span. It
# can be retried independently, and its pack refs remain valid in the
# merged root. Pack name ranges are reserved without limiting data rows.
PARTS={
 "artist":("artist_recordings","artist_release_groups"),
 "recording":("recording_aliases","recording_edition_titles","recording_isrcs"),
 "release":("group_editions","edition_tracks"),
}
PACK_START={part:i*1000 for i,part in enumerate(PARTS)}
# Independent counts do not depend on the exported row encoder or its joins
# to labels, representative hints, durations, or source UUID crosswalks.
COUNTS={
 "artist_recordings":"""SELECT COUNT(*) FROM (
 SELECT DISTINCT ca.artist,r.id FROM base.disc_credit_artist ca JOIN base.disc_recording r ON r.credit_id=ca.credit
 WHERE ca.artist BETWEEN ? AND ? AND r.is_video=0)""",
 "artist_release_groups":"""SELECT COUNT(*) FROM (
 SELECT DISTINCT ca.artist,g.id FROM base.disc_credit_artist ca JOIN base.disc_group g ON g.credit_id=ca.credit
 WHERE ca.artist BETWEEN ? AND ?)""",
 "group_editions":"SELECT COUNT(*) FROM editions.edition WHERE release_group BETWEEN ? AND ?",
 "edition_tracks":"SELECT COUNT(*) FROM editions.edition_track WHERE edition BETWEEN ? AND ?",
 "recording_aliases":"SELECT COUNT(*) FROM aliases.mb_explicit_alias INDEXED BY mb_explicit_alias_entity WHERE kind='recording' AND entity_id BETWEEN ? AND ?",
 "recording_edition_titles":"SELECT COUNT(*) FROM aliases.mb_recording_edition_title WHERE recording BETWEEN ? AND ?",
 "recording_isrcs":"SELECT COUNT(*) FROM base.disc_isrc WHERE recording BETWEEN ? AND ?",
}
def batch_sql(section):
    table,a=SUBJECTS[section]
    sql=SECTIONS[section][4]
    select="SELECT DISTINCT " if "SELECT DISTINCT " in sql else "SELECT "
    require(sql.count(select)==1 and sql.count(a+".mbid=?")==1 and sql.count(" LIMIT ?")==1,"query contract changed")
    sql=sql.replace(select,select+a+".id AS _subject_id,"+a+".mbid AS _subject_uuid,",1)
    sql=sql.replace(a+".mbid=?",a+".id BETWEEN ? AND ?",1)
    # The explicit alias PK (kind,alias_id) can otherwise cause SQLite to
    # revisit the whole recording alias table for each subject range.
    # Drive the sparse evidence table by the same bounded source IDs used
    # by the independent counts; CROSS JOIN fixes only the join order.
    if section=="recording_aliases":
        before="FROM base.disc_recording r JOIN aliases.mb_explicit_alias a ON a.entity_id=r.id AND a.kind='recording'"
        require(before in sql,"alias query contract")
        sql=sql.replace(before,"FROM evidence a CROSS JOIN base.disc_recording r ON r.id=a.entity_id",1)
        sql=sql.replace("WHERE r.id BETWEEN ? AND ? AND ","WHERE ",1)
        sql="WITH evidence AS MATERIALIZED (SELECT * FROM aliases.mb_explicit_alias INDEXED BY mb_explicit_alias_entity WHERE kind='recording' AND entity_id BETWEEN ? AND ?) "+sql
    elif section=="recording_edition_titles":
        before="FROM base.disc_recording r JOIN aliases.mb_recording_edition_title a ON a.recording=r.id"
        require(before in sql,"edition title query contract")
        sql=sql.replace(before,"FROM evidence a CROSS JOIN base.disc_recording r ON r.id=a.recording",1)
        sql=sql.replace("WHERE r.id BETWEEN ? AND ? AND ","WHERE ",1)
        sql="WITH evidence AS MATERIALIZED (SELECT * FROM aliases.mb_recording_edition_title WHERE recording BETWEEN ? AND ?) "+sql
    elif section=="recording_isrcs":
        before="FROM base.disc_recording r JOIN base.disc_isrc i ON i.recording=r.id"
        require(before in sql,"ISRC query contract")
        sql=sql.replace(before,"FROM evidence i CROSS JOIN base.disc_recording r ON r.id=i.recording",1)
        sql=sql.replace("WHERE r.id BETWEEN ? AND ? AND ","WHERE ",1)
        sql="WITH evidence AS MATERIALIZED (SELECT * FROM base.disc_isrc WHERE recording BETWEEN ? AND ?) "+sql
    sql=sql.replace(" ORDER BY "," ORDER BY "+a+".id,",1).replace(" LIMIT ?","",1)
    return sql

def stream(db,m,totals,route_counts,samples,block=BLOCK,sample_stride=2048,sections=None):
    for sec in (sections or tuple(SUBJECTS)):
        table,a=SUBJECTS[sec]
        kind,_,_,initial,_=SECTIONS[sec]
        lo,hi=db.execute("SELECT MIN(id),MAX(id) FROM "+table).fetchone()
        if lo is None:continue
        require(lo>0 and block>0,"source range")
        sql=batch_sql(sec)
        for start in range(lo,hi+1,block):
            end=start+block-1
            independent=db.execute(COUNTS[sec],(start,end)).fetchone()[0];got=0
            for (_,raw),rs in itertools.groupby(db.execute(sql,(start,end,*initial)),lambda r:(r["_subject_id"],r["_subject_uuid"])):
                uid=str(UUID(bytes=raw));route="entity/"+kind+"/"+uid+"/"+sec
                route_counts[sec]+=1;sample=route_counts[sec]==1 or route_counts[sec]%sample_stride==0
                def rows():
                    nonlocal got
                    n=0;first=None;last=None;chunk=[]
                    for r in rs:
                        d=dict(r);d.pop("_subject_id");d.pop("_subject_uuid")
                        x=encode_entity_row(m,uid,sec,d);n+=1;got+=1
                        if sample:
                            chunk.append(x)
                            if len(chunk)==PAGE:
                                last=sha(enc(chunk));first=first or last;chunk=[]
                        yield x
                    if sample:
                        if chunk:last=sha(enc(chunk));first=first or last
                        samples[route]=(n,first,last,kind,uid,sec)
                yield route,rows()
            require(got==independent,"independent entity section count "+sec+" "+str(start)+": "+str(got)+" != "+str(independent))
            totals[sec]+=got
        print("ARIA_STATIC_ENTITY_SECTION "+json.dumps(dict(section=sec,rows=totals[sec],routes=route_counts[sec])),flush=True)

def build_part(output,generation,route_rows,metadata,pack_start):
    writer=PackWriter(output,limit=PACK_LIMIT);writer.num=pack_start
    count=0
    with tempfile.TemporaryDirectory(dir=output.parent) as td:
        with sqlite3.connect(Path(td)/"routes.sqlite") as db:
            db.execute("CREATE TABLE route(key TEXT PRIMARY KEY,ref TEXT) WITHOUT ROWID")
            for route,rows in route_rows:
                ref=write_route(writer,generation,route,rows)
                if ref is not None:
                    db.execute("INSERT INTO route VALUES(?,?)",(route,json.dumps(ref,separators=(",",":"))));count+=1
            directory=IndexTree(writer,generation,"routes")
            for route,ref in db.execute("SELECT key,ref FROM route ORDER BY key"):directory.add(route,json.loads(ref))
            span=directory.finish()
    writer.close()
    require(writer.num<=pack_start+1000 and len(writer.assets)<=995,"part pack allocation")
    root=dict(schema=2,scope="github_static_typed_catalog_candidate_not_production",generation=generation,page_size=PAGE,route_count=count,
              routes_by_family={"entity":count},directory=span,assets=writer.assets,provenance=metadata)
    require(len(enc(root))<=4*1024*1024,"part root size")
    (output/"catalog-root-v2.json").write_bytes(enc(root))
    return root

def project_entities(db,m,fsha,output,block=BLOCK,sample_stride=2048,part=None):
    sections=PARTS[part] if part is not None else tuple(SUBJECTS)
    totals=collections.Counter({k:0 for k in sections});route_counts=collections.Counter({k:0 for k in sections});samples={}
    metadata=dict(family="entities",source_generation=m["generation"],full_proof_sha256=fsha,components={k:m["components"][k] for k in NEEDED["entities"]},sections=list(sections),route_pattern="entity/<namespace>/<source-uuid>/<section>")
    rows=stream(db,m,totals,route_counts,samples,block,sample_stride,sections)
    if part is None:root=build(output,m["generation"],rows,metadata)
    else:
        metadata["part"]=part
        root=build_part(output,m["generation"],rows,metadata,PACK_START[part])
    require(root["route_count"]==sum(route_counts.values()),"entity route count")
    for route,(n,first,last,kind,uid,sec) in samples.items():
        a=get_page(output,root,route);b=get_page(output,root,route,dict(generation=m["generation"],route=route,page=(n-1)//PAGE))
        require(a["total"]==b["total"]==n and b["next"] is None and sha(enc(a["rows"]))==first and sha(enc(b["rows"]))==last,"static entity readback")
        direct=page_entity(db,m,dict(namespace=kind,id=uid),sec,PAGE)
        require(direct["rows"]==a["rows"],"entity query parity")
    for name,a in root["assets"].items():require((output/name).stat().st_size==a["size"] and digest(output/name)==a["sha256"],"pack digest")
    proof=dict(scope="complete_static_projection_reconciled_not_published",generation=m["generation"],family="entities",full_proof_sha256=fsha,root_sha256=digest(output/"catalog-root-v2.json"),section_totals=dict(totals),route_counts_by_section=dict(route_counts),total_rows=sum(totals.values()),independent_counts_equal=True,first_and_last_verified=len(samples),packs=len(root["assets"]),bytes=sum(a["size"] for a in root["assets"].values()))
    if part is not None:proof["part"]=part
    (output/"projection-proof.json").write_text(json.dumps(proof,sort_keys=True)+"\n")
    print(("ARIA_STATIC_ENTITY_PART " if part else "ARIA_STATIC_REAL ")+json.dumps(proof,sort_keys=True),flush=True)
    return proof

def merge_parts(parts,output):
    """Join already verified, disjoint entity route trees, not row payloads.
    Re-read every part's pack digest and boundary route in the final root.
    All seven sections must be present exactly once before signing."""
    require(set(parts)==set(PARTS),"missing entity partition")
    roots=[];assets={};totals={};route_counts={};spans=[];samples=[];verified=0
    generation=fsha=components=None
    lineage={}
    for part,sections in PARTS.items():
        p=parts[part];raw=p/"catalog-root-v2.json";root=read(raw);proof=read(p/"projection-proof.json")
        prov=root["provenance"]
        require(root["schema"]==2 and root["page_size"]==PAGE and root["scope"]=="github_static_typed_catalog_candidate_not_production" and prov["family"]=="entities" and prov["part"]==part and tuple(prov["sections"])==sections,"part root contract")
        require(proof["scope"]=="complete_static_projection_reconciled_not_published" and proof["family"]=="entities" and proof["part"]==part and proof["generation"]==root["generation"]==prov["source_generation"] and proof["root_sha256"]==digest(raw) and proof["full_proof_sha256"]==prov["full_proof_sha256"] and proof["independent_counts_equal"] is True,"part proof")
        if generation is None:generation,fsha,components=root["generation"],proof["full_proof_sha256"],prov["components"]
        require((generation,fsha,components)==(root["generation"],proof["full_proof_sha256"],prov["components"]),"mixed partition lineage")
        require(set(proof["section_totals"])==set(sections)==set(proof["route_counts_by_section"]) and all(type(v)==int and v>=0 for v in (*proof["section_totals"].values(),*proof["route_counts_by_section"].values())),"part sections")
        require(sum(proof["section_totals"].values())==proof["total_rows"] and sum(proof["route_counts_by_section"].values())==root["route_count"] and proof["first_and_last_verified"]>0,"part counts")
        require(proof["packs"]==len(root["assets"]) and proof["bytes"]==sum(a["size"] for a in root["assets"].values()),"part asset totals")
        require(set(x.name for x in p.iterdir())==set(root["assets"])|{"catalog-root-v2.json","projection-proof.json"},"part file inventory")
        for name,a in root["assets"].items():
            require(name.startswith("catalog-pack-") and name.endswith(".bin") and len(name)==22 and PACK_START[part]<=int(name[13:18])<PACK_START[part]+1000 and name not in assets,"part pack namespace")
            require((p/name).stat().st_size==a["size"] and digest(p/name)==a["sha256"],"part pack digest")
            assets[name]=a
        span=root["directory"];require(span is not None,"empty partition")
        namespaces={SECTIONS[sec][0] for sec in sections}
        for endpoint in (span["first"],span["last"]):
            require(endpoint.split("/")[1] in namespaces,"wrong namespace span")
            page=get_page(p,root,endpoint);require(page["total"]>0,"part boundary route")
            tail=(page["total"]-1)//PAGE
            last=get_page(p,root,endpoint,dict(generation=generation,route=endpoint,page=tail))
            samples.append((endpoint,tail,page,last))
        require(not spans or spans[-1]["last"]<span["first"],"overlapping partition routes")
        spans.append(span);roots.append((p,root));totals.update(proof["section_totals"]);route_counts.update(proof["route_counts_by_section"])
        verified+=proof["first_and_last_verified"]
        lineage[part]=dict(root_sha256=proof["root_sha256"],proof_sha256=digest(p/"projection-proof.json"),total_rows=proof["total_rows"])
    require(set(totals)==set(SUBJECTS),"missing section")
    writer=PackWriter(output,limit=PACK_LIMIT);writer.num=90000
    directory=dict(first=spans[0]["first"],last=spans[-1]["last"],ref=writer.add(dict(kind="index",tree="routes",generation=generation,children=spans)))
    writer.close()
    for p,root in roots:
        for name in root["assets"]:os.replace(p/name,output/name)
    assets.update(writer.assets)
    merged=dict(schema=2,scope="github_static_typed_catalog_candidate_not_production",generation=generation,page_size=PAGE,route_count=sum(route_counts.values()),routes_by_family={"entity":sum(route_counts.values())},directory=directory,assets=assets,
                provenance=dict(family="entities",source_generation=generation,full_proof_sha256=fsha,components=components,sections=list(SUBJECTS),route_pattern="entity/<namespace>/<source-uuid>/<section>",partitions=lineage))
    require(len(assets)<=995 and len(enc(merged))<=4*1024*1024,"merged asset/root limit")
    for endpoint,tail,first,last in samples:
        require(get_page(output,merged,endpoint)==first and get_page(output,merged,endpoint,dict(generation=generation,route=endpoint,page=tail))==last,"merged boundary parity")
    (output/"catalog-root-v2.json").write_bytes(enc(merged))
    proof=dict(scope="complete_static_projection_reconciled_not_published",generation=generation,family="entities",full_proof_sha256=fsha,root_sha256=digest(output/"catalog-root-v2.json"),section_totals=totals,route_counts_by_section=route_counts,total_rows=sum(totals.values()),independent_counts_equal=True,first_and_last_verified=verified,packs=len(assets),bytes=sum(a["size"] for a in assets.values()),partitions=lineage,merged_boundary_checks=len(samples))
    (output/"projection-proof.json").write_text(json.dumps(proof,sort_keys=True)+"\n")
    print("ARIA_STATIC_REAL "+json.dumps(proof,sort_keys=True),flush=True)
    return proof

def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path);p.add_argument("--output",type=Path,required=True)
    p.add_argument("--part",choices=PARTS);p.add_argument("--merge",type=Path);a=p.parse_args()
    if a.merge:
        require(a.part is None and a.work is None,"merge options")
        merge_parts({name:a.merge/("aria-static-v2-entities-part-"+name) for name in PARTS},a.output);return
    require(a.work is not None,"work required");a.work.mkdir(parents=True,exist_ok=True)
    here=Path(__file__).parent
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        db,m,fsha=selected(Path(td),"entities",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:project_entities(db,m,fsha,a.output,part=a.part)
        finally:db.close()
if __name__=="__main__":main()
