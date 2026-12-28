#!/usr/bin/env python3
"""Sorted prefix buckets for exact names, title aliases, and UUID-to-catalog pointers.
A common title may span arbitrarily many pages. No title-only merge or genre grant.
"""
import argparse,collections,heapq,itertools,json,sqlite3,tempfile
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_restore import fetch,validate_lookup
from aria_index_static_projection import selected,NEEDED
from aria_index_static_v2 import build,get_page,PAGE
from aria_index_recording_aliases import title_key
from aria_index_title_lookup import artists_by_name,recordings_by_artist_title
NEEDED["lookup"]=("base","aliases","editions")
POSTINGS={
 "name":[("canonical","SELECT name_key,artist FROM search.artist_search WHERE name_key<>'' ORDER BY name_key,artist"),
         ("alias","SELECT title_key,entity_id FROM aliases.mb_explicit_alias WHERE kind='artist' AND title_key<>'' ORDER BY title_key,entity_id")],
 "title":[("canonical","SELECT title_key,recording FROM search.recording_search WHERE title_key<>'' ORDER BY title_key,recording"),
          ("alias","SELECT title_key,entity_id FROM aliases.mb_explicit_alias WHERE kind='recording' AND title_key<>'' ORDER BY title_key,entity_id"),
          ("edition","SELECT title_key,recording FROM aliases.mb_recording_edition_title WHERE title_key<>'' ORDER BY title_key,recording")],
}
POINTERS={
 "musicbrainz_recording":("base.disc_recording","CASE WHEN is_video=0 THEN 'recordings' ELSE 'videos' END","PARTITION BY is_video ORDER BY id"),
 "musicbrainz_artist":("base.disc_artist","'artists'","ORDER BY id"),
 "musicbrainz_release_group":("base.disc_group","'release_groups'","ORDER BY id"),
 "musicbrainz_release":("editions.edition","'official_editions'","ORDER BY id"),
}
def bucket(key):
    require(type(key)==str and bool(key),"empty lookup key")
    return key.encode("utf-8")[:2].hex()
def route_for(kind,key):return "lookup/"+kind+"/"+bucket(key)
def tagged(db,sql,flag,counts):
    for key,ident in db.execute(sql):
        counts[flag]+=1;yield (key,ident,flag)
def merged(db,kind,counts):
    inputs=[tagged(db,sql,flag,counts) for flag,sql in POSTINGS[kind]]
    for (key,ident),rows in itertools.groupby(heapq.merge(*inputs),lambda x:x[:2]):
        yield key,ident,sorted({x[2] for x in rows})
def batches(source,n=500):
    while group:=list(itertools.islice(source,n)):yield group
def posting_rows(db,kind,counts):
    for batch in batches(merged(db,kind,counts)):
        ids=list(dict.fromkeys(i for _,i,_ in batch));marks=",".join("?" for _ in ids)
        if kind=="name":
            data={r["id"]:dict(identity=dict(namespace="musicbrainz_artist",id=str(UUID(bytes=r["mbid"]))),name=r["name"]) for r in db.execute("SELECT id,mbid,name FROM base.disc_artist WHERE id IN ("+marks+")",ids)}
        else:
            raws=db.execute("SELECT r.id,r.mbid,r.title,r.duration_ms,r.is_video,r.credit_id,c.name AS credit FROM base.disc_recording r JOIN base.disc_credit c ON c.id=r.credit_id WHERE r.id IN ("+marks+")",ids).fetchall()
            credits=list(dict.fromkeys(r["credit_id"] for r in raws));cm=",".join("?" for _ in credits);artists=collections.defaultdict(list)
            for r in db.execute("SELECT DISTINCT ca.credit,a.mbid FROM base.disc_credit_artist ca JOIN base.disc_artist a ON a.id=ca.artist WHERE ca.credit IN ("+cm+") ORDER BY ca.credit,a.mbid",credits):
                artists[r["credit"]].append(str(UUID(bytes=r["mbid"])))
            data={r["id"]:dict(identity=dict(namespace="musicbrainz_recording",id=str(UUID(bytes=r["mbid"]))),title=r["title"],credit=r["credit"],duration_ms=r["duration_ms"],is_video=bool(r["is_video"]),credited_artist_ids=artists[r["credit_id"]]) for r in raws}
        require(len(data)==len(ids),"lookup source identity missing")
        for key,i,flags in batch:
            yield dict(data[i],key=key,source_id=i,evidence_flags=flags,evidence="normalized_lookup_candidate_not_identity_equivalence")
