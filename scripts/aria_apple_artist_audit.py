"""Read-only attrition audit. Alternative relations never enter the catalog."""
import collections, json, os, shutil, sqlite3
from pathlib import Path
from aria_reference_link_inventory import (rows, tables, exact_native, ident, boolean,
    require, VIDEO, APPLE_ARTIST, relation_allowed, decode_text, init, summarize)

root=Path(os.environ["RUNNER_TEMP"])
work=root/"reference-links"
scratch=work/"diagnostics"
scratch.mkdir()
names={"artist","l_artist_url","link","link_type","link_attribute","link_attribute_type","url"}
for name,stream in tables(work/"mbdump.tar.bz2",names):
    with (scratch/name).open("wb") as f:shutil.copyfileobj(stream,f,1<<20)
require(all((scratch/name).is_file() for name in names),"artist source missing")
db=sqlite3.connect(":memory:")
init(db)
artists={}
counts=collections.Counter()
for r in rows(scratch,"url"):
    if b"apple.com/" not in r[2] or b"/artist/" not in r[2]:continue
    native=exact_native(r[2])
    if native and native[:2]==("artist","ams"):
        artists[ident(r[0])]=native[2]
    else:counts["unparsed_artist_url"]+=1
counts["parsed_urls"]=len(artists)
edges=collections.defaultdict(list)
for r in rows(scratch,"l_artist_url"):
    url=ident(r[3])
    if url not in artists:continue
    counts["relations"]+=1
    if int(r[4])!=0:
        counts["pending"]+=1
        continue
    edges[ident(r[1])].append((ident(r[2]),artists[url]))
types={ident(r[0]):(r[3].decode("ascii"),decode_text(r[6]),boolean(r[12]))
       for r in rows(scratch,"link_type") if r[4:6]==[b"artist",b"url"]}
video={ident(r[0]) for r in rows(scratch,"link_attribute_type") if r[4].decode("ascii")==VIDEO}
require(len(video)==1,"video type missing")
excluded={ident(r[0]) for r in rows(scratch,"link_attribute") if ident(r[1]) in video and ident(r[0]) in edges}
by_type=collections.Counter()
for r in rows(scratch,"link"):
    lid=ident(r[0])
    if lid not in edges:continue
    gid,label,deprecated=types[ident(r[1])]
    reason=("ended" if boolean(r[10]) else "video" if lid in excluded else
            "deprecated" if deprecated else "accepted" if relation_allowed("artist","ams",gid) else "other_type")
    batch=edges.pop(lid)
    counts[reason]+=len(batch)
    by_type[(gid,label,reason)]+=len(batch)
    if reason in ("accepted","other_type"):
        db.executemany("INSERT OR IGNORE INTO raw_links VALUES ('artist',?,'ams',?,?)",
                       ((entity,native,gid) for entity,native in batch))
require(not edges and counts["relations"]==sum(counts[k] for k in
        ("pending","ended","video","deprecated","accepted","other_type")),"unaccounted artist links")
print("ATTRITION",dict(counts),flush=True)
for (gid,label,reason),n in by_type.most_common():
    print("APPLE_RELATION",gid,label,reason,n,flush=True)
wanted={x[0] for x in db.execute("SELECT DISTINCT entity FROM raw_links")}
db.executemany("INSERT INTO entity_keys VALUES ('artist',?,?)",
    ((ident(r[0]),r[1].decode("ascii")) for r in rows(scratch,"artist") if ident(r[0]) in wanted))
sample=json.loads((root/"baseline/coverage.json").read_text())["rows"]
require(len({r["mbid"] for r in sample})==len(sample)==1600,"sample mismatch")
def measure(extra):
    probe=sqlite3.connect(":memory:")
    init(probe)
    probe.executemany("INSERT INTO entity_keys VALUES (?,?,?)",db.execute("SELECT * FROM entity_keys"))
    probe.executemany("INSERT INTO raw_links VALUES (?,?,?,?,?)",db.execute(
        "SELECT * FROM raw_links WHERE rel_type IN (?,?)",(APPLE_ARTIST,extra)))
    totals=summarize(probe)["artist"]
    ids={x[0] for x in probe.execute("SELECT mbid FROM candidate_links")}
    probe.close()
    return dict(extra=extra,unique=len(ids),sample_apple=sum(r["mbid"] in ids for r in sample),
        sample_multi=sum(len(set(r["providers"])|({"ams"} if r["mbid"] in ids else set()))>=2 for r in sample),
        entity_conflicts=totals["entity_provider_conflicts"],reverse_conflicts=totals["reverse_conflicts"])
variants=[measure(None)]+[measure(gid) for (gid,label,reason),n in by_type.most_common() if reason=="other_type" and n>=100]
for v in variants:print("SHADOW_ONLY",json.dumps(v),flush=True)
Path("apple-audit.json").write_text(json.dumps(dict(snapshot=(work/"snapshot.txt").read_text().strip(),
    public_admission=False,counts=counts,relations=[[*k,n] for k,n in by_type.most_common()],variants=variants)))
