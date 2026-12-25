#!/usr/bin/env python3
"""Compile the offline specialist identity and source-evidence index.
Only typed factual identifiers, CC0 relationship/genre references and bounded
verified metadata observations. Never equate source coverage with genre grants.
"""
import argparse, gzip, hashlib, json, re, sqlite3, time
from collections import Counter
from pathlib import Path
from uuid import UUID

VERSION=1
KINDS={"artist","recording","release","release_group","work","genre","event","source"}
QID=re.compile(r"Q[1-9][0-9]*")
HEX=re.compile(r"[0-9a-f]{64}")
APPLE=re.compile(r"[1-9][0-9]{0,19}")
ROUTE=re.compile(r"[^\x00-\x1f]{1,100}")
SCHEMA="""
PRAGMA user_version=1;
CREATE TABLE meta(key TEXT PRIMARY KEY,value TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE source(id TEXT PRIMARY KEY,family TEXT NOT NULL,mode TEXT NOT NULL,scope TEXT NOT NULL,home TEXT NOT NULL,evidence_url TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE edge(source TEXT NOT NULL,kind TEXT NOT NULL,mbid BLOB NOT NULL,link_hash BLOB NOT NULL,external_id TEXT NOT NULL,origin TEXT NOT NULL,
 PRIMARY KEY(source,kind,mbid,link_hash,origin),FOREIGN KEY(source) REFERENCES source(id)) WITHOUT ROWID;
CREATE TABLE collision(source TEXT NOT NULL,kind TEXT NOT NULL,external_id TEXT NOT NULL,PRIMARY KEY(source,kind,external_id)) WITHOUT ROWID;
CREATE TABLE genre_claim(route TEXT NOT NULL,kind TEXT NOT NULL,namespace TEXT NOT NULL,native_id TEXT NOT NULL,qid TEXT NOT NULL,origin TEXT NOT NULL,
 PRIMARY KEY(route,kind,namespace,native_id,qid,origin)) WITHOUT ROWID;
CREATE TABLE source_claim(source TEXT NOT NULL,kind TEXT NOT NULL,mbid BLOB NOT NULL,external_id TEXT NOT NULL,qid TEXT NOT NULL,origin TEXT NOT NULL,
 PRIMARY KEY(source,kind,mbid,external_id,qid,origin),FOREIGN KEY(source) REFERENCES source(id)) WITHOUT ROWID;
CREATE TABLE observed(route TEXT NOT NULL,kind TEXT NOT NULL,namespace TEXT NOT NULL,native_id TEXT NOT NULL,storefront TEXT NOT NULL,origin TEXT NOT NULL,
 PRIMARY KEY(route,kind,namespace,native_id,storefront,origin)) WITHOUT ROWID;
CREATE TABLE proof(route TEXT NOT NULL,kind TEXT NOT NULL,namespace TEXT NOT NULL,native_id TEXT NOT NULL,tier TEXT NOT NULL,origin TEXT NOT NULL,reference TEXT NOT NULL,
 PRIMARY KEY(route,kind,namespace,native_id,tier,origin,reference)) WITHOUT ROWID;
CREATE TABLE native_source_genre(source TEXT NOT NULL,kind TEXT NOT NULL,native_id TEXT NOT NULL,tag TEXT NOT NULL,title TEXT NOT NULL,credit TEXT NOT NULL,duration_seconds INTEGER,tag_id TEXT NOT NULL,tag_count INTEGER NOT NULL,source_url TEXT NOT NULL,license_url TEXT NOT NULL,PRIMARY KEY(source,kind,native_id,tag),FOREIGN KEY(source) REFERENCES source(id)) WITHOUT ROWID;
CREATE TABLE bridge(kind TEXT NOT NULL,mbid BLOB NOT NULL,apple_id TEXT NOT NULL,storefront TEXT NOT NULL,proof TEXT NOT NULL,
 PRIMARY KEY(kind,mbid,apple_id,storefront,proof)) WITHOUT ROWID;
"""
def require(c,msg):
    if not c:raise ValueError(msg)
