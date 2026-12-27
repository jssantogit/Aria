"""Pilot 4: bounded, read-only investigation of the 119 absent ISRCs.
No identity promotion; retain conflicts and alternative-version qualifiers.
"""
from pathlib import Path
import collections, contextlib, hashlib, json, os, subprocess, tempfile, unicodedata, zipfile
from aria_index_static_projection import selected, NEEDED
from aria_source_index import read

ROOT=Path("index-ref/scripts")
TMP=Path(os.environ["RUNNER_TEMP"])
ARTIFACT=17998111317
ARTIFACT_SHA="239c15ddbaba59f1d616fa17066ff4e0ca274c610da7c2231c1c518cc1296b54"

def norm(value):
    raw=unicodedata.normalize("NFKC",value or "").casefold()
    return " ".join("".join(c if unicodedata.category(c)[0] in "LMNS" else " " for c in raw).split())

def verdict(rows):
    eligible=[r for r in rows if r["duration_ok"]]
    if not rows:return "no_title_credit_candidate"
    if not eligible:return "duration_missing_or_conflicting"
    if len(eligible)>1:return "ambiguous"
    return "candidate_other_isrc" if eligible[0]["codes"] else "candidate_no_isrc"

def controls():
    assert norm("Get Up (Live)")!=norm("Get Up")
    assert norm("GET—UP")==norm("get up")
    assert norm("한글")==norm("한글")
    base=dict(duration_ok=True,codes=[])
    assert verdict([])=="no_title_credit_candidate"
    assert verdict([dict(base,duration_ok=False)])=="duration_missing_or_conflicting"
    assert verdict([base])=="candidate_no_isrc"
    assert verdict([dict(base,codes=["USABC1234567"])])=="candidate_other_isrc"
    assert verdict([base,dict(base,codes=["USABC1234567"])])=="ambiguous"
    print("ARIA_PILOT4_CONTROLS 8 passed")

@contextlib.contextmanager
def source(key):
    NEEDED["four"]=(key,)
    with tempfile.TemporaryDirectory(dir=TMP) as td:
        db,meta,proof=selected(Path(td),"four",read(ROOT/"aria_index_full_package_pins.json"),read(ROOT/"aria_index_restore_proof_pins.json"))
        try:yield db,proof
        finally:db.close()

