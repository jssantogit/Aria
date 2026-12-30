"""Bounded, private coverage report. A link by itself is not a popularity observation."""
import json,os,sqlite3,sys,time
from pathlib import Path
from collections import Counter
root=Path(os.environ["RUNNER_TEMP"])
def read(name):return json.loads((root/name).read_bytes())
sample=read("genre-sample.json")
pool={row["identity"]["id"]:row for route,pages in sample["pages"].items() if route.endswith("/tracks")
      for page in pages for row in page["rows"] if row["identity"]["namespace"]=="musicbrainz_recording"}
db=sqlite3.connect((root/"reference-links-candidate.sqlite").as_uri()+"?mode=ro",uri=True)
links={source:{} for source in ("spotify","ams","youtube_music")}
for rid in sorted(pool):
    for provider,ident in db.execute("SELECT provider,native_id FROM candidate_links WHERE kind='recording' AND mbid=?",(rid,)):
        if ident in links[provider]:raise ValueError("ambiguous native ID")
        links[provider][ident]=rid
country=read("countries.json")
if country["generation"]!=sample["generation"] or country["genre_pin"]!=sample["pins"]["genre"]:
    raise ValueError("artist proof lineage")
credits=country["proofs"]
artists={}
for source in ("ams","youtube_music"):
    artists[source]={}
    for rid in links[source].values():
        if rid not in credits:continue
        aid=credits[rid]["artist"]
        match=db.execute("SELECT native_id FROM candidate_links WHERE kind='artist' AND mbid=? AND provider=?",(aid,source)).fetchone()
        if match:artists[source][match[0]]=aid
db.close()
if sys.argv[1]=="prepare":
    print("EXACT_LINKS",len(pool),{k:len(v) for k,v in links.items()})
    (root/"native-input.json").write_text(json.dumps({"spotify":sorted(links["spotify"]),**{k:sorted(v) for k,v in artists.items()}}))
    sys.exit(0)
baseline=read("genre-sample.json.popularity.json")
if baseline["generation"]!=sample["generation"] or baseline["genre_pin"]!=sample["pins"]["genre"]:
    raise ValueError("sample lineage")
rows={r["recording_mbid"]:r.copy() for r in baseline["rows"]}
if not set(rows)<=pool.keys():raise ValueError("sample mismatch")
data=read("native-output.json")
print("NATIVE_PROBES",{k:v for k,v in data.items() if k not in ("rows","artist_rows")})
raw=Counter();matches=Counter();measured=Counter();rejected=Counter()
def fold(x):return " ".join(x.casefold().split())
for item in data["rows"]:
    src=item["provider"]
    raw[src]+=1
    rid=links[src].get(item["id"])
    if not rid:continue
    matches[src]+=1
    ref=pool[rid]
    if fold(item["title"])!=fold(ref["title"]):rejected["title"]+=1;continue
    if not item.get("duration") or not ref.get("duration_ms") or abs(item["duration"]-ref["duration_ms"])>2000:rejected["duration"]+=1;continue
    if src=="spotify":
        if type(item.get("plays"))!=int or item["plays"]<0:rejected["missing_plays"]+=1;continue
        key,value="spotify_plays",item["plays"]
    else:
        if not 1<=item["position"]<=item["size"] or item["size"]<2:continue
        key="ams" if src=="ams" else "ytm"
        value=dict(position=item["position"],size=item["size"],market="BR",chart=src+"_top_songs_br")
    dest=rows.setdefault(rid,dict(recording_mbid=rid))
    if key in dest:raise ValueError("duplicate popularity observation")
    dest[key]=value
    measured[src]+=1
for k in links:print("PROVIDER",k,"rows",raw[k],"id_matches",matches[k],"measured",measured[k])
print("EXCLUSIONS",dict(rejected))
print("COVERAGE",len(pool),len(baseline["rows"]),len(rows),"multiple",sum(len(v)>2 for v in rows.values()))
# Artist-relative positions do not qualify for a national chart.
relative={}
for item in data["artist_rows"]:
    src=item["provider"]
    rid=links[src].get(item["id"])
    if not rid or rid not in credits or credits[rid]["artist"]!=artists[src].get(item["artist"]):continue
    ref=pool[rid]
    if fold(item["title"])!=fold(ref["title"]):continue
    if not ref.get("duration_ms") or abs(item["duration"]-ref["duration_ms"])>2000:continue
    if not 1<=item["position"]<=item["size"] or item["size"]<2:continue
    dest=relative.setdefault(rid,dict(recording_mbid=rid,artist_mbid=credits[rid]["artist"]))
    dest.setdefault(src,dict(position=item["position"],size=item["size"],market="BR"))
for k in artists:
    print("ARTIST_TOP",k,"candidates",len(artists[k]),"returned",sum(i["provider"]==k for i in data["artist_rows"]),
          "verified",sum(k in v for v in relative.values()))
merged=dict(baseline,artist_relative=list(relative.values()),rows=list(rows.values()),native_observed_at=int(time.time()))
(root/"combined.json").write_text(json.dumps(merged,sort_keys=True))
