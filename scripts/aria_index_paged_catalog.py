#!/usr/bin/env python3
"""Offline candidate projection into authenticated range-addressable catalog pages.
The signed root will commit to directory descriptors, which commit to page-block
and payload descriptors. No playback authority, no per-route truncation."""
import argparse,collections,gzip,hashlib,itertools,json,sqlite3
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
PAGE=50
BLOCK=128
PACK_LIMIT=32*1024*1024
RAW_LIMIT=512*1024
def enc(o):return json.dumps(o,ensure_ascii=False,sort_keys=True,separators=(",",":")).encode()
def sha(b):return hashlib.sha256(b).hexdigest()
def uid(b):return str(UUID(bytes=b))
def bucket(route):
    scope,identity,kind=route.split(":")
    require(scope in {"genre","artist","group"} and str(UUID(identity))==identity and kind in {"tracks","artists","albums","singles_eps","other_releases","group_recordings"},"route identity")
    return scope+"/"+identity[:2]
class PackWriter:
    def __init__(self,root,limit=PACK_LIMIT):
        self.root=root;root.mkdir(parents=True,exist_ok=False);self.limit=limit;self.f=None;self.assets={};self.num=0
    def close(self):
        if self.f:
            name=self.name;size=self.f.tell();self.f.close();self.assets[name]={"size":size,"sha256":self.h.hexdigest()};self.f=None
    def add(self,value):
        plain=enc(value)
        require(0<len(plain)<=RAW_LIMIT,"catalog block raw bound")
        data=gzip.compress(plain,compresslevel=6,mtime=0)
        require(0<len(data)<=self.limit,"catalog block pack bound")
        if not self.f or self.f.tell()+len(data)>self.limit:
            self.close();self.name=f"catalog-pack-{self.num:05d}.bin";self.num+=1;self.f=(self.root/self.name).open("wb");self.h=hashlib.sha256()
        off=self.f.tell();self.f.write(data);self.h.update(data)
        return {"asset":self.name,"offset":off,"length":len(data),"raw_length":len(plain),"sha256":sha(data)}
def write_route(writer,generation,route,rows):
    descriptors=[];blocks=[];total=0;page_no=0;page=[]
    def flush():
        nonlocal page_no,page
        d=writer.add({"schema":1,"generation":generation,"route":route,"page":page_no,"rows":page})
        descriptors.append(d);page_no+=1;page=[]
        if len(descriptors)==BLOCK:flush_block()
    def flush_block():
        nonlocal descriptors
        if descriptors:
            first=page_no-len(descriptors)
            blocks.append({"first_page":first,"count":len(descriptors),"ref":writer.add({"generation":generation,"route":route,"first_page":first,"pages":descriptors})})
            descriptors=[]
    for row in rows:
        require(isinstance(row,dict) and row.get("id"),"row identity")
        page.append(row);total+=1
        if len(page)==PAGE:flush()
    if page:flush()
    flush_block()
    if total==0:return None
    return {"route":route,"rows":total,"pages":page_no,"ref":writer.add({"generation":generation,"route":route,"total":total,"page_size":PAGE,"page_count":page_no,"blocks":blocks})}
def build_pages(output,generation,sources,metadata):
    writer=PackWriter(output);dirs=collections.defaultdict(list);totals=collections.Counter();routes=set()
    for rows in sources:
        for route,group in itertools.groupby(rows,key=lambda r:r[0]):
            require(route not in routes,"route order or duplicate")
            routes.add(route)
            ref=write_route(writer,generation,route,(r[1] for r in group))
            if ref:
                dirs[bucket(route)].append(ref);totals[route.split(":")[0]+"/"+route.split(":")[2]]+=ref["rows"]
    directory={}
    for name,entries in sorted(dirs.items()):
        entries.sort(key=lambda e:e["route"]);ranges=[]
        for i in range(0,len(entries),256):
            block=entries[i:i+256]
            ranges.append({"first":block[0]["route"],"last":block[-1]["route"],"ref":writer.add({"generation":generation,"bucket":name,"routes":block})})
        directory[name]=ranges
    writer.close()
    root={"schema":1,"scope":"paged_catalog_offline_candidate_not_production","generation":generation,"page_size":PAGE,"counts":dict(totals),"route_count":sum(map(len,dirs.values())),"directory":directory,"assets":writer.assets,"provenance":metadata}
    (output/"catalog-root.json").write_bytes(enc(root))
    return root
