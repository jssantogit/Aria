"""Private, bounded identity evidence. Export only intermediate metadata for the next job."""
from pathlib import Path
import os, tempfile, collections, json, time, subprocess, re, unicodedata, contextlib
from aria_index_static_projection import selected, NEEDED
from aria_source_index import read
def artifact(run,name,target):
    for _ in range(200):
        result=subprocess.check_output(["gh","api","repos/jssantogit/Aria/actions/runs/"+run,"--jq",'.conclusion // "pending"'],text=True).strip()
        if result=="success":
            subprocess.run(["gh","run","download",run,"--repo","jssantogit/Aria","--name",name,"--dir",str(target)],check=True)
            return
        if result!="pending":
            raise RuntimeError("upstream did not pass: "+result)
        time.sleep(15)
    raise TimeoutError("upstream pending")


root=Path("index-ref/scripts")
tmp=Path(os.environ["RUNNER_TEMP"])
@contextlib.contextmanager
def source(key):
    NEEDED["three"]=(key,)
    with tempfile.TemporaryDirectory(dir=tmp) as td:
        db,meta,proof=selected(Path(td),"three",read(root/"aria_index_full_package_pins.json"),read(root/"aria_index_restore_proof_pins.json"))
        try:yield db,proof
        finally:db.close()

def norm(value):
    raw=unicodedata.normalize("NFKC",value or "").casefold()
    return " ".join("".join(c if unicodedata.category(c)[0] in "LMNS" else " " for c in raw).split())

def code(t):
    value=t["isrc"].upper().replace("-","").strip()
    return value if re.fullmatch(r"[A-Z]{2}[A-Z0-9]{3}[0-9]{7}",value) else ""

def albumkeys(title):
    raw=norm(title)
    return {raw, re.sub(r" (single|ep)$","",raw)}-{""}

def positions(rows):
    out={(t["disc"],t["pos"]):t for t in rows}
    return out if len(out)==len(rows) else {}

def evaluate(external,official):
    x,y=positions(external),positions(official)
    if not x or set(x)!=set(y):return "structure"
    evidence=set()
    for key,t in x.items():
        o=y[key]
        if not norm(t["credit"]) or norm(t["credit"])!=norm(o["credit"]):return "credit"
        if t.get("recording") and t["recording"]!=o["recording"]:return "conflict"
        if not t["duration"] or not o["duration"] or abs(t["duration"]-o["duration"])>3000:return "duration"
        if not norm(t["title"]) or norm(t["title"])!=norm(o["title"]):
            if t["status"]!="supported" or t["name_source"] not in ("alias","printed"):return "version"
        if t["status"]=="supported":evidence.add(t["recording"])
    if not evidence:return "context"
    if len(evidence)<2 or any(t["status"]!="supported" for t in external):return "partial"
    return "aligned"

def controls():
    a=dict(title="Demo",credit="A",disc=1,pos=1,duration=180000,recording="a",status="supported",name_source="canonical")
    b=dict(a,title="Second",recording="b",pos=2)
    for other,result in [(b,"aligned"),(dict(b,pos=1),"structure"),(dict(b,disc=2),"structure"),(dict(b,credit="B"),"credit"),
        (dict(b,duration=183001),"duration"),(dict(b,recording="a"),"conflict"),(dict(b,title="Second (Live)"),"version")]:
        assert evaluate([a,b],[a,other])==result
    assert evaluate([a],[a])=="partial"
    assert evaluate([a,dict(b,status="missing",recording=None)],[a,b])=="partial"
    assert evaluate([dict(a,status="missing",recording=None)],[a])=="context"
    assert evaluate([a,dict(b,name_source="alias")],[a,dict(b,title="Explicit alias")])=="aligned"
    print("ARIA_CHECKS 11 passed")
controls()
with source("editions") as (db,proof):
    artifact(os.environ["GROUPS_RUN"],"aria-pilot-three-groups",tmp/"groups")
    source_data=read(tmp/"groups/evidence.json")
    assert source_data["proof"]==proof
    albums=source_data["albums"]
    keys=set().union(*(albumkeys(a["title"]) for a in albums))
    titles=collections.defaultdict(set)
    for gid,title,cid in db.execute("SELECT release_group,title,credit_id FROM editions.edition"):
        if (k:=norm(title)) in keys:titles[k].add((gid,cid))
    def tracks(eid):
        return [dict(disc=d,pos=p,title=t,credit=c,duration=ms,recording=bytes(r).hex()) for d,p,t,c,ms,r in db.execute("""
            SELECT t.disc_position,t.track_position,t.title,c.name,t.duration_ms,r.mbid
            FROM editions.edition_track t JOIN editions.edition_recording_identity r ON r.id=t.recording
            JOIN editions.edition_credit c ON c.id=t.credit_id WHERE t.edition=?
            ORDER BY t.disc_position,t.track_position,t.track_id""",(eid,))]
    # Ensure the same edition and track joins can actually return a complete two-track positive.
    check_id=db.execute("SELECT edition FROM editions.edition_track_count WHERE n BETWEEN 2 AND 10 LIMIT 1").fetchone()[0]
    assert len(tracks(check_id))==db.execute("SELECT n FROM editions.edition_track_count WHERE edition=?",(check_id,)).fetchone()[0]
    totals=collections.Counter()
    decisions=collections.Counter()
    paths=collections.Counter()
    for album in albums:
        suspects={g["mbid"]:g for g in album["groups"]}
        extra=set()
        for k in albumkeys(album["title"]):
            for gid,cid in titles[k]:
                credit=db.execute("SELECT name FROM editions.edition_credit WHERE id=?",(cid,)).fetchone()
                if credit and norm(credit[0]) and norm(credit[0])==norm(album["credit"]):
                    uuid=bytes(db.execute("SELECT mbid FROM editions.edition_group_identity WHERE id=?",(gid,)).fetchone()[0]).hex()
                    extra.add(uuid)
        paths["edition_title_only"]+=int(bool(extra-set(suspects)))
        candidates=set(suspects)|extra
        paths["with_candidate"]+=int(bool(candidates))
        aligned=set()
        summary=collections.Counter()
        for uid in sorted(candidates):
            g=suspects.get(uid,{})
            for eid,title,credit,n in db.execute("""
                SELECT e.id,e.title,c.name,COALESCE(n.n,0)
                FROM editions.edition_group_identity g JOIN editions.edition e ON e.release_group=g.id
                JOIN editions.edition_credit c ON c.id=e.credit_id LEFT JOIN editions.edition_track_count n ON n.edition=e.id
                WHERE g.mbid=?""",(bytes.fromhex(uid),)):
                if n!=len(album["tracks"]):result="count"
                elif not norm(credit) or norm(credit)!=norm(album["credit"]):result="album_credit"
                elif norm(title) not in albumkeys(album["title"]) and not (g.get("name") and g.get("credit")):result="album_title"
                else:result=evaluate(album["tracks"],tracks(eid))
                summary[result]+=1
                if result=="aligned":aligned.add(uid)
        totals.update(summary)
        status=("multiple_groups" if len(aligned)>1 else "supported_group" if aligned else "partial_sequence" if summary["partial"] else
            "context_only" if summary["context"] else "inconclusive" if candidates else "no_group")
        decisions[status]+=1
        print("ARIA_CASE",album["genre"],len(album["tracks"]),sum(t["status"]=="supported" for t in album["tracks"]),len(candidates),status,dict(summary))
    assert sum(decisions.values())==len(albums)
    print("ARIA_SEQUENCE",dict(totals))
    print("ARIA_DECISION",dict(decisions),dict(paths))
