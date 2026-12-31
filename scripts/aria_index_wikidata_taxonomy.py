#!/usr/bin/env python3
"""Build a CC0 Wikidata genre crosswalk/graph sidecar.
RYM IDs are Wikidata references only; never copy RYM's taxonomy or scrape its site."""
import argparse,collections,hashlib,json,re,sqlite3,sys,time,urllib.parse,urllib.request
from pathlib import Path
from aria_source_index import digest,guid,require
ENDPOINT="https://query.wikidata.org/sparql"
QID=re.compile(r"Q[1-9][0-9]*")
URI=re.compile(r"https?://www\.wikidata\.org/entity/(Q[1-9][0-9]*)")
PROP=re.compile(r"https?://www\.wikidata\.org/prop/direct/(P8052|P9173)")
SCHEMA="""
CREATE TABLE wd_taxon_external(qid TEXT NOT NULL,property TEXT NOT NULL,external_id TEXT NOT NULL,PRIMARY KEY(qid,property,external_id)) WITHOUT ROWID;
CREATE TABLE wd_taxon_label(qid TEXT NOT NULL,kind TEXT NOT NULL,language TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(qid,kind,language,value)) WITHOUT ROWID;
CREATE TABLE wd_taxon_edge(child TEXT NOT NULL,property TEXT NOT NULL,parent TEXT NOT NULL,PRIMARY KEY(child,property,parent)) WITHOUT ROWID;
CREATE TABLE wd_taxon_rejected(qid TEXT NOT NULL,property TEXT NOT NULL,external_id TEXT NOT NULL,reason TEXT NOT NULL,PRIMARY KEY(qid,property,external_id)) WITHOUT ROWID;
CREATE TABLE wd_taxon_cycle(child TEXT NOT NULL,parent TEXT NOT NULL,PRIMARY KEY(child,parent)) WITHOUT ROWID;
CREATE TABLE wd_taxon_conflict(property TEXT NOT NULL,external_id TEXT NOT NULL,PRIMARY KEY(property,external_id)) WITHOUT ROWID;
"""
def qid(value):
    m=URI.fullmatch(value or "")
    require(m is not None,"invalid Wikidata QID")
    return m[1]
def val(row,key):return row.get(key,{}).get("value","")
def compact(v):return json.dumps(v,ensure_ascii=False,sort_keys=True,separators=(",",":"))
def get(query,receipt):
    url=ENDPOINT+"?"+urllib.parse.urlencode({"query":query,"format":"json"})
    req=urllib.request.Request(url,headers={"Accept":"application/sparql-results+json","User-Agent":"AriaIndex/1.0 (https://github.com/jssantogit/Aria; CC0 genre crosswalk)"})
    with urllib.request.urlopen(req,timeout=90) as response:
        require(response.geturl().startswith("https://query.wikidata.org/"),"unexpected WD redirect")
        raw=response.read(16_000_001)
    require(len(raw)<=16_000_000,"WD response bounds")
    data=json.loads(raw);rows=data["results"]["bindings"]
    receipt.append({"query_sha256":hashlib.sha256(query.encode()).hexdigest(),"response_sha256":hashlib.sha256(raw).hexdigest(),"bytes":len(raw),"rows":len(rows)})
    time.sleep(2)
    return rows
def anchors(db,rows):
    for row in rows:
        q=qid(val(row,"q"));p=PROP.fullmatch(val(row,"p"));v=val(row,"id")
        require(p is not None,"unexpected crosswalk property")
        if p[1]=="P8052":
            if guid(v) is None:
                db.execute("INSERT OR IGNORE INTO wd_taxon_rejected VALUES(?,?,?,?)",(q,p[1],v[:500],"malformed MusicBrainz genre identifier"));continue
        else:
            if not re.fullmatch(r"[a-z0-9ư_-]{1,200}",v):
                db.execute("INSERT OR IGNORE INTO wd_taxon_rejected VALUES(?,?,?,?)",(q,p[1],v[:500],"malformed RYM reference"));continue
        db.execute("INSERT OR IGNORE INTO wd_taxon_external VALUES(?,?,?)",(q,p[1],v))
    db.execute("INSERT INTO wd_taxon_conflict SELECT property,external_id FROM wd_taxon_external GROUP BY property,external_id HAVING COUNT(DISTINCT qid)>1")
    db.commit()
def ingest_details(db,rows,requested):
    for row in rows:
        q=qid(val(row,"q"));require(q in requested,"scope mismatch")
        p=val(row,"property");v=val(row,"value")
        if p in {"P279","P31"}:
            db.execute("INSERT OR IGNORE INTO wd_taxon_edge VALUES(?,?,?)",(q,p,qid(v)))
        elif p in {"label","alias"}:
            lang=row.get("value",{}).get("xml:lang","")
            require(lang in {"en","pt","pt-br"},"unexpected language")
            if v and len(v)<=500 and not any(ord(c)<32 or ord(c)==127 for c in v):
                db.execute("INSERT OR IGNORE INTO wd_taxon_label VALUES(?,?,?,?)",(q,p,lang,v))
        else:raise ValueError("unknown taxonomy claim")
    db.commit()
