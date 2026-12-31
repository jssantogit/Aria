#!/usr/bin/env python3
"""Compose pinned genre and full artist/global banks without publishing.
Streams profile routes and archives; no base pack mutation."""
import argparse,collections,hashlib,json,os,re,shutil,subprocess,tempfile,zipfile
from pathlib import Path
from aria_source_index import require,digest
from aria_index_paged_catalog import enc,sha,load_ref
from aria_index_static_v2 import build,get_page,PAGE,FANOUT,MAX_DEPTH
from aria_authorial_composition import (BASE,BANK,GEN,PROOF,ROOT,PACK,UUID,REPO,gh,
    unpack_bank,base_input,configure_key,authorial_route)

ARTIST=(52195282616,"416543e3ddb13fd5954a83a0c87675f0c598dcef",18011816051,"0d771e6ffe86b5389a6950a0e66a9db1e40a6afc4c90470c657d10eeeb86f62c")
ROOTS={"artist-profiles":("1dc2329c81c29d9c16464f0e826f78c18fe67a9f42e119f2486860c44a8de128",2060145),
"global-catalog":("b5a4937ab5e038e54e0d5d01721b4621b720d0529bfca3c3e97df851bcdd66ef",1),
"global-entities":("1a4fede152f93bfbd751ff21b96976eee6db1a1de4988c064894601f19521b5d",140)}

def allowed(family,route):
    return (authorial_route(family,route) or
      family=="catalog" and route=="catalog/aria_global_editorial_playlists" or
      family=="entities" and re.fullmatch(r"entity/musicbrainz_artist/"+UUID+r"/aria_authorial_profile",route) is not None)

def unpack_artist(stage):
    run,head,aid,h=ARTIST
    r=json.loads(gh(f"repos/{REPO}/actions/runs/{run}"))
    require(r["head_sha"]==head and r["status"]=="completed" and r["conclusion"]=="success","artist run pin")
    a=json.loads(gh(f"repos/{REPO}/actions/artifacts/{aid}"))
    cap=4*1024**3
    require(a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==head and a["digest"]=="sha256:"+h and not a["expired"] and a["size_in_bytes"]<=cap,"artist artifact pin")
    archive=stage/"artist.zip"
    with archive.open("wb") as f:subprocess.run(["gh","api",f"repos/{REPO}/actions/artifacts/{aid}/zip"],stdout=f,check=True)
    require(archive.stat().st_size<=cap and digest(archive)==h,"artist archive bytes")
    dest=stage/"artist"
    with zipfile.ZipFile(archive) as z:
        entries=z.infolist();names=[x.filename for x in entries]
        require(len(names)==len(set(names)) and len(names)<995 and sum(x.file_size for x in entries)<=10*1024**3,"archive bounds")
        for i in entries:
            n=i.filename
            require(n in ("artist-authorial-proof.json","recording-year.sqlite") or re.fullmatch(r"(?:artist-profiles|global-catalog|global-entities)/(?:catalog-root-v2\.json|catalog-pack-[0-9]{5}\.bin)",n),"artist archive path")
            if n=="recording-year.sqlite":continue
            p=dest/n;p.parent.mkdir(parents=True,exist_ok=True)
            with z.open(i) as src,p.open("wb") as out:shutil.copyfileobj(src,out,1024*1024)
    archive.unlink()
    raw=(dest/"artist-authorial-proof.json").read_bytes();proof=json.loads(raw)
    require(proof["generation"]==GEN and proof["full_proof"]==PROOF and proof["scope"]=="unsigned_artist_profile_and_global_collection_candidate" and proof["artist_profiles_not_materialized_playlists"] is True,"artist lineage")
    require(proof["coverage"]["artists_with_audio"]==2060145 and proof["coverage"]["artist_station_self_sufficient"]==953319 and proof["global_playlists"]=={"global_year":127,"global_decade":13},"artist coverage")
    for folder,(h,n) in ROOTS.items():
        p=dest/folder;rawroot=(p/ROOT).read_bytes();root=json.loads(rawroot)
        require(sha(rawroot)==h and root["generation"]==GEN and root["route_count"]==n and root["provenance"]["full_proof_sha256"]==PROOF,"artist root")
        require(set(x.name for x in p.iterdir())==set(root["assets"])|{ROOT},"artist pack inventory")
        for name,a in root["assets"].items():
            require(PACK.fullmatch(name) and (p/name).stat().st_size==a["size"] and digest(p/name)==a["sha256"],"artist pack integrity")
    return dest,sha(raw)

def leaves(path,root,span,tree,depth=0):
    require(depth<MAX_DEPTH and span["first"]<=span["last"],"tree bounds")
    node=load_ref(path,root,span["ref"])
    require(node["generation"]==root["generation"],"tree generation")
    if node["kind"]!="index":
        require(span["first"]==span["last"],"leaf bounds")
        yield span["first"],node;return
    c=node["children"]
    require(node["tree"]==tree and 1<=len(c)<=FANOUT and c[0]["first"]==span["first"] and c[-1]["last"]==span["last"] and all(a["last"]<b["first"] for a,b in zip(c,c[1:])),"tree structure")
    for item in c:yield from leaves(path,root,item,tree,depth+1)

