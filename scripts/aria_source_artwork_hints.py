#!/usr/bin/env python3
"""Precompute exact, typed MusicBrainz-to-Apple artwork identity hints.
Artwork-only; no media download, no title-only provider selection, no genre or playback grant.
"""
import argparse,collections,json,re,shutil,tempfile,unicodedata
from pathlib import Path
from urllib.parse import urlsplit,parse_qs
from aria_source_index import require,digest,read,guid,safe_text
from aria_index_catalog_mb_evidence import decode_text
from catalog_recording_tag_global_eligibility import tables,ident,boolean
from catalog_musicbrainz_editorial_inventory import read_categories,read_label_crosswalk

SNAPSHOT="20261216-002810"
WIDTH={"tag":3,"release_group_tag":4,"release_group_meta":7,"release":14,"release_group":8,"artist_credit":7,"url":5,"link_type":16,"link":11,"l_release_url":9,"release_status":6}
def rows(stream,name):
    for raw in stream:
        p=raw.rstrip(b"\n").split(b"\t")
        require(len(p)==WIDTH[name],"schema mismatch "+name)
        yield p
def keyed(s):
    return " ".join(unicodedata.normalize("NFKC",s).casefold().split())
def album_id(raw):
    try:
        u=urlsplit(decode_text(raw));parts=u.path.strip("/").split("/")
        if u.scheme not in {"https","http"} or u.hostname not in {"music.apple.com","itunes.apple.com"} or u.username or u.password or u.port or u.fragment:return None
        if len(parts)<3 or not re.fullmatch("[a-z]{2}",parts[0]) or parts[1]!="album" or "i" in parse_qs(u.query):return None
        aid=parts[-1].removeprefix("id")
        return aid if re.fullmatch("[1-9][0-9]{0,11}",aid) else None
    except (ValueError,UnicodeError):return None
def barcode(b):
    return b if re.fullmatch(r"[0-9]{8,14}",b) and b.strip("0") else ""
def collect_spools(archive,names,scratch):
    for name,stream in tables(archive,set(names)):
        with (scratch/name).open("wb") as f:shutil.copyfileobj(stream,f,1<<20)
        print("ART_HINT_CORE_SPOOL",name,flush=True)
def group_tags(derived,root,scratch):
    labels=read_label_crosswalk(root)
    wanted={labels.get(r["route"],r["route"]):r["route"] for r in read_categories(root)}
    collect_spools(derived,["tag","release_group_tag","release_group_meta"],scratch)
    with (scratch/"tag").open("rb") as f: tags={ident(r[0]):wanted[decode_text(r[1])] for r in rows(f,"tag") if decode_text(r[1]) in wanted}
    groups=collections.defaultdict(dict)
    with (scratch/"release_group_tag").open("rb") as f:
        for r in rows(f,"release_group_tag"):
            tag=tags.get(ident(r[1]));n=int(r[2])
            if tag and n>0:groups[ident(r[0])][tag]=n
    return groups
def select_albums(core,derived,root,scratch):
    tags=group_tags(derived,root,scratch)
    collect_spools(core,["release","release_group","artist_credit","url","link_type","link","l_release_url","release_status"],scratch)
    with (scratch/"url").open("rb") as f: urls={ident(r[0]):aid for r in rows(f,"url") if (aid:=album_id(r[2]))}
    with (scratch/"link_type").open("rb") as f:
        typ={ident(r[0]) for r in rows(f,"link_type") if {r[4],r[5]}=={b"release",b"url"} and r[6].decode("utf-8").lower() in {"streaming","free streaming","purchase for download"} and boolean(r[12])==0}
    wanted_links=collections.defaultdict(list)
    with (scratch/"l_release_url").open("rb") as f:
        for r in rows(f,"l_release_url"):
            aid=urls.get(ident(r[3]))
            if aid:wanted_links[ident(r[1])].append((ident(r[2]),aid))
    attached=collections.defaultdict(set)
    with (scratch/"link").open("rb") as f:
        for r in rows(f,"link"):
            lid=ident(r[0])
            if lid in wanted_links and ident(r[1]) in typ and boolean(r[10])==0:
                for rid,aid in wanted_links[lid]:attached[rid].add(aid)
    with (scratch/"release_status").open("rb") as f:
        official={ident(r[0]) for r in rows(f,"release_status") if decode_text(r[1]).lower()=="official"}
    require(len(official)==1,"official release status")
    releases={}
    id_groups=collections.defaultdict(set)
    with (scratch/"release").open("rb") as f:
        for r in rows(f,"release"):
            rid=ident(r[0])
            if rid not in attached:continue
            gid=ident(r[4])
            for aid in attached[rid]:id_groups[aid].add(gid)
            if r[5]!=b"\\N" and ident(r[5]) in official:
                releases[rid]=(r[1].decode("ascii"),decode_text(r[2]),ident(r[3]),gid,barcode(decode_text(r[9])))
    active_groups={r[3] for r in releases.values()}
    group_info={}
    with (scratch/"release_group").open("rb") as f:
        for r in rows(f,"release_group"):
            gid=ident(r[0])
            if gid in active_groups:group_info[gid]=(r[1].decode("ascii"),decode_text(r[2]),ident(r[3]))
    credits=set(r[2] for r in releases.values())|set(r[2] for r in group_info.values())
    names={}
    with (scratch/"artist_credit").open("rb") as f:
        for r in rows(f,"artist_credit"):
            cid=ident(r[0])
            if cid in credits:names[cid]=decode_text(r[1])
    meta={}
    with (scratch/"release_group_meta").open("rb") as f:
        for r in rows(f,"release_group_meta"):
            gid=ident(r[0])
            if gid in active_groups:
                date=tuple(int(n) if n!=b"\\N" else 0 for n in r[2:5])
                count=int(r[6]) if r[6]!=b"\\N" else 0
                meta[gid]=(date,count)
    eligible=collections.defaultdict(list)
    for rid,(release,title,cid,gid,upc) in releases.items():
        group=group_info.get(gid);credit=names.get(cid,"")
        if not group or not guid(release) or not guid(group[0]) or not title.strip() or not credit.strip() or not safe_text(title,300) or not safe_text(credit,500):continue
        # Group artwork only from an official edition with the same exact title and full credit.
        if keyed(title)!=keyed(group[1]) or keyed(credit)!=keyed(names.get(group[2],"")):continue
        for aid in attached[rid]:
            if id_groups[aid]!={gid}:continue
            eligible[gid].append({"kind":"album","mbid":group[0],"release_mbid":release,"apple_id":aid,"title":group[1],"credit":names[group[2]],"upc":upc,"proof":"direct_official_release_link"})
    chosen=set();by_route=collections.defaultdict(list)
    for gid in eligible:
        for tag,votes in tags.get(gid,{}).items():
            date,count=meta.get(gid,((0,0,0),0));by_route[tag].append((gid,votes,date,count))
    for tag,rr in by_route.items():
        chosen.update(r[0] for r in sorted(rr,key=lambda r:(r[2],r[1],r[3],-r[0]),reverse=True)[:80])
        chosen.update(r[0] for r in sorted(rr,key=lambda r:(r[1],r[3],r[2],-r[0]),reverse=True)[:80])
    # Recent albums without genre tags also occur in Home and native MB results.
    chosen.update(sorted(eligible,key=lambda g:(meta.get(g,((0,0,0),0))[0],-g),reverse=True)[:8000])
    albums=[]
    for gid in sorted(chosen):
        # One exact linked edition; UPC presence helps revalidate without live MB.
        albums.append(sorted(eligible[gid],key=lambda x:(not bool(x["upc"]),x["apple_id"],x["release_mbid"]))[0])
    return albums,{"direct_group_candidates":len(eligible),"groups_selected":len(albums),"tag_routes":len(by_route),"conflicting_apple_ids":sum(len(v)>1 for v in id_groups.values())}