def read(p):return json.loads(p.read_text(encoding="utf-8"))
def guid(v):
    try:
        x=UUID(v)
        return x.bytes if x.int and str(x)==v else None
    except (TypeError,ValueError,AttributeError):return None
def digest(p):
    h=hashlib.sha256()
    with p.open("rb") as f:
        for b in iter(lambda:f.read(1<<20),b""):h.update(b)
    return h.hexdigest()
def stable(*parts):return hashlib.sha256("|".join(str(x) for x in parts).encode()).digest()
def safe_text(v,maxlen=512):
    return isinstance(v,str) and len(v)<=maxlen and not any(ord(x)<32 or ord(x)==127 for x in v)
def route_ok(r):return isinstance(r,str) and bool(ROUTE.fullmatch(r)) and r==r.strip()
def source_key(source):return source if source!="aoty" else "album_of_the_year"

class Builder:
    def __init__(self,db,registry):
        self.db=db
        self.sources={s["id"]:s for s in registry["sources"]}
        require(registry["schema"]==1 and len(self.sources)==len(registry["sources"]) and 1<=len(self.sources)<=256,"registry duplicates/schema")
        db.executescript(SCHEMA)
        db.execute("PRAGMA foreign_keys=ON")
        for s in self.sources.values():
            require(re.fullmatch("[a-z0-9_]+",s["id"]) and set(s["scope"])<=KINDS and bool(s["scope"]),"registry scope")
            db.execute("INSERT INTO source VALUES(?,?,?,?,?,?)",(s["id"],s["family"],s["mode"],json.dumps(s["scope"]),s["home"],s["evidence_url"]))
    def edge_row(self,source,kind,mbid,link_hash,external,origin):
        require(source in self.sources and kind in self.sources[source]["scope"] and guid(mbid) is not None,"invalid identity scope "+str((source,kind)))
        require(isinstance(link_hash,bytes) and len(link_hash)==32 and safe_text(external or "",1024),"invalid edge payload")
        return (source,kind,guid(mbid),link_hash,external or "",origin)
    def edge(self,source,kind,mbid,external,origin,reference=None):
        row=self.edge_row(source,kind,mbid,stable(source,kind,mbid,reference or external or "",origin),external,origin)
        self.db.execute("INSERT OR IGNORE INTO edge VALUES(?,?,?,?,?,?)",row)
    def census(self,path,report):
        require(digest(path)==report["edge_sha256"],"census digest")
        counts=Counter();n=0;batch=[];last=None
        with gzip.open(path,"rt",encoding="utf-8") as f:
            for line in f:
                require(len(line)<=8192,"edge bounds")
                r=json.loads(line);s,k,g=r["source"],r["entity"],r["mbid"];h=r["url_sha256"]
                require(r["evidence"]=="mb_core_equivalence_link" and HEX.fullmatch(h) and (r["relationship"]=="other databases" or r["relationship"]==s and s in {"discogs","vgmdb"}),"census provenance")
                key=(s,k,g,h,r["external_id"] or "",r["relationship"])
                require(last is None or key>=last,"census ordering");last=key
                batch.append(self.edge_row(s,k,g,bytes.fromhex(h),r["external_id"],r["evidence"]+":"+r["relationship"]))
                n+=1;counts[(s,k)]+=1
                if len(batch)>=20000:
                    self.db.executemany("INSERT INTO edge VALUES(?,?,?,?,?,?)",batch);batch.clear()
            self.db.executemany("INSERT INTO edge VALUES(?,?,?,?,?,?)",batch)
        require(n==report["identity_edges"] and len({s for s,k in counts})==report["sources_with_edges"],"census count")
        expected={(s,k.removesuffix("_edges")):v for s,row in report["by_source"].items() for k,v in row.items() if k.endswith("_edges")}
        require(dict(counts)==expected,"census per-source counts")
        return n
    def supplemental(self,overlap,gap,gap16,pop):
        for r in overlap["supplemental_pairs"]:
            require(r["evidence"]=="prior_independent_pilot","supplement scope")
            self.edge(r["source"],r["entity"],r["mbid"],r.get("source_id"),"prior_corroborated_identity")
        for node in gap["wikidata"]["nodes"]:
            for e in node["edges"]:
                if e["status"]=="corroborated" and e["mbid"]==node["mbid"] and (e["source_backlink"] or e["wikidata_backlink"]):
                    self.edge(e["source"],"artist",e["mbid"],e.get("source_id"),"wikidata_corroborated_identity")
        for s,doc in gap16["by_source"].items():
            for r in doc["rows"]:
                if r["status"]=="corroborated_scoped_reference" and (r["direct"] or r["reciprocal"]):
                    self.edge(s,r["entity"],r["mbid"],None,"wikidata_corroborated_reference",r["source_url"])
        for r in gap16["facts"]:
            if r["status"] in {"corroborated_artist_fact","corroborated_release_fact"} and len(r["mbids"])==1:
                self.edge(r["source"],r["entity"],r["mbids"][0],None,"isolated_corroborated_fact",r["url"])
        for r in pop["source_checks"]:
            if r["status"]=="corroborated" and (r["direct"] or r["reciprocal"]):
                self.edge(source_key(r["source"]),r["entity"],r["mbid"],r["source_id"],"wikidata_corroborated_identity")
        for r in pop["factual_references"]:
            if r["verdict"]=="corroborated_release_group_fact" and len(r["mbids"])==1:
                self.edge(source_key(r["source"]),r["entity"],r["mbids"][0],None,"isolated_corroborated_fact",r["url"])
    def genre_graph(self,graph):
        require(len(graph["routes"])==19,"pop routes")
        for route in graph["routes"]:
            tag=route["route"];require(route["complete"] and route_ok(tag) and QID.fullmatch(route["genre_qid"]),"incomplete pop route")
            for r in route["rows"]:
                if r["status"]!="scoped_claim_candidate":continue
                k=r["entity"];qid=r["qid"]
                require(k in {"artist","recording","release_group"} and QID.fullmatch(qid),"genre claim scope")
                for ns,ids in (("mb",r["mb"]),("apple",r["apple"])):
                    for identifier in ids:
                        require(guid(identifier) if ns=="mb" else APPLE.fullmatch(identifier),"typed claim ID")
                        self.db.execute("INSERT OR IGNORE INTO genre_claim VALUES(?,?,?,?,?,?)",(tag,k,ns,identifier,qid,"wikidata_direct_p136_candidate"))
                if len(r["mb"])==1:
                    for key,s in (("aoty","album_of_the_year"),("allmusic","allmusic")):
                        if len(r[key])==1:
                            require(k in self.sources[s]["scope"] or (s=="allmusic" and k=="recording"),"source claim type")
                            self.db.execute("INSERT OR IGNORE INTO source_claim VALUES(?,?,?,?,?,?)",(s,k,guid(r["mb"][0]),r[key][0],qid,"wikidata_typed_id_unverified"))
    def observe(self,route,kind,apple,store,origin):
        require(route_ok(route) and kind in KINDS and APPLE.fullmatch(apple) and re.fullmatch("[a-z]{2}",store),"provider observation")
        self.db.execute("INSERT OR IGNORE INTO observed VALUES(?,?,?,?,?,?)",(route,kind,"apple",apple,store,origin))
    def proof(self,route,kind,ns,identifier,tier,origin,reference):
        require(route_ok(route) and kind in KINDS and (guid(identifier) if ns=="mb" else APPLE.fullmatch(identifier)) and safe_text(reference,2048),"proof identity")
        self.db.execute("INSERT OR IGNORE INTO proof VALUES(?,?,?,?,?,?,?)",(route,kind,ns,identifier,tier,origin,reference))
    def add_bridge(self,kind,mbid,apple,store,proof):
        require(guid(mbid) and APPLE.fullmatch(apple) and re.fullmatch("[a-z]{2}",store),"bridge identity")
        self.db.execute("INSERT OR IGNORE INTO bridge VALUES(?,?,?,?,?)",(kind,guid(mbid),apple,store,proof))
    def verified(self,pop,facts,specialist,ams):
        # Editorial candidate rows have independent scopes. Never persist track
        # genre from an artist shelf or a release category.
        artist_seed=[]
        for a in pop["artists"]:
            require(QID.fullmatch(a["qid"]) and a["genre_scope"]=="artist_only","artist scope")
            good=[m for m in a["observations"] if m["apple_id"]==a["apple_id"]]
            require(len(good)==len(a["observations"]),"artist observation mismatch")
            for m in good:self.observe("v-pop","artist",a["apple_id"],m["storefront"],"verified_apple_artist_id_name")
            self.proof("v-pop","artist","apple",a["apple_id"],"artist_context_review","wikidata_direct_artist_p136_and_apple_identity",a["qid"])
            if a["mb_identity_observed"] and guid(a["mbid_hint"]):
                for m in good:self.add_bridge("artist",a["mbid_hint"],a["apple_id"],m["storefront"],"typed_wikidata_and_mb_artist_apple_identity")
            br=[m for m in good if m["storefront"]=="br"]
            if len(br)==1:
                artist_seed.append({"route":"v-pop","id":a["apple_id"],"name":br[0]["title"],"qid":a["qid"],
                    "storefront":"br","tier":"artist_context_review","artwork_declared":bool(br[0]["artwork_declared"])})
        # Existing verified strict recording proof, no admission change.
        for r in pop["recordings"]:
            if not guid(r.get("recording_mbid")):continue
            for s in r["storefronts"]:
                self.add_bridge("recording",r["recording_mbid"],r["apple_id"],s,r["status"])
                self.observe("v-pop","recording",r["apple_id"],s,"exact_mb_recording_"+r["status"])
            if r.get("strict_joint"):
                self.proof("v-pop","recording","mb",r["recording_mbid"],"joint_mb_genre","mb_recording_and_official_release_group","regional_classification")
        for r in facts["rows"]:
            if not r.get("verified_metadata_storefronts"):continue
            for s in r["verified_metadata_storefronts"]:self.observe("v-pop","recording",r["apple_id"],s,"verified_apple_track_identity")
            for ref in r["sources"]:self.proof("v-pop","recording","apple",r["apple_id"],r["tier"],"bounded_independent_fact",ref)
            if guid(r.get("mbid")):
                for s in r["verified_metadata_storefronts"]:self.add_bridge("recording",r["mbid"],r["apple_id"],s,r["mb_status"])
        rs={r["mbid"]:r for r in specialist["recordings"]}
        strict=[]
        for r in ams["rows"]:
            prior=rs[r["mbid"]]
            require(prior["status"]=="exact_identity" and prior["joint_genres"]==r["joint_genres"] and not prior["indexed"],"specialist proof mismatch")
            if r["status"] not in {"br_verified","foreign_verified_br_unconfirmed"}:continue
            for route in r["joint_genres"]:
                self.proof(route,"recording","mb",r["mbid"],"joint_mb_genre","specialist_recording_and_official_group",",".join(r["sources"]))
                for s,ids in r["apple_ids_by_store"].items():
                    for aid in ids:
                        self.add_bridge("recording",r["mbid"],aid,s,"strict_recording_identity")
                        self.observe(route,"recording",aid,s,"exact_mb_recording")
                if r["status"]=="br_verified":
                    strict.append({"exact_tag":route,"mbid":r["mbid"],"apple_ids_br":r["apple_ids_by_store"]["br"],"sources":r["sources"],"tier":"strict_review_not_promotion"})
        return {"schema":1,"purpose":"bounded_editorial_hints_not_genre_admission",
                "artists":sorted(artist_seed,key=lambda a:a["id"]),"strict_recording_review":strict}
    def native_vocadb(self, report):
        from aria_source_vocadb import import_vocadb
        require("vocadb" in self.sources and "recording" in self.sources["vocadb"]["scope"], "VocaDB registry scope")
        n=import_vocadb(self.db,report)
        distinct=self.db.execute("SELECT COUNT(DISTINCT native_id) FROM native_source_genre WHERE source='vocadb' AND kind='recording'").fetchone()[0]
        require(n==report["summary"]["native_genre_pairs"] and distinct==report["summary"]["native_recordings"],"VocaDB receipt count mismatch")
        return n
    def finalize(self):
        self.db.execute("CREATE INDEX edge_id ON edge(kind,mbid,source)")
        self.db.execute("CREATE INDEX edge_external ON edge(source,kind,external_id,mbid)")
        self.db.execute("INSERT INTO collision SELECT source,kind,external_id FROM edge WHERE external_id!='' GROUP BY source,kind,external_id HAVING COUNT(DISTINCT mbid)>1")
        self.db.execute("""CREATE VIEW usable_edge AS SELECT e.* FROM edge e WHERE NOT EXISTS
                        (SELECT 1 FROM collision c WHERE c.source=e.source AND c.kind=e.kind AND c.external_id=e.external_id)""")
        self.db.execute("CREATE INDEX genre_native ON genre_claim(kind,namespace,native_id,route)")
        counts={s:n for s,n in self.db.execute("SELECT source,COUNT(*) FROM usable_edge GROUP BY source")}
        source_claim_counts=dict(self.db.execute("SELECT source,COUNT(*) FROM source_claim GROUP BY source"))
        native_counts=dict(self.db.execute("SELECT source,COUNT(*) FROM native_source_genre GROUP BY source"))
        summary={"native_genre_pairs":sum(native_counts.values()),
                 "native_recordings":self.db.execute("SELECT COUNT(*) FROM (SELECT source,native_id FROM native_source_genre WHERE kind='recording' GROUP BY source,native_id)").fetchone()[0],
                 "sources_with_native_genre":len(native_counts),
                 "registry_sources":len(self.sources),"sources_with_usable_identity":len(counts),"identity_edges_total":self.db.execute("SELECT COUNT(*) FROM edge").fetchone()[0],
                 "identity_edges_usable":sum(counts.values()),"external_id_collisions":self.db.execute("SELECT COUNT(*) FROM collision").fetchone()[0],
                 "sources_with_candidate_claims":len(set(counts)|set(source_claim_counts)|set(native_counts)),
                 "source_counts":{s:{"usable_edges":counts.get(s,0),"unverified_claims":source_claim_counts.get(s,0),"native_genre_pairs":native_counts.get(s,0),"mode":self.sources[s]["mode"]} for s in sorted(self.sources)},
                 "genre_claims":self.db.execute("SELECT COUNT(*) FROM genre_claim").fetchone()[0],
                 "genre_types":dict(self.db.execute("SELECT kind,COUNT(*) FROM genre_claim GROUP BY kind")),
                 "proof_tiers":dict(self.db.execute("SELECT tier,COUNT(*) FROM proof GROUP BY tier")),
                 "provider_observations":self.db.execute("SELECT COUNT(*) FROM observed").fetchone()[0],
                 "provider_bridges":self.db.execute("SELECT COUNT(*) FROM bridge").fetchone()[0]}
        require(self.db.execute("PRAGMA quick_check").fetchone()[0]=="ok","sqlite integrity")
        return summary

