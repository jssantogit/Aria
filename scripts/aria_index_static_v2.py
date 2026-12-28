#!/usr/bin/env python3
"""Schema 2: bounded hierarchical authenticated range pages for GitHub Releases.
No runtime SQL server, no all-catalog download, no total route/page cap.
Root signature and read-only GitHub asset transport are separate publication gates.
"""
import argparse,base64,collections,json,re,tempfile,sqlite3
from pathlib import Path
from aria_source_index import require
from aria_index_paged_catalog import PackWriter,enc,load_ref
from aria_index_query_bank import start,page,routes
from aria_index_global_catalog_query import page_catalog,SECTIONS

PAGE=50
FANOUT=64
PACK_LIMIT=1_000_000_000
MAX_DEPTH=16
GEN=re.compile(r"[0-9a-f]{64}\Z")
ROUTE=re.compile(r"[A-Za-z0-9_./:-]{1,256}\Z")

def span(key,ref):return dict(first=key,last=key,ref=ref)

class IndexTree:
    """Streaming sorted tree builder; O(fanout * log(n)) descriptors in memory."""
    def __init__(self,writer,generation,kind,fanout=FANOUT):
        require(2<=fanout<=FANOUT,"fanout")
        self.writer=writer;self.gen=generation;self.kind=kind;self.fanout=fanout;self.levels=[];self.last=None;self.count=0
    def append(self,s,level=0):
        while len(self.levels)<=level:self.levels.append([])
        self.levels[level].append(s)
        if len(self.levels[level])==self.fanout:self.flush(level)
    def flush(self,level):
        items=self.levels[level];self.levels[level]=[]
        ref=self.writer.add(dict(kind="index",tree=self.kind,generation=self.gen,children=items))
        self.append(dict(first=items[0]["first"],last=items[-1]["last"],ref=ref),level+1)
    def add(self,key,ref):
        require(self.last is None or type(key)==type(self.last) and key>self.last,"unsorted/duplicate tree key")
        self.last=key;self.count+=1;self.append(span(key,ref))
    def finish(self):
        if not self.count:return None
        while True:
            active=[i for i,v in enumerate(self.levels) if v]
            require(active and len(self.levels)<=MAX_DEPTH,"tree depth")
            if len(active)==1 and len(self.levels[active[0]])==1:return self.levels[active[0]][0]
            self.flush(active[0])

def route_key(route):
    require(type(route)==str and ROUTE.fullmatch(route) is not None,"invalid route")
    return route

def write_route(writer,generation,route,rows,fanout=FANOUT):
    route_key(route);tree=IndexTree(writer,generation,"pages",fanout);total=0;n=0;chunk=[]
    def flush():
        nonlocal n,chunk
        ref=writer.add(dict(kind="page",generation=generation,route=route,page=n,rows=chunk))
        tree.add(n,ref);n+=1;chunk=[]
    for row in rows:
        require(type(row)==dict and type(row.get("identity"))==dict and bool(row["identity"].get("namespace")),"typed row identity")
        chunk.append(row);total+=1
        if len(chunk)==PAGE:flush()
    if chunk:flush()
    if not total:return None
    return writer.add(dict(kind="route",generation=generation,route=route,rows=total,page_size=PAGE,page_count=n,pages=tree.finish()))

def build(output,generation,route_rows,metadata,pack_limit=PACK_LIMIT,fanout=FANOUT,first_pack=0):
    require(type(generation)==str and GEN.fullmatch(generation) is not None,"invalid generation")
    require(type(first_pack)==int and 0<=first_pack<=99000,"pack numbering")
    writer=PackWriter(output,limit=pack_limit);writer.num=first_pack;counts=collections.Counter()
    # Route headers are spooled to disk rather than retained for millions of artists/editions.
    with tempfile.TemporaryDirectory(dir=output.parent) as td:
        with sqlite3.connect(Path(td)/"routes.sqlite") as db:
            db.execute("CREATE TABLE route(key TEXT PRIMARY KEY,ref TEXT) WITHOUT ROWID")
            for route,rows in route_rows:
                r=write_route(writer,generation,route,rows,fanout)
                if r is not None:
                    db.execute("INSERT INTO route VALUES(?,?)",(route,json.dumps(r,separators=(",",":"))));counts[route.split("/")[0]]+=1
            directory=IndexTree(writer,generation,"routes",fanout)
            for route,r in db.execute("SELECT key,ref FROM route ORDER BY key"):directory.add(route,json.loads(r))
            span_root=directory.finish()
    writer.close()
    root=dict(schema=2,scope="github_static_typed_catalog_candidate_not_production",generation=generation,page_size=PAGE,
              route_count=sum(counts.values()),routes_by_family=dict(counts),directory=span_root,assets=writer.assets,provenance=metadata)
    require(len(root["assets"])<=995,"release asset capacity; partition generation before publishing")
    require(len(enc(root))<=4*1024*1024,"root size")
    (output/"catalog-root-v2.json").write_bytes(enc(root))
    return root

