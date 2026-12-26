#!/usr/bin/env python3
"""Stream all nonempty entity sections using bounded source-ID ranges.
Source IDs are traversal keys only; wire subjects are exact source UUIDs.
"""
import argparse,collections,itertools,json,tempfile
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_entity_query import SECTIONS,encode_entity_row,page_entity
from aria_index_static_projection import selected,NEEDED
from aria_index_static_v2 import build,get_page,PAGE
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
 "recording_aliases":"SELECT COUNT(*) FROM aliases.mb_explicit_alias WHERE kind='recording' AND entity_id BETWEEN ? AND ?",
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
    sql=sql.replace(" ORDER BY "," ORDER BY "+a+".id,",1).replace(" LIMIT ?","",1)
    return sql

def stream(db,m,totals,route_counts,samples,block=BLOCK,sample_stride=2048):
    for sec,(table,a) in SUBJECTS.items():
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

def project_entities(db,m,fsha,output,block=BLOCK,sample_stride=2048):
    totals=collections.Counter();route_counts=collections.Counter();samples={}
    metadata=dict(family="entities",source_generation=m["generation"],full_proof_sha256=fsha,components={k:m["components"][k] for k in NEEDED["entities"]},sections=list(SUBJECTS),route_pattern="entity/<namespace>/<source-uuid>/<section>")
    root=build(output,m["generation"],stream(db,m,totals,route_counts,samples,block,sample_stride),metadata)
    require(root["route_count"]==sum(route_counts.values()),"entity route count")
    for route,(n,first,last,kind,uid,sec) in samples.items():
        a=get_page(output,root,route);b=get_page(output,root,route,dict(generation=m["generation"],route=route,page=(n-1)//PAGE))
        require(a["total"]==b["total"]==n and b["next"] is None and sha(enc(a["rows"]))==first and sha(enc(b["rows"]))==last,"static entity readback")
        direct=page_entity(db,m,dict(namespace=kind,id=uid),sec,PAGE)
        require(direct["rows"]==a["rows"],"entity query parity")
    for name,a in root["assets"].items():require((output/name).stat().st_size==a["size"] and digest(output/name)==a["sha256"],"pack digest")
    proof=dict(scope="complete_static_projection_reconciled_not_published",generation=m["generation"],family="entities",full_proof_sha256=fsha,root_sha256=digest(output/"catalog-root-v2.json"),section_totals=dict(totals),route_counts_by_section=dict(route_counts),total_rows=sum(totals.values()),independent_counts_equal=True,first_and_last_verified=len(samples),packs=len(root["assets"]),bytes=sum(a["size"] for a in root["assets"].values()))
    (output/"projection-proof.json").write_text(json.dumps(proof,sort_keys=True)+"\n")
    print("ARIA_STATIC_REAL "+json.dumps(proof,sort_keys=True),flush=True)
    return proof

def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args();a.work.mkdir(parents=True,exist_ok=True)
    here=Path(__file__).parent
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        db,m,fsha=selected(Path(td),"entities",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:project_entities(db,m,fsha,a.output)
        finally:db.close()
if __name__=="__main__":main()
