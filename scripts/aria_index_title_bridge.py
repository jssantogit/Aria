#!/usr/bin/env python3
"""Study deterministic title matching inside verified artist identity.
No media, genre inheritance, name-only grants or production provider IDs."""
import argparse,collections,difflib,json,re,sqlite3
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_catalog_matching import fold,normalized_isrc
ALBUM_HEADER=re.compile(r"^(?:\d+(?:st|nd|rd|th)\s+)?(?:mini album|single album|ep|album)\s+")
VERSION=re.compile(r"\b(?:live|remix|remaster(?:ed)?|acoustic|instrumental|demo|karaoke|radio edit|extended (?:mix|version)|clean|explicit|sped up|slowed|mono|stereo|alternate take)\b")
def normalized_title(title,artist,album=False):
    text=fold(title);prefix=fold(artist)
    # Strip only repeated complete artist tokens, not arbitrary substring, and
    # preserve eponymous works when nothing would remain.
    while prefix and text.startswith(prefix+" "):
        remaining=text[len(prefix):].strip()
        if not remaining:break
        text=remaining
    if album:
        header=ALBUM_HEADER.match(text)
        if header and text[header.end():].strip():text=text[header.end():].strip()
    return text
def version_markers(title):
    return set(VERSION.findall(fold(title)))
def strict_duration(a,b,window):
    try:return int(a)>0 and int(b)>0 and abs(int(a)-int(b))<=window
    except (TypeError,ValueError):return False
def choose(song,candidates,artist,album,local_isrc_owners,identity_native):
    t=normalized_title(song.get("title"),artist);code=normalized_isrc(song.get("isrc"))
    if not t:return "missing_title",None,False
    good=[];conflicts=0;duration_rejects=0
    for row in candidates:
        mbtitle=row["title"]
        mt=normalized_title(mbtitle,artist)
        if not mt:continue
        exact=t==mt
        # Approximation is never applied to version markers or short titles.
        approximate=(not exact and min(len(t),len(mt))>=8 and not version_markers(t) and not version_markers(mt)
                     and difflib.SequenceMatcher(None,t,mt,autojunk=False).ratio()>=.92)
        if not exact and not approximate:continue
        if version_markers(t)!=version_markers(mt):continue
        if not strict_duration(song.get("duration_ms"),row["duration"],1000 if approximate else 2000):
            duration_rejects+=1;continue
        isrcs=row["isrcs"]
        if code and isrcs and code not in isrcs:conflicts+=1;continue
        same_album=bool(album) and any(normalized_title(a,artist,True)==normalized_title(album,artist,True) for a in row["albums"])
        isrc_hit=bool(code and code in isrcs)
        if approximate and not same_album:continue
        rank=(3 if isrc_hit else 2 if exact and same_album else 1 if exact else 0)
        good.append((rank,row,same_album,isrc_hit,exact))
    if not good:
        return ("isrc_conflict" if conflicts else "duration_mismatch" if duration_rejects else "no_title_candidate"),None,False
    best=max(x[0] for x in good)
    winners=[x for x in good if x[0]==best]
    if len({w[1]["mbid"] for w in winners})!=1:return "ambiguous",None,False
    _,row,same_album,isrc_hit,exact=winners[0]
    normalized_gain=fold(song.get("title"))!=fold(row["title"]) and exact
    if isrc_hit:
        # The selected snapshot projection is not the entire global ISRC corpus.
        status="isrc_metadata_candidate" if local_isrc_owners.get(code,0)==1 else "isrc_collision"
    elif exact and same_album:status="title_album_duration_candidate"
    elif exact:status="title_duration_candidate"
    else:status="approximate_album_duration_candidate"
    if not identity_native:status="artist_name_scope_"+status
    return status,row,normalized_gain
