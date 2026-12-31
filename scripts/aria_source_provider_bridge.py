#!/usr/bin/env python3
"""Project exact identifier evidence for the precomputed review queue in one core archive scan.
No third-party requests, no media, no title-only identity. Scratch tables are never uploaded.
"""
import argparse,json,re,shutil,tempfile
from collections import defaultdict,Counter
from pathlib import Path
from urllib.parse import urlsplit,parse_qs
from uuid import UUID
from aria_source_index import digest,require,read,safe_text,guid
from aria_index_catalog_mb_evidence import decode_text
from aria_index_catalog_matching import normalized_isrc
from catalog_recording_tag_global_eligibility import tables,ident,boolean

SNAPSHOT="20261216-002810"
WIDTH={"recording":9,"artist":19,"artist_credit_name":5,"isrc":5,"url":5,"link":11,"link_type":16,"l_recording_url":9,"l_artist_url":9}
SPOOL={"artist_credit_name","isrc","link","l_recording_url","l_artist_url"}
def rows(f,name):
    for raw in f:
        p=raw.rstrip(b"\n").split(b"\t")
        require(len(p)==WIDTH[name],"schema width "+name)
        yield p
def apple_url(raw):
    try:
        p=urlsplit(decode_text(raw));parts=p.path.strip("/").split("/")
        if p.scheme not in {"https","http"} or p.hostname not in {"music.apple.com","itunes.apple.com"} or p.username or p.password or p.port:return None
        if len(parts)<3 or not re.fullmatch("[a-z]{2}",parts[0]):return None
        typ=parts[1];query=parse_qs(p.query);ids=query.get("i",[])
        if typ=="album" and len(ids)==1:kind,aid="recording",ids[0]
        elif typ=="song" and not ids:kind,aid="recording",parts[-1].removeprefix("id")
        elif typ=="artist" and not ids:kind,aid="artist",parts[-1].removeprefix("id")
        else:return None
        return (kind,aid) if re.fullmatch("[1-9][0-9]{0,11}",aid) else None
    except (ValueError,UnicodeError):return None
def queue_rows(q):
    require(q["schema"]==1 and q["scope"]=="precomputed_review_candidates_not_production" and q["snapshot"]==SNAPSHOT and q["base"]["generation"]==1797380890,"queue scope")
    require(len(q["rows"])==q["summary"]["queue_rows"] and len(q["rows"])<=100000,"queue count")
    recs={};leads=defaultdict(set)
    for r in q["rows"]:
        g,lead=r["mbid"],r["lead_mbid"]
        require(guid(g) and guid(lead) and r["status"]=="snapshot_review_candidate_not_runtime_admission" and r["genre_scope"]=="direct_recording_plus_official_release_group_positive_no_observed_negative" and type(r["votes"]) is int and r["votes"]>0,"row proof")
        old=recs.setdefault(g,{"lead":lead,"routes":{}})
        require(old["lead"]==lead,"conflicting lead")
        route=old["routes"].setdefault(r["exact_tag"],{"votes":r["votes"],"sources":set()})
        require(route["votes"]==r["votes"],"votes mismatch")
        route["sources"].add(r["source"]);leads[lead].add(r["exact_tag"])
    return recs,leads