def detail_query(ids):
    require(len(ids)<=120 and all(QID.fullmatch(x) for x in ids),"batch bounds")
    values=" ".join("wd:"+x for x in ids)
    return """SELECT DISTINCT ?q ?property ?value WHERE {
    VALUES ?q { """+values+""" }
    { ?q rdfs:label ?value . FILTER(LANG(?value) IN ("en","pt","pt-br")) BIND("label" AS ?property) }
    UNION { ?q skos:altLabel ?value . FILTER(LANG(?value) IN ("en","pt","pt-br")) BIND("alias" AS ?property) }
    UNION { ?q wdt:P279 ?value . BIND("P279" AS ?property) }
    UNION { ?q wdt:P31 ?value . BIND("P31" AS ?property) }
    } LIMIT 15001"""
def cycles(db):
    """Tarjan components; preserve source edges, flag only actual cycle members."""
    graph=collections.defaultdict(list)
    for child,parent in db.execute("SELECT child,parent FROM wd_taxon_edge WHERE property='P279'"):graph[child].append(parent);graph[parent]
    sys.setrecursionlimit(max(10000,len(graph)+100))
    index={};low={};stack=[];active=set();components=[]
    def visit(v):
        index[v]=low[v]=len(index);stack.append(v);active.add(v)
        for w in graph[v]:
            if w not in index:visit(w);low[v]=min(low[v],low[w])
            elif w in active:low[v]=min(low[v],index[w])
        if low[v]==index[v]:
            c=set()
            while True:
                w=stack.pop();active.remove(w);c.add(w)
                if w==v:break
            components.append(c)
    for v in list(graph):
        if v not in index:visit(v)
    for c in components:
        if len(c)>1 or any(v in graph[v] for v in c):
            db.executemany("INSERT OR IGNORE INTO wd_taxon_cycle VALUES(?,?)",((v,w) for v in c for w in graph[v] if w in c))
    db.commit()
def main():
    p=argparse.ArgumentParser();p.add_argument("--database",type=Path,required=True);p.add_argument("--manifest",type=Path,required=True);p.add_argument("--receipts",type=Path,required=True);a=p.parse_args()
    require(not a.database.exists(),"output exists")
    receipts=[]
    with sqlite3.connect(a.database) as db:
        db.executescript(SCHEMA)
        rows=get("SELECT DISTINCT ?q ?p ?id WHERE { VALUES ?p { wdt:P8052 wdt:P9173 } ?q ?p ?id . } LIMIT 20001",receipts)
        require(0<len(rows)<20001,"anchor query empty or truncated")
        anchors(db,rows)
        seeded={r[0] for r in db.execute("SELECT DISTINCT qid FROM wd_taxon_external")}
        require(1000<len(seeded)<=10000,"unexpected anchor count")
        visited=set();frontier=seeded
        for depth in range(2):
            ordered=sorted(frontier-visited,key=lambda x:int(x[1:]))
            require(len(ordered)<=10000,"unexpected taxonomy depth expansion")
            for i in range(0,len(ordered),120):
                batch=ordered[i:i+120];reply=get(detail_query(batch),receipts)
                require(len(reply)<15001,"taxonomy detail truncated")
                ingest_details(db,reply,set(batch));visited.update(batch)
            frontier={r[0] for r in db.execute("SELECT DISTINCT parent FROM wd_taxon_edge WHERE property='P279'")}
            print("ARIA_WD_TAXONOMY_DEPTH",depth,len(visited),len(frontier-visited),flush=True)
        cycles(db)
        metrics={
          "anchor_qids":len(seeded),"details_qids_queried":len(visited),
          "rym_identifier_qids":db.execute("SELECT COUNT(DISTINCT qid) FROM wd_taxon_external WHERE property='P9173'").fetchone()[0],
          "mb_genre_identifier_qids":db.execute("SELECT COUNT(DISTINCT qid) FROM wd_taxon_external WHERE property='P8052'").fetchone()[0],
          "rejected_identifiers":db.execute("SELECT COUNT(*) FROM wd_taxon_rejected").fetchone()[0],
          "identifier_conflicts":db.execute("SELECT COUNT(*) FROM wd_taxon_conflict").fetchone()[0],
          "parent_edges":db.execute("SELECT COUNT(*) FROM wd_taxon_edge WHERE property='P279'").fetchone()[0],
          "type_edges":db.execute("SELECT COUNT(*) FROM wd_taxon_edge WHERE property='P31'").fetchone()[0],
          "cycle_edges":db.execute("SELECT COUNT(*) FROM wd_taxon_cycle").fetchone()[0],
          "aliases":db.execute("SELECT COUNT(*) FROM wd_taxon_label WHERE kind='alias'").fetchone()[0],
          "portuguese_labels":db.execute("SELECT COUNT(*) FROM wd_taxon_label WHERE kind='label' AND language IN ('pt','pt-br')").fetchone()[0],
          "queries":len(receipts),"unexplored_parent_frontier":len(frontier-visited)
        }
        require(metrics["parent_edges"]>0 and db.execute("PRAGMA quick_check").fetchone()==("ok",),"taxonomy integrity")
    a.receipts.write_text(compact(receipts)+"\n")
    doc={"scope":"wikidata_cc0_taxonomy_crosswalk_candidate_not_genre_grants","license":"CC0","source":ENDPOINT,"database_sha256":digest(a.database),"receipt_sha256":digest(a.receipts),"counts":metrics,"limitations":["P8052 and P9173 identifiers and P279/P31 edges originate from Wikidata, not RYM proprietary hierarchy","Source labels and aliases are not identity grants; conflicts and cyclic edges preserved separately","One bounded parent expansion, not exhaustive ancestors; no track or artist genre inference"]}
    a.manifest.write_text(compact(doc)+"\n");print("ARIA_WD_TAXONOMY_COUNTS",compact(metrics),flush=True)
if __name__=="__main__":main()
