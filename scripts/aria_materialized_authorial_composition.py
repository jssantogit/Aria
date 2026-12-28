#!/usr/bin/env python3
"""All materialized artist recipes + prior authorial overlay, unsigned.
Process one authenticated shard at a time; preserve base and lookup exactly.
No new data source, release, signing or channel change."""
import argparse,collections,json,os,re,shutil,subprocess,tempfile,zipfile
from pathlib import Path
from aria_source_index import require,digest
from aria_index_paged_catalog import enc,sha
from aria_index_static_v2 import build,get_page,PAGE
from aria_full_authorial_composition import BASE,GEN,PROOF,ROOT,PACK,UUID,REPO,ARTIST,gh,base_input,configure_key,allowed,leaves

PREVIOUS=(52199232132,"d3c88829d411247fc27a23efd03d5044c76e318d",18013015154,"f5c247e8987add2aae8568502342b7876ddb22b4a459d49c99d27e225947c266")
PRIOR_ROOTS={"catalog":("37c1709f362784574d989cc037b94f0832bc3f6ad48ccaa8f014a16c40435677",3),"genre":("1e5a56e372efc746252282acb9ae9235ddc0433203535ebb8682ecac5748515f",697),"entities":("7fa6a25267df54e077002e2e3bfdde5a5f0deb8ea706e973a0505de664e1db3d",2080739),"lookup":("240ee18c9ad25cc8d74a37a3c5e78c96b48b9fa9b4f00f926bbee65381b07170",0)}
SHARDS=[
 ("career",(52199887312,"c5d50317e45a4f7cfa6a838ff405673e0c1a2975",18014216181,"5d72efeef6cad4d3e58b2940f4abadde633684c7306e339c8fbe4ce964a2f442"),"4de3749121eed62e4781be2b58e943af631fea6244d3db8bfd79adc0a48ff518",1224032,{"artist_panorama":953319,"artist_collaborations":270713}),
 ("year",(52199887312,"c5d50317e45a4f7cfa6a838ff405673e0c1a2975",18013098391,"6af002a26cb09797656daec2ac1b95e5241c9873ba3a77da4ba8ab7d6d5ca2ff"),"5557c4f0fec47640558e9e8d095a840088426b6ab6135ae79ac2b76b8c48ee3f",1596416,{"artist_year":1596416}),
 ("decade",(52199887312,"c5d50317e45a4f7cfa6a838ff405673e0c1a2975",18014141111,"71f763415ff791ed7aea292ba437de9dcb32502c62e69d18266a5456a9211048"),"650e206caafbbf937963f7615720ca9cd3921a615ecf0c8a2d255d36aa1744e9",988543,{"artist_decade":988543}),
 ("related",(52200454046,"f315e40430119b28fa4cc4d0745a24392c846a24",18012852886,"34c07ac547fc0978662e24f35b44f1e940517ccbed8849c286d81de8b720c500"),"2536aac20e63a013b8bcd29362f58fa520b48084bbd368f8adc067196af55dd8",781380,{"discovery_materialized":693394,"seed_routes":781380})]
DIRECT=3808991;RELATED=781380;NEW=DIRECT+RELATED;TOTAL=2081439+NEW

def download(stage,pin,pattern):
    run,head,aid,h=pin;cap=4*1024**3
    m=json.loads(gh(f"repos/{REPO}/actions/runs/{run}"));a=json.loads(gh(f"repos/{REPO}/actions/artifacts/{aid}"))
    require(m["head_sha"]==head and m["status"]=="completed" and m["conclusion"]=="success" and a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==head and a["digest"]=="sha256:"+h and not a["expired"] and 0<a["size_in_bytes"]<=cap,"artifact lineage")
    archive=stage/"input.zip"
    with archive.open("wb") as out:subprocess.run(["gh","api",f"repos/{REPO}/actions/artifacts/{aid}/zip"],stdout=out,check=True)
    require(archive.stat().st_size<=cap and digest(archive)==h,"artifact bytes")
    dest=stage/"data"
    with zipfile.ZipFile(archive) as z:
        entries=z.infolist();names=[i.filename for i in entries]
        require(len(names)==len(set(names)) and len(names)<995 and sum(i.file_size for i in entries)<=5*1024**3 and all(re.fullmatch(pattern,n) for n in names),"archive inventory")
        for i in entries:
            p=dest/i.filename;p.parent.mkdir(parents=True,exist_ok=True)
            with z.open(i) as src,p.open("wb") as out:shutil.copyfileobj(src,out,1024*1024)
    archive.unlink();return dest

def check_pack_files(path,assets,extras):
    require(set(x.name for x in path.iterdir())==set(assets)|set(extras),"pack inventory")
    for name,a in assets.items():
        require(PACK.fullmatch(name) and (path/name).stat().st_size==a["size"] and digest(path/name)==a["sha256"],"pack bytes")