def source_routes(family,path,root):
    count=0
    for key,h in leaves(path,root,root["directory"],"routes"):
        require(h["kind"]=="route" and h["route"]==key and allowed(family,key) and h["page_size"]==PAGE and h["rows"]>0 and h["page_count"]==(h["rows"]+PAGE-1)//PAGE,"route scope/header")
        def rows():
            n=0
            for page,p in leaves(path,root,h["pages"],"pages"):
                require(page==n and p["kind"]=="page" and p["route"]==key and p["page"]==n and len(p["rows"])==min(PAGE,h["rows"]-n*PAGE),"page identity")
                yield from p["rows"];n+=1
            require(n==h["page_count"],"page count")
        yield key,rows()
        count+=1
    require(count==root["route_count"],"route count")

def compose_full(family,base,base_sha,sources,out,revision):
    require("authorial_directory" not in base and "authorial_revision" not in base["provenance"],"base already composed")
    count=sum(root["route_count"] for _,root in sources)
    require(all(root["generation"]==base["generation"] for _,root in sources),"generation")
    first=max(int(PACK.fullmatch(n)[1]) for n in base["assets"])+1
    def rows():
        for path,root in sources:yield from source_routes(family,path,root)
    rebased=build(out,base["generation"],rows(),dict(family=family,scope="rebased_full_authorial_overlay"),first_pack=first)
    require(rebased["route_count"]==count and not set(base["assets"])&set(rebased["assets"]) and len(base["assets"])+len(rebased["assets"])<=995,"overlay accounting")
    probes=0
    for path,root in sources:
        for i,(key,h) in enumerate(leaves(path,root,root["directory"],"routes")):
            if root["route_count"]>100000 and i%997!=0:continue
            first_page=get_page(path,root,key);tail=dict(generation=base["generation"],route=key,page=(h["rows"]-1)//PAGE)
            require(get_page(out,rebased,key)==first_page and get_page(out,rebased,key,tail)==get_page(path,root,key,tail),"page equality");probes+=2
    overlay_sha=sha((out/ROOT).read_bytes());root=dict(base)
    root["assets"]={**base["assets"],**rebased["assets"]};root["route_count"]+=count
    counts=collections.Counter(base["routes_by_family"]);counts.update(rebased["routes_by_family"]);root["routes_by_family"]=dict(counts)
    root["authorial_directory"]=rebased["directory"]
    root["provenance"]=dict(base["provenance"],authorial_revision=dict(policy="aria-authorial-bank-v1",sha256=revision,base_root_sha256=base_sha,overlay_root_sha256=overlay_sha,route_count=count))
    require(root["directory"]==base["directory"] and all(root["assets"][k]==v for k,v in base["assets"].items()) and len(enc(root))<=4*1024*1024,"base preservation")
    (out/ROOT).write_bytes(enc(root))
    return dict(base_root_sha256=base_sha,combined_root_sha256=sha(enc(root)),overlay_root_sha256=overlay_sha,base_routes=base["route_count"],authorial_routes=count,combined_routes=root["route_count"],base_packs=base["assets"],new_packs=rebased["assets"],route_probes=probes)

def main():
    ap=argparse.ArgumentParser();ap.add_argument("--output",type=Path,required=True);a=ap.parse_args();a.output.mkdir(parents=True,exist_ok=False)
    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as td:
        stage=Path(td);public,_=configure_key(stage/"trust")
        genre=stage/"genre";genre_h=unpack_bank(genre);artist,artist_h=unpack_artist(stage)
        revision=sha(enc(dict(genre=genre_h,artist=artist_h,generation=GEN)));result={}
        for family,pin in BASE.items():
            base,raw,sig,receipt=base_input(family,pin,public);out=a.output/family
            if family=="lookup":
                out.mkdir();(out/ROOT).write_bytes(raw);(out/"catalog-signature-v2.der").write_bytes(sig)
                result[family]=dict(unchanged=True,root_sha256=sha(raw),routes=base["route_count"],packs=base["assets"])
            else:
                paths=[genre/family]
                if family=="catalog":paths.append(artist/"global-catalog")
                if family=="entities":paths.extend((artist/"global-entities",artist/"artist-profiles"))
                result[family]=compose_full(family,base,sha(raw),[(p,json.loads((p/ROOT).read_bytes())) for p in paths],out,revision)
            (out/"base-release-receipt.json").write_bytes(enc(receipt))
            print("ARIA_FULL_AUTHORIAL_FAMILY",family,json.dumps({k:v for k,v in result[family].items() if k not in ("packs","base_packs","new_packs")}),flush=True)
        n=sum(x.get("authorial_routes",0) for x in result.values());require(n==21153+2060145+141,"combined count")
        proof=dict(scope="unsigned_full_composite_not_published",generation=GEN,full_proof=PROOF,authorial_revision=revision,genre_bank=BANK,artist_bank=ARTIST,families=result)
        (a.output/"composition-proof.json").write_bytes(enc(proof))
        print("ARIA_FULL_AUTHORIAL_COMPLETE",json.dumps(dict(revision=revision,routes=n,packs=sum(len(x.get("new_packs",{})) for x in result.values()),lookup_unchanged=True)),flush=True)
if __name__=="__main__":main()