def pointer_rows(db,ns):
    table,section,order=POINTERS[ns]
    sql="SELECT mbid,section,ordinal FROM (SELECT mbid,"+section+" AS section,ROW_NUMBER() OVER ("+order+")-1 AS ordinal FROM "+table+") ORDER BY mbid"
    for raw,section,n in db.execute(sql):
        uid=str(UUID(bytes=raw));yield dict(key=uid,identity=dict(namespace=ns,id=uid),catalog_route="catalog/"+section,catalog_page=n//PAGE,catalog_row=n%PAGE,evidence="source_uuid_to_catalog_ordinal")
def sources(db,totals,inputs,samples):
    for kind,queries in POSTINGS.items():
        counts=collections.Counter()
        for route,rs in itertools.groupby(posting_rows(db,kind,counts),lambda r:route_for(kind,r["key"])):
            def rows():
                for r in rs:
                    totals[kind]+=1
                    if totals[kind]==1 or totals[kind]%100000==0:samples[(kind,r["key"])]=r["identity"]
                    yield r
            yield route,rows()
        for flag,sql in queries:
            # Count independent input rows (including each distinct source assertion).
            n=db.execute("SELECT COUNT(*) FROM ("+sql.split(" ORDER BY ")[0]+")").fetchone()[0]
            require(counts[flag]==n,"lookup source accounting "+kind+"/"+flag)
            inputs[kind+"/"+flag]=n
    for ns,(table,_,_) in POINTERS.items():
        for route,rs in itertools.groupby(pointer_rows(db,ns),lambda r:route_for(ns,r["key"])):
            def rows():
                for r in rs:
                    totals[ns]+=1
                    if totals[ns]==1 or totals[ns]%100000==0:samples[(ns,r["key"])]=r["identity"]
                    yield r
            yield route,rows()
        require(totals[ns]==db.execute("SELECT COUNT(*) FROM "+table).fetchone()[0],"UUID pointer coverage "+ns)

def exact_rows(path,root,kind,key,read_block=None):
    def fetch(route,cursor=None):
        return get_page(path,root,route,cursor,read_block) if read_block else get_page(path,root,route,cursor)
    route=route_for(kind,key);first=fetch(route)
    if not first["rows"]:return
    def page(n):return first if n==0 else fetch(route,dict(generation=root["generation"],route=route,page=n))
    lo=0;hi=(first["total"]+PAGE-1)//PAGE
    while lo<hi:
        mid=(lo+hi)//2
        if page(mid)["rows"][-1]["key"]<key:lo=mid+1
        else:hi=mid
    for n in range(lo,(first["total"]+PAGE-1)//PAGE):
        p=page(n)
        for r in p["rows"]:
            if r["key"]>key:return
            if r["key"]==key:yield r
        if p["rows"][-1]["key"]>key:return

def title_candidates(path,root,aid,name,title):
    akey=title_key(name);q=title_key(title);require(bool(q),"empty normalized query")
    keys=[q];variant=q
    for _ in range(2):
        if not akey or not variant.startswith(akey+" "):break
        variant=variant[len(akey)+1:];keys.append(variant)
    if akey and not q.startswith(akey+" "):keys.append(akey+" "+q)
    candidates={}
    for key in dict.fromkeys(keys):
        for r in exact_rows(path,root,"title",key):
            if r["is_video"] or aid not in r["credited_artist_ids"]:continue
            i=r["identity"]["id"];x=candidates.setdefault(i,dict(r,evidence_flags=[],matched_original_normalized_title=False))
            x["evidence_flags"]=sorted(set(x["evidence_flags"])|set(r["evidence_flags"]))
            x["matched_original_normalized_title"]|=key==q
    return sorted(candidates.values(),key=lambda r:r["source_id"])

def project_lookup(db,m,fsha,lookup_receipt,output,real=False):
    totals=collections.Counter();inputs={};samples={}
    meta=dict(family="lookup",source_generation=m["generation"],full_proof_sha256=fsha,components={k:m["components"][k] for k in NEEDED["lookup"]},lookup_receipt=lookup_receipt,key_order="UTF-8 unsigned lexical",bucket="first two UTF-8 bytes hex",pointer_contract="ordinal in corresponding catalog route of same generation")
    root=build(output,m["generation"],sources(db,totals,inputs,samples),meta)
    for (kind,key),identity in samples.items():
        require(any(r["identity"]==identity for r in exact_rows(output,root,kind,key)),"exact static lookup readback")
    checked=0
    if real:
        aid="49204a7a-ed85-407a-828f-6fd46f1d8126"
        for title in ("Get Up","NewJeans NewJeans Get Up"):
            expected=recordings_by_artist_title(db,m,aid,title)["rows"]
            got=title_candidates(output,root,aid,"NewJeans",title)
            require([r["identity"] for r in got]==[r["identity"] for r in expected] and len(got)==2,"real exact artist/title parity")
            checked+=1
    for name,a in root["assets"].items():require((output/name).stat().st_size==a["size"] and digest(output/name)==a["sha256"],"pack digest")
    proof=dict(scope="complete_static_projection_reconciled_not_published",generation=m["generation"],family="lookup",full_proof_sha256=fsha,root_sha256=digest(output/"catalog-root-v2.json"),section_totals=dict(totals),input_assertions=inputs,total_rows=sum(totals.values()),independent_counts_equal=True,lookup_samples_verified=len(samples),artist_title_cases=checked,packs=len(root["assets"]),bytes=sum(a["size"] for a in root["assets"].values()))
    (output/"projection-proof.json").write_text(json.dumps(proof,sort_keys=True)+"\n");print("ARIA_STATIC_REAL "+json.dumps(proof,sort_keys=True),flush=True);return proof
def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args();a.work.mkdir(parents=True,exist_ok=True)
    here=Path(__file__).parent
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        stage=Path(td);pp=read(here/"aria_index_restore_proof_pins.json");db,m,fsha=selected(stage,"lookup",read(here/"aria_index_full_package_pins.json"),pp)
        try:
            l=fetch(pp["lookup"],stage,"title-lookup",{"title-lookup.sqlite","manifest.json","proof.json"})
            receipt=validate_lookup(l,stage/"full-receipt"/"full-proof.json",m,read(stage/"global-receipt"/"global-catalog-proof.json"))
            db.execute("ATTACH DATABASE ? AS search",((l/"title-lookup.sqlite").resolve().as_uri()+"?mode=ro&immutable=1",))
            db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-524288")
            project_lookup(db,m,fsha,receipt,a.output,real=True)
        finally:db.close()
if __name__=="__main__":main()