def run(db,report):
    discography=db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='disc_seed'").fetchone() is not None
    prefix='disc_' if discography else 'full_'
    group_links='disc_group_recording' if discography else 'full_recording_group'
    seed_by_apple={a:(m,n) for a,m,n in db.execute("""SELECT p.apple_id,p.mbid,a.name FROM verified_provider p JOIN artist_metadata a ON a.mbid=p.mbid
         WHERE p.kind='artist' AND p.storefront='br'""")}
    require(len(seed_by_apple)==4587,"verified artist inputs")
    albums={x["apple_id"]:x for x in report["albums"]}
    nominations=collections.defaultdict(set)
    for page in report["artist_pages"]:
        require(page["artist_id"] in seed_by_apple,"unverified artist seed")
        for aid in page["album_ids"]:nominations[aid].add(page["artist_id"])
    prior={i:m for i,m in db.execute("SELECT apple_id,mbid FROM verified_provider WHERE kind='recording' AND storefront='br'")}
    tracks={};duplicate_conflicts=set()
    for t in report["tracks"]:
        sid=t["apple_id"]
        if sid in tracks and any(tracks[sid].get(k)!=t.get(k) for k in ("title","credit","duration_ms","isrc","artist_id")):duplicate_conflicts.add(sid)
        tracks.setdefault(sid,t)
    scopes={}
    for sid,t in tracks.items():
        if sid in duplicate_conflicts:continue
        native=t.get("artist_id")
        if native:
            if native in seed_by_apple:scopes[sid]=(native,True)
            continue
        possible={a for a in nominations[t["observed_album_id"]] if fold(seed_by_apple[a][1])==fold(t.get("credit"))}
        if len(possible)==1:scopes[sid]=(next(iter(possible)),False)
    candidates={};all_local_isrcs={}
    for code in {normalized_isrc(t.get("isrc")) for t in tracks.values()}-{None}:
        # One local join over selected tracks; no claims of global uniqueness.
        all_local_isrcs[code]=0
    # full_isrc PK is recording,isrc; scan once for observed ISRCs.
    for rec,code in db.execute(f"SELECT recording,isrc FROM {prefix}isrc"):
        if code in all_local_isrcs:all_local_isrcs[code]+=1
    byartist=collections.defaultdict(list)
    for sid,(artist,native) in scopes.items():byartist[artist].append(sid)
    for artist,ids in byartist.items():
        mbid,name=seed_by_apple[artist]
        records={}
        for rid,guid,title,credit,duration in db.execute(f"""SELECT DISTINCT r.id,r.mbid,r.title,c.name,r.duration_ms
             FROM {prefix}artist a JOIN {prefix}credit_artist ca ON ca.artist=a.id AND ca.position=0
             JOIN {prefix}credit c ON c.id=ca.credit AND c.expected_artists=1 JOIN {prefix}recording r ON r.credit_id=c.id WHERE a.mbid=?""",(mbid,)):
            records[rid]={"mbid":str(UUID(bytes=guid)),"title":title,"credit":credit,"duration":duration,"isrcs":set(),"albums":set()}
        # Obtain full album/ISRC evidence only for scoped artist recordings.
        for rid,grouptitle in db.execute(f"""SELECT r.id,g.title FROM {prefix}artist a JOIN {prefix}credit_artist ca ON ca.artist=a.id AND ca.position=0
          JOIN {prefix}credit c ON c.id=ca.credit AND c.expected_artists=1 JOIN {prefix}recording r ON r.credit_id=c.id
          JOIN {group_links} l ON l.recording=r.id JOIN {prefix}group g ON g.id=l.release_group WHERE a.mbid=?""",(mbid,)):
            records[rid]["albums"].add(grouptitle)
        for rid,code in db.execute(f"""SELECT r.id,i.isrc FROM {prefix}artist a JOIN {prefix}credit_artist ca ON ca.artist=a.id AND ca.position=0
          JOIN {prefix}credit c ON c.id=ca.credit AND c.expected_artists=1 JOIN {prefix}recording r ON r.credit_id=c.id
          JOIN {prefix}isrc i ON i.recording=r.id WHERE a.mbid=?""",(mbid,)):
            records[rid]["isrcs"].add(code)
        exact_index=collections.defaultdict(list)
        for row in records.values():exact_index[normalized_title(row["title"],name)].append(row)
        for sid in ids:
            t=tracks[sid];aid=t["observed_album_id"];album=albums.get(aid,{}).get("title")
            title=normalized_title(t.get("title"),name)
            # Look at exact titles first. When exact candidates disagree on
            # edition/ISRC/duration don't fall through to a fuzzy substitute.
            pool=exact_index.get(title)
            status,row,gain=choose(t,pool if pool else list(records.values()),name,album,all_local_isrcs,scopes[sid][1])
            candidates[sid]=(status,row,gain)
    receipts=[];statuses=collections.Counter();matches=set();verified_overlap=0;gain=0;native_scoped=0
    for sid,t in tracks.items():
        if sid in duplicate_conflicts:status,row,g="conflicting_track_metadata",None,False
        elif sid not in candidates:status,row,g="artist_identity_unresolved",None,False
        else:status,row,g=candidates[sid]
        if sid in scopes and scopes[sid][1]:native_scoped+=1
        result={"apple_id":sid,"status":status,"native_artist_scope":bool(sid in scopes and scopes[sid][1]),"prefix_normalization_gain":g}
        if row:
            result["candidate_mbid"]=row["mbid"]
            matches.add(row["mbid"]);gain+=int(g)
            if sid in prior:
                result["prior_exact_identity_agrees"]=str(UUID(bytes=prior[sid]))==row["mbid"]
                verified_overlap+=int(result["prior_exact_identity_agrees"])
        statuses[status]+=1;receipts.append(result)
    return {"scope":"artist_scoped_title_matching_review_only","summary":{"observed_track_ids":len(tracks),"native_artist_scoped":native_scoped,"name_only_scoped":len(scopes)-native_scoped,"status_counts":dict(statuses),"distinct_candidate_mbids":len(matches),"prefix_normalization_gain":gain,"previous_exact_agreement":verified_overlap},"rows":receipts}
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","report","output"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.manifest);r=read(a.report)
    require(m["scope"] in {"expanded_unified_offline_candidate_not_production","expanded_unified_discographies_offline_candidate_not_production"} and digest(a.database)==m["database_sha256"] and r["scope"]=="ams_br_discography_metadata_coverage_only" and r["snapshot"]==m["snapshot"],"input scope")
    with sqlite3.connect(a.database.resolve().as_uri()+"?mode=ro&immutable=1",uri=True) as db:result=run(db,r)
    result["source_database_sha256"]=m["database_sha256"];result["source_report_sha256"]=digest(a.report)
    a.output.write_text(json.dumps(result,sort_keys=True)+"\n")
    print("ARIA_TITLE_MATCH_AUDIT",json.dumps(result["summary"],sort_keys=True))
if __name__=="__main__":main()
