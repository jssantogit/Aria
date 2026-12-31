#!/usr/bin/env python3
"""Bounded, live source comparison. Never treat a nomination as a canonical match."""
import json, os, time, re, urllib.request, urllib.parse, urllib.error
from collections import Counter
from pathlib import Path

UA = "AriaGenreSourceProbe/1.0 (https://github.com/jssantogit/Aria)"
OUT = Path(os.environ["ARIA_GENRE_PROBE_OUT"])
OUT.mkdir(parents=True, exist_ok=True)
stats = Counter()
candidates = []
artists = {}
albums = {}
SAMPLES = {
    "progressive metal": [("Dream Theater","Under a Glass Moon"),("Opeth","By the Pain I See in Others"),("Tool","The Pot"),("Ayreon","Across the Rainbow Bridge"),("VOLA","Audiotree From Nothing"),("Nospūn","Ozai"),("Haken","Cockroach King")],
    "thrash metal": [("Metallica","Orion"),("Anthrax","Bring the Noise"),("Megadeth","Holy Wars... The Punishment Due")],
    "djent": [("Meshuggah","Bleed"),("Periphery","Marigold"),("TesseracT","King")],
    "v-pop": [("Sơn Tùng M-TP","Hãy Trao Cho Anh"),("Mỹ Tâm","Ước Gì")],
    "k-pop": [("NewJeans","Supernatural")],
}

def key(s):
    import unicodedata
    return " ".join(unicodedata.normalize("NFKC",s or "").casefold().split())

def get(label, base, params=None, secret=None):
    url=base+("?" + urllib.parse.urlencode(params) if params else "")
    headers={"User-Agent":UA,"Accept":"application/json"}
    if secret: headers["Authorization"]="Discogs token="+secret
    start=time.monotonic()
    try:
        with urllib.request.urlopen(urllib.request.Request(url,headers=headers),timeout=12) as response:
            raw=response.read(4_000_001)
            if len(raw)>4_000_000: raise ValueError("response too large")
            data=json.loads(raw)
            stats[label+".http200"]+=1
            return data
    except urllib.error.HTTPError as e:
        stats[label+".http"+str(e.code)]+=1
    except Exception as e:
        stats[label+"."+type(e).__name__]+=1
    finally:
        stats[label+".ms"]+=int((time.monotonic()-start)*1000)
    return None

def mb(path,params):
    time.sleep(1.25)
    return get("mb","https://musicbrainz.org/ws/2/"+path,{"fmt":"json",**params}) or {}

def apple_links(relations,kind):
    ids=set()
    for rel in relations or []:
        if rel.get("ended") is True: continue
        u=urllib.parse.urlsplit(rel.get("url",{}).get("resource",""))
        if u.scheme!="https" or u.hostname not in ("music.apple.com","itunes.apple.com") or u.username: continue
        path=u.path.split("/")
        query=urllib.parse.parse_qs(u.query)
        if kind=="song" and "album" in path:
            values=query.get("i",[])
        elif kind=="artist" and "artist" in path or kind=="album" and "album" in path and "i" not in query:
            values=[path[-1].removeprefix("id")]
        elif kind=="song" and "song" in path:
            values=[path[-1].removeprefix("id")]
        else: continue
        ids.update(v for v in values if re.fullmatch(r"[1-9][0-9]{0,11}",v))
    return sorted(ids)

def nominate(source,kind,musicbrainz_id,ids,title,artist="",isrc="",duration=0,genre=""):
    valid=set(str(i) for i in ids if re.fullmatch(r"[1-9][0-9]{0,11}",str(i)))
    if not valid: return
    stats[source+".nominated"]+=1
    for id in sorted(valid)[:3]:
        candidates.append(dict(source=source,kind=kind,mbid=musicbrainz_id,id=id,title=title,artist=artist,isrc=isrc,duration=duration or 0,genre=genre))

def find_labs_ids(value):
    # Report only known semantic ID fields; do not guess from arbitrary integers.
    if isinstance(value,list):
        return [i for x in value for i in find_labs_ids(x)]
    if isinstance(value,dict):
        result=[]
        for field,v in value.items():
            if field in ("apple_music_id","apple_music_ids","apple_music_track_id","apple_music_track_ids","apple_track_ids","apple_id","track_id","trackId","apple_music_recording_id"):
                if isinstance(v,(str,int)): result.append(v)
                elif isinstance(v,list): result.extend(x for x in v if isinstance(x,(str,int)))
            elif isinstance(v,(dict,list)): result.extend(find_labs_ids(v))
        return result
    return []

def credit(row): return "".join(x.get("name",x.get("artist",{}).get("name",""))+x.get("joinphrase","") for x in row.get("artist-credit",[]))

def checkpoint():
    (OUT/"nominations.json").write_text(json.dumps(candidates,ensure_ascii=False),encoding="utf-8")
    (OUT/"aggregate.json").write_text(json.dumps(dict(stats),indent=2),encoding="utf-8")