def prior_overlay(path,base,base_sha,family):
    raw=(path/ROOT).read_bytes();root=json.loads(raw);expected,count=PRIOR_ROOTS[family]
    require(sha(raw)==expected and root["generation"]==GEN and root["directory"]==base["directory"] and root["route_count"]==base["route_count"]+count and all(root["assets"].get(n)==v for n,v in base["assets"].items()),"prior base preservation")
    extra={k:v for k,v in root["assets"].items() if k not in base["assets"]}
    if family=="lookup":
        require(raw==enc(base) or sha(raw)==base_sha,"lookup bytes");check_pack_files(path,{},[ROOT,"base-release-receipt.json","catalog-signature-v2.der"])
        return root,extra,None
    mark=root["provenance"]["authorial_revision"]
    require(mark["base_root_sha256"]==base_sha and mark["route_count"]==count and mark["sha256"]=="4d1c53bcf795be4904deba29023efc351746f0720113011a04610f5739bbb304","prior marker")
    check_pack_files(path,extra,[ROOT,"base-release-receipt.json"])
    overlay=dict(root,directory=root["authorial_directory"],route_count=count,assets=extra)
    return root,extra,overlay

def unpack_shard(stage,entry):
    mode,pin,h,n,expected=entry
    proof_name="artist-related-proof.json" if mode=="related" else "artist-members-proof.json"
    path=download(stage,pin,rf"(?:{re.escape(proof_name)}|entities/(?:catalog-root-v2\.json|catalog-pack-[0-9]{{5}}\.bin))")
    proof=json.loads((path/proof_name).read_bytes());p=path/"entities";raw=(p/ROOT).read_bytes();r=json.loads(raw)
    require(proof["generation"]==GEN and proof["full_proof"]==PROOF and proof["root_sha256"]==h and proof["routes"]==n and sha(raw)==h and r["generation"]==GEN and r["route_count"]==n and r["provenance"]["full_proof_sha256"]==PROOF,"shard root lineage")
    if mode=="related":
        require(proof["scope"]=="unsigned_artist_related_seed_not_published" and all(proof["counts"].get(k)==v for k,v in expected.items()),"related coverage")
    else:
        require(proof["scope"]=="unsigned_artist_direct_members_not_published" and proof["mode"]==mode and proof["source_artist_artifact"]==ARTIST[2] and proof["source_artist_digest"]==ARTIST[3] and not proof["omitted"] and all(proof["coverage"].get(k)==v and proof["coverage"].get(k+"_eligible")==v for k,v in expected.items()),"direct coverage")
    check_pack_files(p,r["assets"],[ROOT])
    return p,r

def permitted(mode,key):
    if mode=="prior":return allowed("entities",key)
    if mode=="related":return re.fullmatch(r"entity/musicbrainz_artist/"+UUID+r"/aria_related_station_seed",key) is not None
    return re.fullmatch(r"entity/aria_editorial_playlist/"+UUID+r"/members",key) is not None