def load_ref(path,root,ref):
    name=ref["asset"]
    require(name in root["assets"] and name.startswith("catalog-pack-") and name.endswith(".bin"),"unknown asset")
    offset,length,raw=ref["offset"],ref["length"],ref["raw_length"]
    require(type(offset)==type(length)==type(raw)==int and 0<=offset and 0<length<=PACK_LIMIT and offset+length<=root["assets"][name]["size"] and 0<raw<=RAW_LIMIT,"range bounds")
    with (path/name).open("rb") as f:f.seek(offset);payload=f.read(length)
    require(len(payload)==length and sha(payload)==ref["sha256"],"page hash")
    # Bound decompression to the authenticated declared raw size.
    import io
    with gzip.GzipFile(fileobj=io.BytesIO(payload)) as z: output=z.read(raw+1)
    require(len(output)==raw,"page length")
    return json.loads(output)
def resolve_route(path,root,route):
    for span in root["directory"].get(bucket(route),[]):
        if span["first"]<=route<=span["last"]:
            d=load_ref(path,root,span["ref"])
            require(d["generation"]==root["generation"] and d["bucket"]==bucket(route),"directory identity")
            for x in d["routes"]:
                if x["route"]==route:
                    h=load_ref(path,root,x["ref"]);require(h["generation"]==root["generation"] and h["route"]==route and h["total"]==x["rows"] and h["page_count"]==x["pages"],"route identity")
                    return h
    return None
def get_page(path,root,route,cursor=None):
    if cursor is None:n=0
    else:
        require(cursor["generation"]==root["generation"] and cursor["route"]==route and type(cursor["page"])==int,"stale or foreign cursor")
        n=cursor["page"]
    h=resolve_route(path,root,route)
    if h is None:return {"rows":[],"next":None,"total":0}
    require(0<=n<h["page_count"],"cursor bounds")
    header=next(x for x in h["blocks"] if x["first_page"]<=n<x["first_page"]+x["count"])
    block=load_ref(path,root,header["ref"])
    require(block["generation"]==root["generation"] and block["route"]==route and block["first_page"]==header["first_page"] and len(block["pages"])==header["count"],"page directory identity")
    p=load_ref(path,root,block["pages"][n-header["first_page"]])
    require(p["generation"]==root["generation"] and p["route"]==route and p["page"]==n,"page identity")
    require(len(p["rows"])==min(PAGE,h["total"]-n*PAGE),"page row count")
    return {"rows":p["rows"],"next":{"generation":root["generation"],"route":route,"page":n+1} if n+1<h["page_count"] else None,"total":h["total"]}
def verify(path,root):
    count=collections.Counter();route_count=0
    for name,asset in root["assets"].items():
        require((path/name).stat().st_size==asset["size"] and digest(path/name)==asset["sha256"],"pack integrity")
    for bk,spans in root["directory"].items():
        for span in spans:
            d=load_ref(path,root,span["ref"])
            require(d["generation"]==root["generation"] and d["bucket"]==bk,"directory generation")
            for entry in d["routes"]:
                route=entry["route"];route_count+=1;require(bucket(route)==bk,"directory bucket")
                h=load_ref(path,root,entry["ref"]);require(h["generation"]==root["generation"] and h["route"]==route and h["total"]==entry["rows"] and h["page_count"]==entry["pages"],"route header")
                seen=set();number=0
                for hdr in h["blocks"]:
                    block=load_ref(path,root,hdr["ref"])
                    require(block["generation"]==root["generation"] and block["route"]==route and block["first_page"]==number==hdr["first_page"] and len(block["pages"])==hdr["count"],"block header")
                    for ref in block["pages"]:
                        p=load_ref(path,root,ref)
                        require(p["generation"]==root["generation"] and p["route"]==route and p["page"]==number and len(p["rows"])==min(PAGE,h["total"]-number*PAGE),"page accounting")
                        for row in p["rows"]:
                            require(row["id"] not in seen,"duplicate route identity");seen.add(row["id"])
                        number+=1
                require(len(seen)==entry["rows"] and number==entry["pages"],"route accounting")
                count[route.split(":")[0]+"/"+route.split(":")[2]]+=len(seen)
    require(dict(count)==root["counts"] and route_count==root["route_count"],"root accounting")
