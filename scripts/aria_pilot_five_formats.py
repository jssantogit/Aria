"""Pilot 5: distinguish single-track, edition extension and shared recordings.
Use pinned official edition snapshot; no identity promotion or audio.
"""
from pathlib import Path
from uuid import UUID
import collections,hashlib,json,os,re,subprocess,tempfile,unicodedata,zipfile
from aria_index_static_projection import selected,NEEDED
from aria_source_index import read
from aria_index_ams_global_identity_plan import gtin
ROOT=Path("index-ref/scripts");TMP=Path(os.environ["RUNNER_TEMP"])
ARTIFACT=17998111317;SHA="239c15ddbaba59f1d616fa17066ff4e0ca274c610da7c2231c1c518cc1296b54"
def norm(s):
    return " ".join("".join(c if unicodedata.category(c)[0] in "LMNS" else " " for c in unicodedata.normalize("NFKC",s or "").casefold()).split())
def keys(s):
    v=norm(s);return {v,re.sub(r" (single|ep)$","",v)}-{""}
def ordered(rows):
    out=sorted(rows,key=lambda t:(t["disc"],t["pos"]))
    return out if len({(t["disc"],t["pos"]) for t in out})==len(out) else []
def compare(ext,off):
    """Strict positional prefix; never equate a standalone single with album."""
    x,y=ordered(ext),ordered(off)
    if not x or not y:return "invalid_position",0
    def anchor(t,o):
        return t.get("status")=="supported" and t.get("recording") and t["recording"]==o["recording"]
    if len(x)==1 and len(y)>1:
        return ("single_shared_recording_only",1) if any(anchor(x[0],o) for o in y) else ("single_unanchored",0)
    if len(y)==1 and len(x)>1:
        return ("single_shared_recording_only",1) if any(anchor(t,y[0]) for t in x) else ("single_unanchored",0)
    shared=min(len(x),len(y));ids=set()
    for t,o in zip(x[:shared],y[:shared]):
        if (t["disc"],t["pos"])!=(o["disc"],o["pos"]):return "structure_conflict",len(ids)
        if t.get("recording") and t["recording"]!=o["recording"]:return "recording_conflict",len(ids)
        if not norm(t["credit"]) or norm(t["credit"])!=norm(o["credit"]):return "credit_conflict",len(ids)
        if not t.get("duration") or not o.get("duration") or abs(t["duration"]-o["duration"])>3000:return "duration_conflict",len(ids)
        if norm(t["title"])!=norm(o["title"]) and not (anchor(t,o) and t.get("name_source") in ("alias","printed")):return "version_conflict",len(ids)
        if anchor(t,o):ids.add(t["recording"])
    if len(x)==len(y)==1:return ("single_recording_candidate",len(ids)) if ids else ("single_context_only",0)
    extension=len(x)!=len(y)
    if len(ids)>=2 and all(anchor(t,o) for t,o in zip(x[:shared],y[:shared])):
        return ("anchored_extension" if extension else "anchored_equal_sequence"),len(ids)
    if ids:return ("partial_extension" if extension else "partial_equal"),len(ids)
    return ("context_extension" if extension else "context_equal"),0
def controls():
    a=dict(disc=1,pos=1,title="A",credit="Artist",recording="a",duration=180000,status="supported",name_source="canonical")
    b=dict(a,pos=2,title="B",recording="b");c=dict(b,pos=3,title="C",recording="c")
    assert compare([a,b],[a,b,c])==("anchored_extension",2)
    assert compare([a,b,c],[a,b])==("anchored_extension",2)
    assert compare([a,b],[a,b])==("anchored_equal_sequence",2)
    assert compare([a],[a,b])==("single_shared_recording_only",1)
    assert compare([a],[a])==("single_recording_candidate",1)
    assert compare([a,b],[a,dict(b,recording="x"),c])[0]=="recording_conflict"
    assert compare([a,b],[a,dict(b,title="B (Live)"),c])[0]=="version_conflict"
    assert compare([a,b],[a,dict(b,duration=184000),c])[0]=="duration_conflict"
    assert compare([a,dict(b,status="missing",recording=None)],[a,b,c])[0]=="partial_extension"
    assert compare([a,b],[a,dict(b,pos=3),c])[0]=="invalid_position"
    assert compare([a,dict(b,status="missing",recording=None)],[a,b])[0]=="partial_equal"
    print("ARIA_FORMAT_CONTROLS synthetic=11 passed")