def scan(path,root,mode,samples):
    count=0
    for key,h in leaves(path,root,root["directory"],"routes"):
        require(h["kind"]=="route" and h["route"]==key and permitted(mode,key) and h["page_size"]==PAGE and h["rows"]>0 and h["page_count"]==(h["rows"]+PAGE-1)//PAGE,"route header/scope")
        if mode!="prior":require(h["page_count"]==1 and (1 if mode=="related" else 6)<=h["rows"]<=40,"materialized route size")
        sample=(count%997==0 or root["route_count"]<=100000)
        def rows():
            n=0
            for page,p in leaves(path,root,h["pages"],"pages"):
                require(page==n and p["kind"]=="page" and p["route"]==key and p["page"]==n and len(p["rows"])==min(PAGE,h["rows"]-n*PAGE),"page identity")
                if sample and (n==0 or n==h["page_count"]-1):samples[(key,n)]=(h["rows"],sha(enc(p["rows"])))
                yield from p["rows"];n+=1
            require(n==h["page_count"],"page count")
        yield key,rows();count+=1
    require(count==root["route_count"],"source count")

def merge_entities(base,base_sha,sources,out,revision,expected):
    samples={}
    def rows():
        for mode,path,root in sources:
            yield from scan(path,root,mode,samples)
    first=max(int(PACK.fullmatch(n)[1]) for n in base["assets"])+1
    rebased=build(out,base["generation"],rows(),dict(family="entities",scope="rebased_materialized_authorial_overlay"),first_pack=first)
    require(rebased["route_count"]==expected and not set(base["assets"])&set(rebased["assets"]) and len(base["assets"])+len(rebased["assets"])<=995,"overlay accounting")
    for (key,page),(n,d) in samples.items():
        p=get_page(out,rebased,key,dict(generation=base["generation"],route=key,page=page))
        require(p["total"]==n and sha(enc(p["rows"]))==d,"rebased page equality")
    overlay_sha=sha((out/ROOT).read_bytes());root=dict(base,assets={**base["assets"],**rebased["assets"]},route_count=base["route_count"]+expected,authorial_directory=rebased["directory"])
    counts=collections.Counter(base["routes_by_family"]);counts.update(rebased["routes_by_family"]);root["routes_by_family"]=dict(counts)
    root["provenance"]=dict(base["provenance"],authorial_revision=dict(policy="aria-authorial-bank-v1",sha256=revision,base_root_sha256=base_sha,overlay_root_sha256=overlay_sha,route_count=expected))
    require(root["directory"]==base["directory"] and all(root["assets"][k]==v for k,v in base["assets"].items()) and len(enc(root))<=4*1024*1024,"base preservation")
    (out/ROOT).write_bytes(enc(root))
    return root,dict(root_sha256=sha(enc(root)),overlay_root_sha256=overlay_sha,authorial_routes=expected,combined_routes=root["route_count"],new_packs=rebased["assets"],probes=len(samples))

def main():
    p=argparse.ArgumentParser();p.add_argument("--output",type=Path,required=True);a=p.parse_args();a.output.mkdir(parents=True,exist_ok=False)
    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as td:
        stage=Path(td);public,_=configure_key(stage/"trust")
        old_dir=stage/"prior";old_dir.mkdir()
        old=download(old_dir,PREVIOUS,r"(?:composition-proof\.json|(?:catalog|genre|entities|lookup)/(?:catalog-root-v2\.json|catalog-pack-[0-9]{5}\.bin|base-release-receipt\.json|catalog-signature-v2\.der))")
        prior=json.loads((old/"composition-proof.json").read_bytes())
        require(prior["generation"]==GEN and prior["full_proof"]==PROOF and prior["scope"]=="unsigned_full_composite_not_published","prior proof")
        revision=sha(enc(dict(generation=GEN,prior=PREVIOUS,shards=[x[1] for x in SHARDS])));result={}
        for family,pin in BASE.items():
            base,raw,sig,receipt=base_input(family,pin,public);path=old/family;out=a.output/family
            root,extra,overlay=prior_overlay(path,base,sha(raw),family)
            require(json.loads((path/"base-release-receipt.json").read_bytes())==receipt,"base receipt preserved")
            if family=="lookup":
                require((path/ROOT).read_bytes()==raw and (path/"catalog-signature-v2.der").read_bytes()==sig,"lookup exact")
                shutil.move(str(path),str(out));result[family]=dict(unchanged=True,root_sha256=sha(raw),routes=base["route_count"])
            elif family!="entities":
                shutil.move(str(path),str(out))
                root["provenance"]["authorial_revision"]["sha256"]=revision
                (out/ROOT).write_bytes(enc(root));result[family]=dict(root_sha256=sha(enc(root)),authorial_routes=PRIOR_ROOTS[family][1],combined_routes=root["route_count"],new_packs=extra,probes=0)
            else:
                def sources():
                    yield "prior",path,overlay
                    shutil.rmtree(path)
                    for entry in SHARDS:
                        with tempfile.TemporaryDirectory(dir=stage) as d:
                            q,r=unpack_shard(Path(d),entry)
                            yield entry[0],q,r
                        print("ARIA_MATERIALIZED_SHARD",entry[0],entry[3],flush=True)
                root,result[family]=merge_entities(base,sha(raw),sources(),out,revision,PRIOR_ROOTS[family][1]+NEW)
                (out/"base-release-receipt.json").write_bytes(enc(receipt))
            print("ARIA_MATERIALIZED_FAMILY",family,json.dumps({k:v for k,v in result[family].items() if k!="new_packs"}),flush=True)
        require(sum(x.get("authorial_routes",0) for x in result.values())==TOTAL,"total coverage")
        proof=dict(scope="unsigned_materialized_full_authorial_composite",generation=GEN,full_proof=PROOF,authorial_revision=revision,previous=PREVIOUS,shards=SHARDS,direct_playlists=DIRECT,discovery_playlists=693394,related_seed_routes=RELATED,authorial_routes=TOTAL,families=result)
        (a.output/"composition-proof.json").write_bytes(enc(proof))
        print("ARIA_MATERIALIZED_COMPLETE",json.dumps(dict(routes=TOTAL,artist_playlists=DIRECT+693394,related_seed_routes=RELATED,revision=revision,lookup_unchanged=True)),flush=True)
if __name__=="__main__":main()