def project(core,q,scratch):
    wanted,lead_routes=queue_rows(q)
    recordings={};artists={};urls={};types={}
    for name,stream in tables(core,set(WIDTH)):
        if name in SPOOL:
            with (scratch/name).open("wb") as out:shutil.copyfileobj(stream,out,1<<20)
            continue
        for p in rows(stream,name):
            if name=="recording":
                gid=p[1].decode("ascii")
                if gid in wanted and boolean(p[8])==0:
                    length=int(p[4]) if p[4]!=b"\\N" else 0
                    recordings[ident(p[0])]=(gid,decode_text(p[2]),ident(p[3]),length)
            elif name=="artist":
                gid=p[1].decode("ascii")
                if gid in lead_routes:artists[ident(p[0])]=(gid,decode_text(p[2]))
            elif name=="url":
                hit=apple_url(p[2])
                if hit:urls[ident(p[0])]=hit
            elif name=="link_type":
                kind=p[6].decode("utf-8").lower();sides={p[4].decode("ascii"),p[5].decode("ascii")}
                if boolean(p[12])==0 and ("url" in sides) and len(sides)==2:
                    entity=next(iter(sides-{"url"}))
                    if entity=="recording" and kind in {"streaming","free streaming","purchase for download"} or entity=="artist" and kind in {"streaming","free streaming","purchase for download","other databases"}:
                        types[ident(p[0])]=entity
        print("SOURCE_BRIDGE_CORE_TABLE",name,flush=True)
    credit_ids={r[2] for r in recordings.values()};credits=defaultdict(list)
    with (scratch/"artist_credit_name").open("rb") as f:
        for p in rows(f,"artist_credit_name"):
            cid=ident(p[0])
            if cid in credit_ids:credits[cid].append((int(p[1]),ident(p[2]),decode_text(p[3]),decode_text(p[4])))
    isrcs=defaultdict(set);codes=set()
    with (scratch/"isrc").open("rb") as f:
        for p in rows(f,"isrc"):
            rid=ident(p[1])
            if rid in recordings:
                code=normalized_isrc(p[2].decode("ascii"))
                if code:isrcs[rid].add(code);codes.add(code)
    # Reject any ISRC identifying more than one recording anywhere in this snapshot.
    owners={};ambiguous=set()
    with (scratch/"isrc").open("rb") as f:
        for p in rows(f,"isrc"):
            code=normalized_isrc(p[2].decode("ascii"))
            if code in codes:
                rid=ident(p[1])
                if owners.setdefault(code,rid)!=rid:ambiguous.add(code)
    links_needed=set();relation_rows=[]
    for kind in ("recording","artist"):
        with (scratch/("l_"+kind+"_url")).open("rb") as f:
            for p in rows(f,"l_"+kind+"_url"):
                u=urls.get(ident(p[3]))
                if u and u[0]==kind:
                    link=ident(p[1]);relation_rows.append((kind,ident(p[2]),u[1],link));links_needed.add(link)
    valid_links={}
    with (scratch/"link").open("rb") as f:
        for p in rows(f,"link"):
            lid=ident(p[0])
            if lid in links_needed and boolean(p[10])==0 and ident(p[1]) in types:valid_links[lid]=types[ident(p[1])]
    by_id={};conflicts=set();cross=defaultdict(set)
    for kind,native,aid,lid in relation_rows:
        if valid_links.get(lid)!=kind:continue
        key=(kind,aid)
        if by_id.setdefault(key,native)!=native:conflicts.add(key)
        if native in (recordings if kind=="recording" else artists):cross[kind,native].add(aid)
    out=[];artist_routes=defaultdict(set);excluded=Counter()
    for rid,(gid,title,cid,length) in sorted(recordings.items(),key=lambda x:x[1][0]):
        parts=sorted(credits[cid]);lead=artists.get(parts[0][1]) if parts and parts[0][0]==0 else None
        credit="".join(p[2]+p[3] for p in parts).strip()
        if not lead or lead[0]!=wanted[gid]["lead"] or not safe_text(title,300) or not title.strip() or not safe_text(credit,500) or not credit or length<=0:
            excluded["invalid_metadata_or_lead"]+=1;continue
        ids=sorted(a for a in cross["recording",rid] if ("recording",a) not in conflicts)
        rec_codes=sorted(isrcs[rid]-ambiguous)
        routes=[{"route":k,"votes":v["votes"],"sources":sorted(v["sources"])} for k,v in sorted(wanted[gid]["routes"].items())]
        if not ids and not rec_codes:excluded["no_unambiguous_provider_identifier"]+=1
        out.append({"mbid":gid,"title":title,"credit":credit,"duration_ms":length,"lead_mbid":lead[0],"isrcs":rec_codes,"linked_song_ids":ids,"routes":routes})
        artist_routes[lead[0]].update(x["route"] for x in routes)
    artist_rows=[]
    for native,(gid,name) in sorted(artists.items(),key=lambda x:x[1][0]):
        ids=sorted(a for a in cross["artist",native] if ("artist",a) not in conflicts)
        if len(ids)==1 and safe_text(name,200) and name.strip() and artist_routes[gid]:
            artist_rows.append({"mbid":gid,"name":name,"apple_id":ids[0],"routes":sorted(artist_routes[gid])})
    summary={"queue_distinct":len(wanted),"resolved_recording_metadata":len(out),"with_isrc":sum(bool(r["isrcs"]) for r in out),"with_direct_link":sum(bool(r["linked_song_ids"]) for r in out),"with_any_identifier":sum(bool(r["isrcs"] or r["linked_song_ids"]) for r in out),"unique_isrcs":len({c for r in out for c in r["isrcs"]}),"unique_song_ids":len({a for r in out for a in r["linked_song_ids"]}),"direct_linked_artists":len(artist_rows),"ambiguous_isrcs":len(ambiguous),"conflicting_direct_ids":len(conflicts),"excluded":dict(excluded)}
    return {"schema":1,"snapshot":SNAPSHOT,"scope":"typed_offline_provider_identity_hints_not_availability","base":q["base"],"source_index_sha256":q["source_index_sha256"],"attribution":"MusicBrainz contributors: core CC0; reviewed genre associations derived CC BY-NC-SA 3.0","summary":summary,"recordings":out,"artists":artist_rows}
def main():
    p=argparse.ArgumentParser()
    for field in ("core","checksums","queue","output"):p.add_argument("--"+field,type=Path,required=True)
    a=p.parse_args()
    expected=[line.split()[0] for line in a.checksums.read_text().splitlines() if line.split()[-1].lstrip("*")=="mbdump.tar.bz2"]
    require(len(expected)==1 and digest(a.core)==expected[0],"official core digest")
    with tempfile.TemporaryDirectory(dir=a.output.parent) as td:
        r=project(a.core,read(a.queue),Path(td))
    r["queue_sha256"]=digest(a.queue);a.output.write_text(json.dumps(r,ensure_ascii=False,separators=(",",":"))+"\n")
    print("ARIA_SOURCE_PROVIDER_BRIDGE",json.dumps(r["summary"],sort_keys=True))
if __name__=="__main__":main()
