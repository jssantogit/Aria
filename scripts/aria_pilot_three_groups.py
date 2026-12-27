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

with source("aliases") as (db,proof):
    artifact(os.environ["CAPTURE"],"aria-pilot-three-editions",tmp/"editions")
    albums=read(tmp/"editions/editions.json")
    assert 0<len(albums)<=25 and len({r["code"] for r in albums})==len(albums)
    titles=set().union(*(albumkeys(a["title"]) for a in albums))
    tracks=[t for a in albums for t in a["tracks"]]
    credits={norm(t["credit"]) for t in tracks+albums}-{""}
    def aliases(kind,keys):
        out=collections.defaultdict(set)
        for k in keys:
            for entity, in db.execute("SELECT entity_id FROM aliases.mb_explicit_alias WHERE kind=? AND title_key=? AND ended=0",(kind,k)):
                out[entity].add(k)
        return out
    byArtist=aliases("artist",credits)
    byAlbum=aliases("release_group",titles)
    byTrack=aliases("recording",{norm(t["title"]) for t in tracks}-{""})
    printed=collections.defaultdict(set)
    for title in {norm(t["title"]) for t in tracks}-{""}:
        for recording,credit in db.execute("SELECT recording,track_credit FROM aliases.mb_recording_edition_title WHERE title_key=?",(title,)):
            printed[recording].add((title,credit))
    print("ARIA_ALIASES",len(albums),len(tracks),"metadata_ready")

with source("base") as (db,same):
    assert same==proof
    codes={code(t) for t in tracks}-{""}
    assert codes
    def recordings(keys):
        values=collections.defaultdict(set)
        for isrc,recording in db.execute("SELECT isrc,recording FROM base.disc_isrc WHERE isrc IN ("+",".join("?"*len(keys))+")",tuple(keys)):
            values[isrc].add(recording)
        return values
    known=db.execute("SELECT isrc,recording FROM base.disc_isrc LIMIT 1").fetchone()
    usable=recordings(codes|{known[0]})
    assert known[1] in usable[known[0]]
    print("ARIA_ISRC","tracks",len(tracks),"valid",sum(bool(code(t)) for t in tracks),"codes",len(codes),
          "unique",sum(len(usable[c])==1 for c in codes),"ambiguous",sum(len(usable[c])>1 for c in codes),"absent",sum(not usable[c] for c in codes))
    def credit_keys(cid):
        name,n=db.execute("SELECT name,expected_artists FROM base.disc_credit WHERE id=?",(cid,)).fetchone()
        keys={norm(name)}
        if n==1:
            for artist, in db.execute("SELECT artist FROM base.disc_credit_artist WHERE credit=?",(cid,)):
                keys.update(byArtist.get(artist,()))
        return keys-{""}
    def matchtrack(t):
        candidates=usable.get(code(t),set())
        t["status"]="missing" if not candidates else "ambiguous"
        if len(candidates)!=1:return set()
        rid=next(iter(candidates))
        row=db.execute("SELECT mbid,title,credit_id,duration_ms FROM base.disc_recording WHERE id=? AND is_video=0",(rid,)).fetchone()
        if not row:
            t["status"]="excluded"
            return set()
        mbid,title,cid,duration=row
        t["recording"]=bytes(mbid).hex()
        t["credit_ok"]=norm(t["credit"]) in credit_keys(cid)
        k=norm(t["title"])
        variant=any(key==k and norm(t["credit"]) in credit_keys(tc) for key,tc in printed.get(rid,()))
        t["name_source"]="canonical" if k and k==norm(title) else "alias" if k in byTrack.get(rid,()) else "printed" if variant else "none"
        t["duration_ok"]=bool(duration and t["duration"] and abs(duration-t["duration"])<=3000)
        t["status"]="supported" if t["name_source"]!="none" and t["credit_ok"] and t["duration_ok"] else "review"
        return {g for g, in db.execute("SELECT release_group FROM base.disc_group_recording WHERE recording=?",(rid,))}
    lookup=collections.defaultdict(set)
    for gid,title in db.execute("SELECT id,title FROM base.disc_group"):
        key=norm(title)
        if key in titles:lookup[key].add(gid)
    for gid,keys in byAlbum.items():
        for k in keys:lookup[k].add(gid)
    counts=collections.Counter()
    for album in albums:
        keys=albumkeys(album["title"])
        byName=set().union(*(lookup[k] for k in keys))
        votes=collections.Counter()
        for t in album["tracks"]:
            votes.update(matchtrack(t))
        album["groups"]=[]
        for gid in sorted(byName|votes.keys()):
            g=db.execute("SELECT mbid,title,credit_id FROM base.disc_group WHERE id=?",(gid,)).fetchone()
            if not g:continue
            mbid,title,cid=g
            credit=norm(album["credit"]) in credit_keys(cid)
            if not credit and gid not in votes:continue
            album["groups"].append(dict(mbid=bytes(mbid).hex(),name=gid in byName,canonical=norm(title) in keys,credit=credit,votes=votes[gid]))
        counts["name_credit"]+=int(any(g["name"] and g["credit"] for g in album["groups"]))
        counts["has_group"]+=int(bool(album["groups"]))
        counts["has_isrc"]+=int(bool(votes))
        counts["alias_album"]+=int(any(g["name"] and g["credit"] and not g["canonical"] for g in album["groups"]))
    print("ARIA_TRACKS",dict(collections.Counter(t["status"] for t in tracks)),dict(collections.Counter(t.get("name_source","unmatched") for t in tracks)))
    print("ARIA_GROUPS",dict(counts),"candidates",sum(len(a["groups"]) for a in albums))
    (tmp/"evidence.json").write_text(json.dumps(dict(proof=proof,albums=albums)))