def build(a):
    graph=read(a.graph);pop=read(a.pop);facts=read(a.facts);specialist=read(a.specialist);overlap=read(a.overlap)
    require(graph["baseline"]==pop["baseline"]==facts["baseline"]==specialist["baseline"]==overlap["signed_baseline"],"baseline mismatch")
    require(not a.output.exists(),"output exists")
    a.output.mkdir(parents=True)
    db=sqlite3.connect(a.output/"source-index.sqlite")
    try:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-65536")
        b=Builder(db,read(a.registry));r=read(a.census_report)
        n=b.census(a.census,r)
        b.supplemental(overlap,read(a.gap),read(a.gap16),graph);b.genre_graph(graph)
        portable=b.verified(pop,facts,specialist,read(a.ams))
        if a.vocadb:b.native_vocadb(read(a.vocadb))
        summary=b.finalize();summary["census_rows"]=n
        manifest={"schema":VERSION,"base":graph["baseline"],"census_snapshot":r["snapshot"],"scope":"identity_source_and_typed_candidate_index","summary":summary}
        db.execute("INSERT INTO meta VALUES(?,?)",("manifest",json.dumps(manifest,sort_keys=True)))
        db.commit()
    finally:db.close()
    portable["baseline"]=graph["baseline"];portable["source_coverage"]=summary["source_counts"]
    (a.output/"editorial-seed-v1.json").write_text(json.dumps(portable,ensure_ascii=False,sort_keys=True,separators=(",",":"))+"\n")
    manifest["database_sha256"]=digest(a.output/"source-index.sqlite")
    manifest["portable_sha256"]=digest(a.output/"editorial-seed-v1.json")
    (a.output/"manifest.json").write_text(json.dumps(manifest,indent=2,sort_keys=True)+"\n")
    print("ARIA_SOURCE_INDEX",json.dumps({k:v for k,v in summary.items() if k!="source_counts"},sort_keys=True))
    print("ARIA_SOURCE_COVERAGE",json.dumps(summary["source_counts"],sort_keys=True))
    print("ARIA_SOURCE_ARTIST_SEEDS",json.dumps(portable["artists"],ensure_ascii=False,separators=(",",":")))
    print("ARIA_SOURCE_STRICT_REVIEW",json.dumps(portable["strict_recording_review"],separators=(",",":")))
    print("ARIA_SOURCE_PORTABLE",json.dumps({"artists":len(portable["artists"]),"strict_recording_review":len(portable["strict_recording_review"]),"db_bytes":(a.output/"source-index.sqlite").stat().st_size,"portable_bytes":(a.output/"editorial-seed-v1.json").stat().st_size},sort_keys=True))