def main():
    controls();path=TMP/"format-upstream.zip"
    with path.open("wb") as f:subprocess.run(["gh","api","repos/jssantogit/Aria/actions/artifacts/"+str(ARTIFACT)+"/zip"],stdout=f,check=True)
    assert hashlib.sha256(path.read_bytes()).hexdigest()==SHA
    with zipfile.ZipFile(path) as z:
        assert z.namelist()==["evidence.json"]
        upstream=json.loads(z.read("evidence.json"))
    albums=upstream["albums"];assert len(albums)==24 and sum(len(a["tracks"]) for a in albums)==139
    codes={gtin(a["code"]) for a in albums};assert None not in codes
    titles=set().union(*(keys(a["title"]) for a in albums))
    NEEDED["formatpilot"]=("editions",)
    with tempfile.TemporaryDirectory(dir=TMP) as td:
        db,meta,proof=selected(Path(td),"formatpilot",read(ROOT/"aria_index_full_package_pins.json"),read(ROOT/"aria_index_restore_proof_pins.json"))
        try:
            assert proof==upstream["proof"]
            def tracks(eid):
                return [dict(disc=d,pos=p,title=t,credit=c,duration=ms,recording=bytes(r).hex(),status="supported",name_source="canonical")
                        for d,p,t,c,ms,r in db.execute("SELECT t.disc_position,t.track_position,t.title,c.name,t.duration_ms,r.mbid FROM editions.edition_track t JOIN editions.edition_recording_identity r ON r.id=t.recording JOIN editions.edition_credit c ON c.id=t.credit_id WHERE t.edition=? ORDER BY t.disc_position,t.track_position,t.track_id",(eid,))]
            def editions(gid):
                return list(db.execute("SELECT e.id,e.title,c.name,e.gtin,COALESCE(n.n,0),e.mbid FROM editions.edition e JOIN editions.edition_credit c ON c.id=e.credit_id LEFT JOIN editions.edition_track_count n ON n.edition=e.id WHERE e.release_group=? ORDER BY e.id",(gid,)))
            def group(mbid):
                return db.execute("SELECT id FROM editions.edition_group_identity WHERE mbid=?",(UUID(mbid).bytes,)).fetchone()[0]
            # Independent real positives: standard 9-track vs 11-track limited edition
            # are cataloged under same official group, not same edition.
            mountain=group("ede19d6a-3d5c-45d9-ba10-7452ae0eb2e9")
            m=editions(mountain);pairs=collections.Counter()
            for lhs in m:
                for rhs in m:
                    if lhs[4]==9 and rhs[4]==11:
                        o,n=compare(tracks(lhs[0]),tracks(rhs[0]));pairs[o]+=1
            assert pairs,"known standard / extended edition controls absent"
            print("ARIA_FORMAT_MOUNTAIN",json.dumps(pairs,sort_keys=True))
            single=group("c446ff2b-dfd1-4492-853c-c37e45b93a85")
            affinity=db.execute("SELECT id,release_group FROM editions.edition WHERE mbid=?",(UUID("c6e788ec-8154-46fa-a828-e05213463ce4").bytes,)).fetchone()
            assert affinity and affinity[1]!=single
            shared=collections.Counter()
            for row in editions(single):
                if row[4]==1:
                    o,n=compare(tracks(row[0]),tracks(affinity[0]));shared[o]+=1
            assert shared,"known single-track controls absent"
            print("ARIA_FORMAT_SINGLE_ALBUM",json.dumps(shared,sort_keys=True))
            # One scan for printed edition-title candidates and exact GTIN; no title-only promotion.
            lookup=collections.defaultdict(set);barcode=collections.defaultdict(set)
            for gid,title,cid,code in db.execute("SELECT release_group,title,credit_id,gtin FROM editions.edition"):
                k=norm(title)
                if k in titles:lookup[k].add((gid,cid))
                if code in codes:barcode[code].add(gid)
            decisions=collections.Counter();results=[]
            for a in albums:
                product=gtin(a["code"]);suspects=set(barcode[product])
                for g in a["groups"]:
                    rec=db.execute("SELECT id FROM editions.edition_group_identity WHERE mbid=?",(bytes.fromhex(g["mbid"]),)).fetchone()
                    if rec:suspects.add(rec[0])
                for k in keys(a["title"]):
                    for gid,cid in lookup[k]:
                        c=db.execute("SELECT name FROM editions.edition_credit WHERE id=?",(cid,)).fetchone()
                        if c and norm(c[0])==norm(a["credit"]):suspects.add(gid)
                totals=collections.Counter();strong_products=[];max_anchors=0
                for gid in sorted(suspects):
                    for eid,title,credit,bc,n,uid in editions(gid):
                        if n<=0:continue
                        # For shared-recording conflicts we still require exact product artist.
                        if norm(credit)!=norm(a["credit"]):totals["album_credit_conflict"]+=1;continue
                        verdict,anchors=compare(a["tracks"],tracks(eid));totals[verdict]+=1
                        max_anchors=max(anchors,max_anchors)
                        # A barcode needs corroboration by exact product title, credit and all
                        # positions; single-track shape alone never establishes a group.
                        if bc==product and norm(title) in keys(a["title"]) and verdict in ("anchored_equal_sequence","single_recording_candidate"):
                            strong_products.append(bytes(uid).hex())
                kind="single_track" if len(a["tracks"])==1 else "multi_track"
                decisions[kind+"_products"]+=1
                decisions["exact_gtin_candidate"]+=bool(barcode[product])
                decisions["corroborated_edition_candidate"]+=len(set(strong_products))==1
                decisions["has_extension_anchor"]+=bool(totals["anchored_extension"])
                decisions["has_partial_extension"]+=bool(totals["partial_extension"])
                decisions["has_single_shared"]+=bool(totals["single_shared_recording_only"])
                results.append(dict(genre=a["genre"],size=len(a["tracks"]),gtin=product,groups=len(suspects),barcode_groups=len(barcode[product]),
                                      max_anchors=max_anchors,comparisons=dict(totals),corroborated_edition_candidates=strong_products))
                print("ARIA_FORMAT_CASE",a["genre"],len(a["tracks"]),max_anchors,json.dumps(dict(totals),sort_keys=True))
            assert decisions["single_track_products"]==7 and decisions["multi_track_products"]==17
            print("ARIA_FORMAT_RESULT",json.dumps(decisions,sort_keys=True))
            (TMP/"aria-format-pilot.json").write_text(json.dumps(dict(scope="candidate_only_no_merge",proof=proof,artifact_sha=SHA,controls=dict(mountain=pairs,single_album=shared),results=results,summary=decisions)))
        finally:db.close()
if __name__=="__main__":main()