def find(path,root,ref,key,tree,read_block=load_ref):
    # Each node descriptor commits to exact range, compressed bytes and raw length.
    if ref is None:return None
    kind=type(key)
    for _ in range(MAX_DEPTH):
        require(type(ref["first"])==type(ref["last"])==kind and ref["first"]<=ref["last"],"invalid tree span")
        if not ref["first"]<=key<=ref["last"]:return None
        node=read_block(path,root,ref["ref"])
        require(node["generation"]==root["generation"],"tree generation")
        if node["kind"]!="index":
            require(ref["first"]==ref["last"]==key,"leaf key range")
            return node
        require(node["tree"]==tree and isinstance(node["children"],list) and 1<=len(node["children"])<=FANOUT,"node kind/fanout")
        children=node["children"];prior=None
        for c in children:
            require(type(c["first"])==type(c["last"])==kind and c["first"]<=c["last"] and (prior is None or prior<c["first"]),"overlapping or invalid child span")
            prior=c["last"]
        require(children[0]["first"]==ref["first"] and children[-1]["last"]==ref["last"],"span coverage")
        ref=next((s for s in children if s["first"]<=key<=s["last"]),None)
        if ref is None:return None
    raise ValueError("tree depth")

def get_page(path,root,route,cursor=None,read_block=load_ref):
    require(root["schema"]==2 and root["scope"]=="github_static_typed_catalog_candidate_not_production","root scope")
    route_key(route)
    n=0
    if cursor is not None:
        require(type(cursor)==dict and cursor.get("generation")==root["generation"] and cursor.get("route")==route and type(cursor.get("page"))==int,"stale or foreign cursor")
        n=cursor["page"]
    h=find(path,root,root["directory"],route,"routes",read_block)
    if h is None:
        require(cursor is None,"cursor on absent route");return dict(rows=[],next=None,total=0)
    require(h["kind"]=="route" and h["route"]==route and h["page_size"]==PAGE and h["page_count"]==(h["rows"]+PAGE-1)//PAGE and 0<=n<h["page_count"],"route header or cursor")
    p=find(path,root,h["pages"],n,"pages",read_block)
    require(p is not None and p["kind"]=="page" and p["route"]==route and p["page"]==n,"page identity")
    require(len(p["rows"])==min(PAGE,h["rows"]-n*PAGE),"page row accounting")
    return dict(rows=p["rows"],total=h["rows"],next=dict(generation=root["generation"],route=route,page=n+1) if n+1<h["page_count"] else None)

def iterate(fn,counts,route):
    cursor=None;n=0
    while True:
        result=fn(cursor);rows=result["rows"]
        for row in rows:yield row
        n+=len(rows);cursor=result["next"]
        if cursor is None:break
        require(bool(rows),"empty continuation")
    counts[route]=n

def global_routes(db,m,counts):
    for section in SECTIONS:
        route="catalog/"+section
        yield route,iterate(lambda c:page_catalog(db,m,section,100,c),counts,route)

def route_segment(value):
    return base64.urlsafe_b64encode(value.encode()).rstrip(b'=').decode('ascii')

def genre_routes(db,m,counts):
    from aria_index_query_bank import QUERIES
    for item in routes(db):
        rid=item["id"]
        for section in QUERIES:
            route="genre/"+route_segment(rid)+"/"+section
            yield route,iterate(lambda c:page(db,m,rid,section,100,c),counts,route)
            
def main():
    p=argparse.ArgumentParser();p.add_argument("--generation-root",type=Path,required=True);p.add_argument("--output",type=Path,required=True);p.add_argument("--family",choices=["catalog","genre"],required=True);a=p.parse_args()
    db,m=start(a.generation_root,complete=True)
    try:
        counts={};source=global_routes if a.family=="catalog" else genre_routes
        root=build(a.output,m["generation"],source(db,m,counts),dict(family=a.family,source_generation=m["generation"],components=m["components"]))
        report=dict(generation=m["generation"],family=a.family,counts=counts,total_rows=sum(counts.values()),packs=len(root["assets"]),bytes=sum(x["size"] for x in root["assets"].values()))
        (a.output/"projection-proof.json").write_text(json.dumps(report,sort_keys=True)+"\n");print("ARIA_STATIC_V2 "+json.dumps(report,sort_keys=True),flush=True)
    finally:db.close()
if __name__=="__main__":main()
