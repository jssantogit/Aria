#!/usr/bin/env python3
"""Repack only the pinned additive bank into disjoint pack numbers; preserve
the original signed family directories and immutable pack commitments.
Produces unsigned roots and new packs, never writes a release/channel."""
import argparse,collections,io,json,re,subprocess,tempfile,zipfile
from pathlib import Path
from aria_source_index import require
from aria_index_paged_catalog import enc,sha,load_ref
from aria_index_static_v2 import build,get_page,PAGE,FANOUT,MAX_DEPTH
from aria_index_static_channel_publish import configure_key,verify_sig
REPO="jssantogit/Aria"
GEN="af22953022f736739c20156755fcf1c375bda983c32088f3d826d255e09c4228"
PROOF="adb42b65f046264908d1f020ad763a9c366986100e85716f39cb1ed9656cac22"
BANK=(52189259759,"1a0e63e65956bd6916a646d9fc03d7def47896e0",18008647719,"2eb10bed59c405c9ac2bacaae35d8ecbdefcceef54fd9e3ad46dac42045528da")
BASE={
"catalog":(51952794004,"7826c23dbd7a171d969c06dfffc942306132c63f",17915917381,"f9acd2d3f5f374d7b6a62304a9f4106908ddaa82644938d63987d3ca5dfcffda","d7ba2f2c435fe01d5eaf16b966aaf98f9f02a35924dbaf93c63f7bcc2ed8637f"),
"genre":(52152454666,"2f53f071d6204045bf727466b0fb41048b3e8b79",18002763807,"273df09bf927166e76752e3106476b4cd369175e0692d115cf95f92c0eed28ac","75811437801c2eae9af8c3e4c729a042ddc01d462fbcfea7e824d166e3be1cda"),
"entities":(51995338668,"3209f1a74b0da044fced210fc47278d7f3be058d",17935321920,"28cdc2a2ceb7a98470a58a4461725bf613aa5a94bcff9a30edf02d9899105391","c157eaf791ca8d5888e43e0916bdc4031c4a9b3d51e538d5bc62b2849e838aee"),
"lookup":(51955794814,"f8fee0f1aafe6df7497a63d323b136f22ad693be",17917342379,"c6b246a802a832b6d6fa1fb011d12fcc1254e65028cb19e820be9ff90d69bc2c","240ee18c9ad25cc8d74a37a3c5e78c96b48b9fa9b4f00f926bbee65381b07170")}
BANK_ROOTS={"catalog":"b082b72a526cd949c0a506e6e6fefe99dbf79cc0aa9bbd5857e0dc75a7d5783b","entities":"e6b685a929a9308600382b612ed62e11d3dae84e0156f097fd99c8ddd7590fa1","genre":"014d56b369192352f88e317031627d992e545074a5633d364c73064ef301cde1"}
ROOT="catalog-root-v2.json";PACK=re.compile(r"catalog-pack-([0-9]{5})\.bin\Z")
UUID=r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
def authorial_route(family,route):
    if family=="catalog":return route in ("catalog/aria_editorial_playlists","catalog/aria_station_recipes")
    if family=="genre":return re.fullmatch(r"genre/[A-Za-z0-9_-]{1,200}/(?:aria_editorial_playlists|aria_station_recipes)",route)!=None
    if family=="entities":return re.fullmatch(r"entity/(?:aria_editorial_playlist/"+UUID+r"/members|aria_station_recipe/"+UUID+r"/descriptor)",route)!=None
    return False
def gh(path):return subprocess.check_output(["gh","api",path])
def archive(pin,cap):
    run,head,aid,digest=pin[:4]
    r=json.loads(gh(f"repos/{REPO}/actions/runs/{run}"))
    require(r["head_sha"]==head and r["status"]=="completed" and r["conclusion"]=="success","run pin")
    a=json.loads(gh(f"repos/{REPO}/actions/artifacts/{aid}"))
    require(a["workflow_run"]["id"]==run and a["digest"]=="sha256:"+digest and not a["expired"] and a["size_in_bytes"]<=cap,"artifact pin")
    data=gh(f"repos/{REPO}/actions/artifacts/{aid}/zip")
    require(len(data)<=cap and sha(data)==digest,"artifact bytes")
    return zipfile.ZipFile(io.BytesIO(data))