for genre,tracks in SAMPLES.items():
    for artist,title in tracks:
        stats["sample.recordings"]+=1
        rows=mb("recording",{"query":'recording:"'+title.replace('"','')+'" AND artist:"'+artist.replace('"','')+'"',"limit":10}).get("recordings",[])
        exact=[x for x in rows if key(x.get("title"))==key(title) and key(credit(x))==key(artist)]
        if not exact:
            stats["mb.exact_missing"]+=1
            continue
        # Multiple MB recording variants are ambiguous; do not attribute a random edition.
        ids={x["id"] for x in exact}
        if len(ids)!=1:
            stats["mb.ambiguous"]+=1
            # Retain artist discovery independently of recording edition ambiguity.
            for x in exact:
                for a in x.get("artist-credit",[]):
                    if key(a.get("name"))==key(artist) and a.get("artist",{}).get("id"):
                        artists[a["artist"]["id"]]=(artist,genre)
            continue
        row=exact[0]
        id=row["id"]
        detail=mb("recording/"+id,{"inc":"isrcs+url-rels+artist-credits+releases"})
        if detail.get("id")!=id: continue
        isrcs=detail.get("isrcs",[])
        isrc=isrcs[0] if len(isrcs)==1 else ""
        candidates.append(dict(source="baseline",kind="song",mbid=id,id="",title=title,artist=artist,isrc=isrc,duration=detail.get("length") or 0,genre=genre))
        nominate("mb_recording_link","song",id,apple_links(detail.get("relations"),"song"),title,artist,isrc,detail.get("length"),genre)
        labs=get("labs_mbid","https://labs.api.listenbrainz.org/apple-music-id-from-mbid/json",{"recording_mbid":id})
        if labs is not None:
            nominate("labs_mbid","song",id,find_labs_ids(labs),title,artist,isrc,detail.get("length"),genre)
            if not find_labs_ids(labs): stats["labs_mbid.no_recognized_id"]+=1
        matching_artists=[x.get("artist",{}) for x in detail.get("artist-credit",[]) if key(x.get("name"))==key(artist)]
        if len(matching_artists)==1:
            a=matching_artists[0]
            if a.get("id"): artists[a["id"]]=(artist,genre)
        releases=[x for x in detail.get("releases",[]) if x.get("status")=="Official" and x.get("id") and x.get("title")]
        if releases:
            chosen=releases[0]
            release=mb("release/"+chosen["id"],{"inc":"url-rels+artist-credits+release-groups"})
            if release.get("id")==chosen["id"] and key(credit(release))==key(artist):
                nominate("mb_release_link","album",chosen["id"],apple_links(release.get("relations"),"album"),release.get("title",""),artist,genre=genre)
                group=release.get("release-group",{})
                if group.get("id") and group.get("title"):
                    albums[group["id"]]=(group["title"],artist,genre)
                labs2=get("labs_metadata","https://labs.api.listenbrainz.org/apple-music-id-from-metadata/json",{"artist_name":artist,"release_name":release.get("title",""),"track_name":title})
                if labs2 is not None: nominate("labs_metadata","song",id,find_labs_ids(labs2),title,artist,isrc,detail.get("length"),genre)
        checkpoint()

for id,(name,genre) in artists.items():
    row=mb("artist/"+id,{"inc":"url-rels+genres"})
    if row.get("id")==id:
        nominate("mb_artist_link","artist",id,apple_links(row.get("relations"),"artist"),name,genre=genre)
    checkpoint()

# Exact MBID -> Wikidata Apple Music ID. Also count independent artist genre evidence.
if artists:
    query='SELECT ?mbid ?apple (COUNT(DISTINCT ?genre) AS ?genreCount) WHERE { VALUES ?mbid { '+ " ".join(json.dumps(x) for x in artists)+' } ?artist wdt:P434 ?mbid; wdt:P2850 ?apple. OPTIONAL {?artist wdt:P136 ?genre.} } GROUP BY ?mbid ?apple'
    data=get("wikidata_crosswalk","https://query.wikidata.org/sparql",{"query":query,"format":"json"}) or {}
    for row in data.get("results",{}).get("bindings",[]):
        mbid=row["mbid"]["value"]
        if mbid in artists:
            name,genre=artists[mbid]
            nominate("wikidata_artist","artist",mbid,[row["apple"]["value"]],name,genre=genre)
    checkpoint()

if albums:
    query='SELECT ?mbid ?apple WHERE { VALUES ?mbid { '+" ".join(json.dumps(x) for x in albums)+' } ?album wdt:P436 ?mbid; wdt:P2281 ?apple. }'
    data=get("wikidata_album","https://query.wikidata.org/sparql",{"query":query,"format":"json"}) or {}
    for row in data.get("results",{}).get("bindings",[]):
        mbid=row["mbid"]["value"]
        if mbid in albums:
            title,artist,genre=albums[mbid]
            nominate("wikidata_album","album",mbid,[row["apple"]["value"]],title,artist,genre=genre)
    checkpoint()

# Use only a configured existing Discogs credential. Record coverage counts,
# not raw restricted content or bulk API copies.
token=os.environ.get("ARIA_DISCOGS_TOKEN","")
if token:
    for genre in ("Progressive Metal","Thrash","Djent","V-pop"):
        data=get("discogs","https://api.discogs.com/database/search",{"type":"master","style":genre,"per_page":10,"page":1},token) or {}
        stats["discogs."+genre+".results"]=int(data.get("pagination",{}).get("items",0))
        stats["discogs."+genre+".sample_rows"]=len(data.get("results",[]))
        for row in data.get("results",[])[:5]:
            title=row.get("title","")
            if " - " not in title: continue
            artist, album=title.split(" - ",1)
            stats["discogs."+genre+".crosswalk_attempts"]+=1
            matches=mb("release-group",{"query":'releasegroup:"'+album.replace('"','')+'" AND artist:"'+artist.replace('"','')+'"',"limit":10}).get("release-groups",[])
            exact={x["id"] for x in matches if key(x.get("title"))==key(album) and key(credit(x))==key(artist)}
            if len(exact)==1: stats["discogs."+genre+".unique_mb_matches"]+=1
else: stats["discogs.no_configured_token"]+=1
checkpoint()
print(json.dumps(dict(stats),indent=2))