def from_db(db,output,generation,metadata):
    def tracks():
        for g,r,title,credit,duration,v,signed,lead in db.execute("""SELECT g.mbid,r.mbid,r.title,c.name,r.duration_ms,f.votes,s.recording IS NOT NULL,a.mbid
            FROM full_recording_genre f JOIN full_genre g ON g.id=f.genre JOIN full_recording r ON r.id=f.recording JOIN full_credit c ON c.id=r.credit_id
            LEFT JOIN signed_recording_genre s ON s.genre=g.mbid AND s.recording=r.mbid
            LEFT JOIN full_credit_artist ca ON ca.credit=r.credit_id AND ca.position=0 LEFT JOIN full_artist a ON a.id=ca.artist
            ORDER BY f.genre,f.votes DESC,r.id"""):
            yield "genre:"+uid(g)+":tracks",dict(id=uid(r),title=title,credit=credit,duration_ms=duration,lead_artist=uid(lead) if lead else None,votes=v,evidence="signed_baseline" if signed else "joint_snapshot_candidate")
    def groups():
        for g,r,title,credit,kind,year,month,day,v,role in db.execute("""SELECT g.mbid,a.mbid,a.title,c.name,a.primary_type,a.first_year,a.first_month,a.first_day,t.votes,
            CASE lower(a.primary_type) WHEN 'album' THEN 'albums' WHEN 'single' THEN 'singles_eps' WHEN 'ep' THEN 'singles_eps' ELSE 'other_releases' END AS role
            FROM full_group_genre t JOIN full_genre g ON g.id=t.genre JOIN full_group a ON a.id=t.release_group JOIN full_credit c ON c.id=a.credit_id
            ORDER BY t.genre,role,t.votes DESC,a.id"""):
            yield "genre:"+uid(g)+":"+role,dict(id=uid(r),title=title,credit=credit,primary_type=kind,first_year=year,first_month=month,first_day=day,votes=v,evidence="direct_release_group_tag")
    def artists():
        for g,r,name,support,sample,agreement,classification,signed in db.execute("""SELECT i.genre_mbid,i.artist_mbid,a.name,i.support,i.classified_recordings,i.agreement_bp,i.classification,i.signed_support
            FROM inf.inferred_artist_genre i JOIN full_artist a ON a.id=i.artist_id AND a.mbid=i.artist_mbid
            ORDER BY i.genre_id,i.classification,i.support DESC,i.agreement_bp DESC,i.artist_id"""):
            yield "genre:"+uid(g)+":artists",dict(id=uid(r),title=name,support=support,classified_recordings=sample,agreement_bp=agreement,evidence=classification,signed_support=signed)
    def artist_tracks():
        for artist,r,title,credit,duration in db.execute("""SELECT s.mbid,r.mbid,r.title,c.name,r.duration_ms
            FROM disc_artist_recordings x JOIN disc_seed s ON s.id=x.artist JOIN disc_recording r ON r.id=x.recording JOIN disc_credit c ON c.id=r.credit_id
            ORDER BY x.artist,r.id"""):
            yield "artist:"+uid(artist)+":tracks",dict(id=uid(r),title=title,credit=credit,duration_ms=duration,evidence="direct_artist_credit")
    def artist_groups():
        for artist,r,title,credit,kind,year,month,day,role in db.execute("""SELECT s.mbid,g.mbid,g.title,c.name,t.name,g.first_year,g.first_month,g.first_day,
            CASE lower(t.name) WHEN 'album' THEN 'albums' WHEN 'single' THEN 'singles_eps' WHEN 'ep' THEN 'singles_eps' ELSE 'other_releases' END AS role
            FROM disc_artist_groups x JOIN disc_seed s ON s.id=x.artist JOIN disc_group g ON g.id=x.release_group JOIN disc_credit c ON c.id=g.credit_id LEFT JOIN disc_group_type t ON t.id=g.primary_type
            ORDER BY x.artist,role,g.id"""):
            yield "artist:"+uid(artist)+":"+role,dict(id=uid(r),title=title,credit=credit,primary_type=kind,first_year=year,first_month=month,first_day=day,evidence="direct_release_group_credit")
    def group_tracks():
        for group,r,title,credit,duration in db.execute("""SELECT g.mbid,r.mbid,r.title,c.name,r.duration_ms
            FROM disc_group_recording l JOIN disc_group g ON g.id=l.release_group JOIN disc_recording r ON r.id=l.recording JOIN disc_credit c ON c.id=r.credit_id
            ORDER BY l.release_group,l.recording"""):
            yield "group:"+uid(group)+":tracks",dict(id=uid(r),title=title,credit=credit,duration_ms=duration,evidence="official_edition_group_recording")
    sources=[tracks(),groups(),artists()]
    disc=db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='disc_seed'").fetchone()
    if disc:sources.extend([artist_tracks(),artist_groups(),group_tracks()])
    root=build_pages(output,generation,sources,metadata)
    require(root["counts"].get("genre/tracks",0)==db.execute("SELECT count(*) FROM full_recording_genre").fetchone()[0],"recordings omitted")
    require(sum(root["counts"].get("genre/"+k,0) for k in ("albums","singles_eps","other_releases"))==db.execute("SELECT count(*) FROM full_group_genre").fetchone()[0],"release groups omitted")
    require(root["counts"].get("genre/artists",0)==db.execute("SELECT count(*) FROM inf.inferred_artist_genre").fetchone()[0],"inferred artists omitted")
    if disc:
        require(root["counts"].get("artist/tracks",0)==db.execute("SELECT count(*) FROM disc_artist_recordings").fetchone()[0],"direct artist recordings omitted")
        require(sum(root["counts"].get("artist/"+k,0) for k in ("albums","singles_eps","other_releases"))==db.execute("SELECT count(*) FROM disc_artist_groups").fetchone()[0],"direct artist groups omitted")
        require(root["counts"].get("group/tracks",0)==db.execute("SELECT count(*) FROM disc_group_recording").fetchone()[0],"official group recordings omitted")
    verify(output,root)
    print("ARIA_PAGED_CATALOG",json.dumps({"counts":root["counts"],"route_count":root["route_count"],"pack_count":len(root["assets"]),"pack_bytes":sum(x["size"] for x in root["assets"].values()),"root_bytes":(output/"catalog-root.json").stat().st_size,"root_sha256":digest(output/"catalog-root.json")},sort_keys=True))
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","inference","inference-manifest","output"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.manifest);i=read(a.inference_manifest)
    require(m["scope"] in {"expanded_unified_offline_candidate_not_production","expanded_unified_discographies_offline_candidate_not_production"} and digest(a.database)==m["database_sha256"],"catalog input")
    require(i["scope"]=="artist_genre_inference_from_recording_evidence_not_recording_grants" and digest(a.inference)==i["database_sha256"] and i["source_database_sha256"] in {m["database_sha256"],m.get("expanded_sha256")} and i["snapshot"]==m["snapshot"],"inference provenance")
    metadata={"snapshot":m["snapshot"],"catalog_database_sha256":m["database_sha256"],"inference_sha256":i["database_sha256"],"attribution":m["attribution"],"limitations":["Metadata only; no playback, provider availability or genre inheritance","Predominant and secondary artist genres are inferred from recording evidence; recording and album tags remain independently classified","Group recordings are the union of non-data recordings from official editions, not a single edition track sequence"]}
    with sqlite3.connect(a.database.resolve().as_uri()+"?mode=ro&immutable=1",uri=True) as db:
        db.execute("ATTACH DATABASE ? AS inf",(a.inference.resolve().as_uri()+"?mode=ro&immutable=1",))
        from_db(db,a.output,m["database_sha256"],metadata)
if __name__=="__main__":main()