def exact_other(hints,verified):
    require(hints["scope"]=="typed_offline_provider_identity_hints_not_availability" and verified["scope"]=="br_metadata_identity_only_no_playback" and hints["snapshot"]==verified["snapshot"]==SNAPSHOT and hints["queue_sha256"]==verified["queue_sha256"] and hints["source_index_sha256"]==verified["source_index_sha256"],"scope mismatch")
    from aria_source_app_projection import strong
    rec={r["mbid"]:r for r in hints["recordings"]};arts={r["mbid"]:r for r in hints["artists"]}
    out=[]
    per=collections.defaultdict(list)
    for r in verified["recordings"]:
        h=rec.get(r["mbid"])
        require(h and strong(h,r),"unproven track")
        per[r["mbid"]].append(r)
    for mb,rr in per.items():
        r=sorted(rr,key=lambda x:(x["proof"]!="direct_link_and_metadata",x["apple_id"]))[0];h=rec[mb]
        out.append({"kind":"song","mbid":mb,"apple_id":r["apple_id"],"title":h["title"],"credit":h["credit"],"duration_ms":h["duration_ms"],"isrc":r["isrc"],"proof":r["proof"]})
    for r in verified["artists"]:
        h=arts.get(r["mbid"])
        require(h and h["apple_id"]==r["apple_id"] and keyed(h["name"])==keyed(r["name"]) and r["storefront"]=="br","unproven artist")
        out.append({"kind":"artist","mbid":r["mbid"],"apple_id":r["apple_id"],"title":h["name"],"proof":"direct_artist_link_and_metadata"})
    return out
def main():
    p=argparse.ArgumentParser()
    for k in ("core","derived","checksums","hints","verified","root","output"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args()
    sums={l.split()[-1].lstrip("*"):l.split()[0] for l in a.checksums.read_text().splitlines() if l.strip()}
    require(digest(a.core)==sums["mbdump.tar.bz2"] and digest(a.derived)==sums["mbdump-derived.tar.bz2"],"snapshot digest")
    with tempfile.TemporaryDirectory(dir=a.output.parent) as td:
        albums,summary=select_albums(a.core,a.derived,a.root,Path(td))
    others=exact_other(read(a.hints),read(a.verified))
    allrows=albums+others
    require(len(albums)>0 and len(allrows)<=75000,"projection bound")
    result={"schema":1,"purpose":"typed_artwork_only_not_catalog_or_playback","snapshot":SNAPSHOT,"source":"MusicBrainz contributors CC0 core; derived ranking CC BY-NC-SA 3.0; Apple regional live metadata verified at use","rows":allrows}
    a.output.write_text(json.dumps(result,ensure_ascii=False,separators=(",",":"))+"\n")
    require(a.output.stat().st_size<=24_000_000,"asset size bound")
    print("ARIA_ARTWORK_HINTS",json.dumps(summary|{"total":len(allrows),"artist":sum(r["kind"]=="artist" for r in others),"song":sum(r["kind"]=="song" for r in others),"bytes":a.output.stat().st_size},sort_keys=True))
if __name__=="__main__":main()