def base_input(family,pin,public):
    with archive(pin,20*1024*1024) as z:
        names=z.namelist();wanted={ROOT,"catalog-signature-v2.der","projection-proof.json","release-receipt.json","SHA256SUMS"}
        require(set(names)==wanted and len(names)==len(wanted) and sum(i.file_size for i in z.infolist())<20*1024*1024,"base inventory")
        raw=z.read(ROOT);sig=z.read("catalog-signature-v2.der");proof=json.loads(z.read("projection-proof.json"))
        require(sha(raw)==pin[4] and proof["root_sha256"]==pin[4] and proof["full_proof_sha256"]==PROOF and proof["independent_counts_equal"] is True,"base proof")
        verify_sig(raw,sig,public);root=json.loads(raw)
        require(root["generation"]==GEN and root["provenance"]["family"]==family and root["provenance"]["full_proof_sha256"]==PROOF,"base lineage")
        require(root["schema"]==2 and root["page_size"]==PAGE and len(root["assets"])==proof["packs"],"base layout")
        require(all(PACK.fullmatch(n) and 0<a["size"]<=1_000_000_000 and re.fullmatch("[0-9a-f]{64}",a["sha256"]) for n,a in root["assets"].items()),"base pack metadata")
        return root,raw,sig,json.loads(z.read("release-receipt.json"))
def unpack_bank(dest):
    with archive(BANK,150*1024*1024) as z:
        infos=z.infolist();names=[i.filename for i in infos]
        require(len(names)==len(set(names)) and len(names)<=995 and sum(i.file_size for i in infos)<=300*1024*1024,"bank archive bounds")
        for i in infos:
            n=i.filename
            require(n=="authorial-proof.json" or re.fullmatch(r"(?:catalog|genre|entities)/(?:catalog-root-v2\.json|catalog-pack-[0-9]{5}\.bin)",n),"bank archive path")
            p=dest/n;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(z.read(i))
    raw=(dest/"authorial-proof.json").read_bytes();proof=json.loads(raw)
    require(proof["scope"]=="unsigned_additive_candidate_not_published" and proof["full_proof"]==PROOF and proof["generation"]==GEN and proof["reference_editorial_root"]==BASE["genre"][4],"bank lineage")
    require((proof["playlists"],proof["stations"],proof["members"])==(20106,348,666503) and proof["effective"]==dict(context_memberships=28301211,routes_checked=365,track_memberships=48460141),"bank counts")
    for family,h in BANK_ROOTS.items():
        p=dest/family;rawroot=(p/ROOT).read_bytes();r=json.loads(rawroot)
        require(sha(rawroot)==h==proof["families"][family]["root_sha"] and r["generation"]==GEN and r["provenance"]["family"]==family,"bank root")
        require(set(x.name for x in p.iterdir())==set(r["assets"])|{ROOT},"bank packs inventory")
        for n,a in r["assets"].items():
            require(PACK.fullmatch(n) and (p/n).stat().st_size==a["size"] and sha((p/n).read_bytes())==a["sha256"],"bank pack integrity")
    return sha(raw)
def route_names(path,root):
    def visit(span,depth):
        require(depth<MAX_DEPTH and type(span["first"])==type(span["last"])==str and span["first"]<=span["last"],"route directory span")
        node=load_ref(path,root,span["ref"]);require(node["generation"]==root["generation"],"directory generation")
        if node["kind"]=="route":
            require(span["first"]==span["last"]==node["route"],"route header identity");yield node["route"];return
        require(node["kind"]=="index" and node["tree"]=="routes" and 1<=len(node["children"])<=FANOUT,"route node")
        children=node["children"];require(children[0]["first"]==span["first"] and children[-1]["last"]==span["last"],"span coverage")
        require(all(a["last"]<b["first"] for a,b in zip(children,children[1:])),"overlap")
        for c in children:yield from visit(c,depth+1)
    result=list(visit(root["directory"],0))
    require(len(result)==root["route_count"] and result==sorted(set(result)),"directory count/order")
    return result
def route_rows(path,root,route):
    cursor=None
    while True:
        p=get_page(path,root,route,cursor);yield from p["rows"]
        cursor=p["next"]
        if cursor is None:break