def query(a):
    db=sqlite3.connect(a.database.resolve().as_uri()+"?mode=ro&immutable=1",uri=True)
    try:
        require(db.execute("PRAGMA user_version").fetchone()[0]==VERSION,"schema")
        require(1<=a.limit<=1000,"query limit")
        if a.source:
            rows=db.execute("SELECT kind,hex(mbid),external_id,origin FROM usable_edge WHERE source=? ORDER BY kind,mbid,link_hash LIMIT ?",(a.source,a.limit))
            result=[{"entity":k,"mbid":str(UUID(hex=g)),"source_id":e or None,"origin":o} for k,g,e,o in rows]
        elif a.native_source:
            rows=db.execute("SELECT kind,native_id,tag,title,credit,duration_seconds,tag_count,source_url,license_url FROM native_source_genre WHERE source=? ORDER BY kind,native_id,tag LIMIT ?",(a.native_source,a.limit))
            result=[{"kind":k,"namespace":a.native_source,"id":i,"tag":t,"title":name,"credit":c,"duration_seconds":sec,"tag_count":votes,"source_url":url,"license_url":license_url,"admission":"source_native_review_only"} for k,i,t,name,c,sec,votes,url,license_url in rows]
        elif a.route:
            rows=db.execute("SELECT kind,namespace,native_id,qid,origin FROM genre_claim WHERE route=? ORDER BY kind,namespace,native_id LIMIT ?",(a.route,a.limit))
            result=[{"kind":k,"namespace":n,"id":i,"qid":q,"origin":o,"admission":"candidate_only"} for k,n,i,q,o in rows]
        else:raise ValueError("query source, native source or route required")
        print(json.dumps(result,ensure_ascii=False,indent=2))
    finally:db.close()
def main():
    p=argparse.ArgumentParser();sub=p.add_subparsers(dest="mode",required=True)
    b=sub.add_parser("build")
    for x in ("registry","census","census-report","overlap","gap","gap16","graph","pop","facts","specialist","ams","output"):b.add_argument("--"+x,type=Path,required=True)
    b.add_argument("--vocadb",type=Path)
    q=sub.add_parser("query");q.add_argument("--database",type=Path,required=True);group=q.add_mutually_exclusive_group(required=True);group.add_argument("--source");group.add_argument("--route");group.add_argument("--native-source");q.add_argument("--limit",type=int,default=50)
    a=p.parse_args();(build if a.mode=="build" else query)(a)
if __name__=="__main__":main()
