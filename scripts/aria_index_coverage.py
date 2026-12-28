"""Offline link inventory joined to a reproducible, genre-balanced signed sample."""
from collections import Counter
from pathlib import Path
import hashlib,json,os,sqlite3,random,base64,time
from aria_index_static_channel_publish import (api,REPO,CHANNEL,configure_key,decode_envelope,
    RangeTransport,asset_bytes,MAX_ROOT,verify_sig)
from aria_index_static_v2 import get_page,PAGE
from aria_source_index import digest,require

base=Path(os.environ["RUNNER_TEMP"])
out=Path("coverage")
out.mkdir(exist_ok=True)
dbfile,=(base/"inventory").rglob("reference-links-candidate.sqlite")
pin=digest(dbfile)
require(pin=="81ce3a87a17e53f0d7e0eed73f39839cdb780d71e5f0b9e2a5316f6d4a7f3d82","inventory mismatch")
db=sqlite3.connect(dbfile.as_uri()+"?mode=ro&immutable=1",uri=True)
# Build a bidirectional research index including only conflict-free multi-source rows.
dest=sqlite3.connect(out/"artist-candidates.sqlite")
dest.executescript("""CREATE TABLE candidates(mbid TEXT,provider TEXT,native_id TEXT,
 PRIMARY KEY(mbid,provider),UNIQUE(provider,native_id)) WITHOUT ROWID;
 CREATE TABLE provenance(inventory_sha256 TEXT,public_admission INTEGER CHECK(public_admission=0));""")
dest.execute("INSERT INTO provenance VALUES (?,0)",(pin,))
dest.executemany("INSERT INTO candidates VALUES (?,?,?)",db.execute("""
 SELECT l.mbid,l.provider,l.native_id FROM candidate_links l JOIN candidate_agreement a USING(kind,mbid)
 WHERE l.kind='artist' AND a.independent_links>=2"""))
dest.commit()
n=dest.execute("SELECT count(distinct mbid) FROM candidates").fetchone()[0]
require(n==28053 and dest.execute("PRAGMA integrity_check").fetchone()[0]=="ok","candidate count or integrity")
dest.close()
print("BATCH_CANDIDATES",n,flush=True)

public,_=configure_key(base/"verify")
env=base/"channel.json"
env.write_bytes(base64.b64decode(api(f"repos/{REPO}/contents/{CHANNEL}?ref=main")["content"]))
channel=decode_envelope(env,public)
require(channel["schema"]==2 and channel["scope"]=="aria_static_channel_v2","channel")
pin2=channel["families"]["genre"]
raw=asset_bytes(pin2["root"]["id"],MAX_ROOT)
verify_sig(raw,asset_bytes(pin2["signature"]["id"],80),public)
root=json.loads(raw)
require(hashlib.sha256(raw).hexdigest()==pin2["root_sha256"] and root["generation"]==channel["generation"] and root["provenance"]["family"]=="genre","genre root")
transport=RangeTransport(os.environ["GH_TOKEN"])
reader=transport.reader(pin2["packs"])
def page(route,i):
    cursor=None if not i else dict(generation=root["generation"],route=route,page=i)
    for attempt in range(3):
        try:return get_page(None,root,route,cursor,reader)
        except OSError:
            if attempt==2:raise
            time.sleep(2**attempt)

labels=channel["genre_routes"]
preferred="rock|metal|pop|jazz|classical|hip hop|electronic|soul|reggae|country|folk|punk|blues|k-pop|j-pop|v-pop|samba|mpb|bossa nova|latin|afrobeats|progressive metal|technical death metal|vocal jazz|djent|thrash metal|indie rock|house|ambient|techno|funk|r&b|disco|synthpop|alternative rock|black metal".split("|")
rng=random.Random(20261228)
extra=sorted(set(labels)-set(preferred))
rng.shuffle(extra)
seen=set()
used=set()
rows=[]
stats={}
for label in preferred+extra:
    if len(stats)>=32 and len(rows)>=1200:break
    segment=labels.get(label)
    if not segment or segment in used:continue
    used.add(segment)
    route="genre/"+segment+"/artists"
    first=page(route,0)
    if first["total"]<25:continue
    pages=(first["total"]+PAGE-1)//PAGE
    start=rng.randrange(pages)
    counts=Counter()
    for offset in range(min(3,pages)):
        i=(start+offset)%pages
        block=first if not i else page(route,i)
        for row in block["rows"]:
            ref=row["identity"]
            require(ref["namespace"]=="musicbrainz_artist","artist identity")
            uid=ref["id"]
            if uid in seen:continue
            seen.add(uid)
            links=[r[0] for r in db.execute("SELECT provider FROM candidate_links WHERE kind='artist' AND mbid=? ORDER BY provider",(uid,))]
            conflict=bool(db.execute("SELECT 1 FROM entity_conflicts WHERE kind='artist' AND mbid=? LIMIT 1",(uid,)).fetchone())
            key="multi" if len(links)>=2 else "single" if links else "no_eligible_link"
            counts[key]+=1
            rows.append(dict(genre=label,mbid=uid,providers=links,entity_conflict=conflict,category=key,page=i))
            if sum(counts.values())>=50:break
        if sum(counts.values())>=50:break
    if counts:
        stats[label]=dict(counts)
        print("STRATUM",label,dict(counts),flush=True)
require(len(seen)==len(rows)>=1000,"insufficient unique artists")
summary=dict(generation=root["generation"],genre_root=pin2["root_sha256"],inventory=pin,seed=20261228,
    unique=len(rows),strata=len(stats),counts=dict(Counter(r["category"] for r in rows)),
    combinations=dict(Counter("+".join(r["providers"]) or "none" for r in rows)),
    entity_conflicts=sum(r["entity_conflict"] for r in rows),batch_candidates=n,
    public_admission=False,http206=transport.calls,bytes=transport.bytes)
print("COVERAGE",json.dumps(summary))
(out/"coverage.json").write_text(json.dumps(dict(summary=summary,strata=stats,rows=rows),ensure_ascii=False))