def compose(family,base,base_sha,bank,bank_path,out,revision):
    require(family in BANK_ROOTS and base["generation"]==bank["generation"] and "authorial_directory" not in base and "authorial_revision" not in base["provenance"],"composition precondition")
    routes=route_names(bank_path,bank);require(all(authorial_route(family,r) for r in routes),"overlay route scope")
    first=max(int(PACK.fullmatch(n)[1]) for n in base["assets"])+1
    rebased=build(out,base["generation"],((r,route_rows(bank_path,bank,r)) for r in routes),dict(family=family,scope="rebased_authorial_overlay"),first_pack=first)
    require(not set(base["assets"])&set(rebased["assets"]) and len(base["assets"])+len(rebased["assets"])<=995,"pack collision/capacity")
    for route in routes:
        original=get_page(bank_path,bank,route)
        require(get_page(out,rebased,route)==original,"rebased first page")
        page=(original["total"]-1)//PAGE;cursor=dict(generation=bank["generation"],route=route,page=page)
        require(get_page(out,rebased,route,cursor)==get_page(bank_path,bank,route,cursor),"rebased tail page")
    overlay_sha=sha((out/ROOT).read_bytes())
    root=dict(base);root["assets"]={**base["assets"],**rebased["assets"]};root["route_count"]+=rebased["route_count"]
    counts=collections.Counter(base["routes_by_family"]);counts.update(rebased["routes_by_family"]);root["routes_by_family"]=dict(counts)
    root["authorial_directory"]=rebased["directory"]
    root["provenance"]=dict(base["provenance"],authorial_revision=dict(policy="aria-authorial-bank-v1",sha256=revision,base_root_sha256=base_sha,overlay_root_sha256=overlay_sha,route_count=rebased["route_count"]))
    require(root["directory"]==base["directory"] and all(root["assets"][k]==v for k,v in base["assets"].items()),"base mutation")
    require(len(enc(root))<=4*1024*1024,"composite root size")
    (out/ROOT).write_bytes(enc(root))
    return dict(base_root_sha256=base_sha,combined_root_sha256=sha(enc(root)),overlay_root_sha256=overlay_sha,base_routes=base["route_count"],authorial_routes=rebased["route_count"],combined_routes=root["route_count"],base_packs=base["assets"],new_packs=rebased["assets"],route_probes=len(routes)*2)
def main():
    ap=argparse.ArgumentParser();ap.add_argument("--output",type=Path,required=True);a=ap.parse_args()
    a.output.mkdir(parents=True,exist_ok=False)
    with tempfile.TemporaryDirectory() as tmp:
        t=Path(tmp);public,_=configure_key(t/"trust");bank_path=t/"bank";revision=unpack_bank(bank_path);result={}
        for family,pin in BASE.items():
            root,raw,sig,receipt=base_input(family,pin,public)
            if family=="lookup":
                dest=a.output/family;dest.mkdir();(dest/ROOT).write_bytes(raw);(dest/"catalog-signature-v2.der").write_bytes(sig)
                result[family]=dict(unchanged=True,root_sha256=sha(raw),routes=root["route_count"],packs=root["assets"])
            else:
                br=json.loads((bank_path/family/ROOT).read_bytes())
                result[family]=compose(family,root,sha(raw),br,bank_path/family,a.output/family,revision)
            (a.output/family/"base-release-receipt.json").write_bytes(enc(receipt))
            print("ARIA_AUTHORIAL_COMPOSITE_FAMILY",family,json.dumps({k:v for k,v in result[family].items() if k not in ("packs","base_packs","new_packs")}),flush=True)
        proof=dict(scope="unsigned_composite_candidate_not_published",generation=GEN,full_proof=PROOF,authorial_revision=revision,source_bank_artifact=BANK[2],source_bank_digest=BANK[3],families=result)
        (a.output/"composition-proof.json").write_bytes(enc(proof))
        print("ARIA_AUTHORIAL_COMPOSITE_COMPLETE",json.dumps(dict(revision=revision,new_routes=sum(x.get("authorial_routes",0) for x in result.values()),new_packs=sum(len(x.get("new_packs",{})) for x in result.values()),lookup_unchanged=True)),flush=True)
if __name__=="__main__":main()