def main():
    controls()
    zip_path=TMP/"pilot4-pinned.zip"
    with zip_path.open("wb") as f:
        subprocess.run(["gh","api","repos/jssantogit/Aria/actions/artifacts/"+str(ARTIFACT)+"/zip"],stdout=f,check=True)
    assert hashlib.sha256(zip_path.read_bytes()).hexdigest()==ARTIFACT_SHA,"upstream artifact digest"
    with zipfile.ZipFile(zip_path) as z:
        assert z.namelist()==["evidence.json"],z.namelist()
        upstream=json.loads(z.read("evidence.json"))
    albums=upstream["albums"]
    tracks=[dict(t,genre=a["genre"],product=a["code"],album_title=a["title"],album_size=len(a["tracks"])) for a in albums for t in a["tracks"] if t["status"]=="missing"]
    assert len(tracks)==119 and len({t["isrc"] for t in tracks})==119
    titles={norm(t["title"]) for t in tracks}-{""}
    credits={norm(t["credit"]) for t in tracks}-{""}
    all_titles=collections.defaultdict(set)
    artist_aliases=collections.defaultdict(set)
    printed_credit=collections.defaultdict(set)
    with source("aliases") as (db,proof):
        assert proof==upstream["proof"]
        for k in titles:
            for rid, in db.execute("SELECT entity_id FROM aliases.mb_explicit_alias WHERE kind='recording' AND title_key=? AND ended=0",(k,)):
                all_titles[k].add(rid)
            for rid,cid in db.execute("SELECT recording,track_credit FROM aliases.mb_recording_edition_title WHERE title_key=?",(k,)):
                printed_credit[(k,rid)].add(cid)
        for k in credits:
            for artist, in db.execute("SELECT entity_id FROM aliases.mb_explicit_alias WHERE kind='artist' AND title_key=? AND ended=0",(k,)):
                artist_aliases[artist].add(k)
    print("ARIA_PILOT4_ALIAS_KEYS",len(titles),"explicit",sum(map(len,all_titles.values())),"printed",len(printed_credit))
    with source("base") as (db,proof):
        assert proof==upstream["proof"]
        credit_map=collections.defaultdict(set)
        for cid,name in db.execute("SELECT id,name FROM base.disc_credit"):
            key=norm(name)
            if key in credits:credit_map[cid].add(key)
        for artist,keys in artist_aliases.items():
            for cid, in db.execute("SELECT a.credit FROM base.disc_credit_artist a JOIN base.disc_credit c ON c.id=a.credit WHERE a.artist=? AND c.expected_artists=1",(artist,)):
                credit_map[cid].update(keys)
        credit_sigs=collections.defaultdict(set)
        for cid,keys in credit_map.items():
            sig=tuple(a for a, in db.execute("SELECT artist FROM base.disc_credit_artist WHERE credit=? ORDER BY position",(cid,)))
            if sig:
                for k in keys:credit_sigs[k].add(sig)
        pairs=collections.defaultdict(dict)
        def add(row,key,source,possible_credits=None):
            rid,mbid,title,cid,duration=row
            for ck in (credit_map.get(cid,set()) if possible_credits is None else possible_credits):
                if ck not in credits:continue
                pair=pairs[(key,ck)]
                if rid not in pair:
                    pair[rid]=dict(mbid=bytes(mbid).hex(),duration=duration,credit=cid,sources=set())
                pair[rid]["sources"].add(source)
        for cid in credit_map:
            for row in db.execute("SELECT id,mbid,title,credit_id,duration_ms FROM base.disc_recording WHERE credit_id=? AND is_video=0",(cid,)):
                key=norm(row[2])
                if key in titles:add(row,key,"canonical")
        for k,ids in all_titles.items():
            for rid in ids:
                row=db.execute("SELECT id,mbid,title,credit_id,duration_ms FROM base.disc_recording WHERE id=? AND is_video=0",(rid,)).fetchone()
                if row:add(row,k,"recording_alias")
        for (k,rid),cids in printed_credit.items():
            row=db.execute("SELECT id,mbid,title,credit_id,duration_ms FROM base.disc_recording WHERE id=? AND is_video=0",(rid,)).fetchone()
            if row:
                # Both printed and recording credits must support the query, not just the printed title.
                named=set().union(*(credit_map.get(cid,set()) for cid in cids)) & credit_map.get(row[3],set())
                add(row,k,"official_printed_title",named)
        print("ARIA_PILOT4_CREDIT_KEYS",len(credits),"credit_ids",len(credit_map),"credit_homonyms",sum(len(v)>1 for v in credit_sigs.values()))
        decisions=collections.Counter()
        by_genre=collections.defaultdict(collections.Counter)
        gain=collections.Counter()
        results=[]
        for t in tracks:
            k,ck=norm(t["title"]),norm(t["credit"])
            # Reconfirm absence in pinned global base. No empty result interpreted as new track.
            assert not db.execute("SELECT 1 FROM base.disc_isrc WHERE isrc=? LIMIT 1",(t["isrc"],)).fetchone()
            candidates=[]
            for rid,v in sorted(pairs.get((k,ck),{}).items()):
                codes=[s for s, in db.execute("SELECT isrc FROM base.disc_isrc WHERE recording=? ORDER BY isrc",(rid,))]
                duration_ok=bool(t["duration"] and v["duration"] and abs(t["duration"]-v["duration"])<=3000)
                candidates.append(dict(mbid=v["mbid"],duration_ok=duration_ok,duration_ms=v["duration"],codes=codes,sources=sorted(v["sources"])))
            status=verdict(candidates)
            if status.startswith("candidate_") and len(credit_sigs[ck])!=1:status="credit_identity_ambiguous"
            decisions[status]+=1
            by_genre[t["genre"]][status]+=1
            usable=[c for c in candidates if c["duration_ok"]]
            gain["any_compatible"]+=bool(usable)
            gain["alias_only_compatible"]+=bool(usable) and all("canonical" not in c["sources"] for c in usable)
            gain["single_track_product"]+=t["album_size"]==1
            # Candidates deliberately not labeled confirmed or written to the Index.
            results.append(dict(source=dict(t),status=status,candidates=candidates))
        assert sum(decisions.values())==119
        print("ARIA_PILOT4_RESULT",json.dumps(dict(decisions),sort_keys=True))
        print("ARIA_PILOT4_GENRE",json.dumps(by_genre,sort_keys=True))
        print("ARIA_PILOT4_GAIN",json.dumps(gain,sort_keys=True))
        (TMP/"pilot-four.json").write_text(json.dumps(dict(proof=proof,artifact_sha=ARTIFACT_SHA,scope="candidate_only",results=results)))
if __name__=="__main__":main()
