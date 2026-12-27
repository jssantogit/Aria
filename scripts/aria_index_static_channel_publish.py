#!/usr/bin/env python3
"""Private static v2 distribution gate. No public/latest mutation.
Stage verifies four immutable CI receipts before making private prereleases.
Probe uses only the independent reader token and exact HTTP206 ranges.
Activate is a single guarded contents update, only following a successful probe.
"""
import argparse,base64,collections,functools,gzip,hashlib,io,json,os,re,subprocess,tempfile,time,zipfile
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import Request,build_opener,HTTPRedirectHandler
from urllib.error import HTTPError
from aria_source_index import require,digest,read
from aria_index_static_v2 import get_page,PAGE
from aria_index_static_lookup import route_for
from aria_index_paged_catalog import enc,sha,RAW_LIMIT

REPO="jssantogit/Aria-Index"
SOURCE="jssantogit/Aria"
CHANNEL="channels/catalog-v2.json"
FAMILIES=("catalog","genre","entities","lookup")
ROOT="catalog-root-v2.json"
SIG="catalog-signature-v2.der"
PROOF="projection-proof.json"
PACK=re.compile(r"catalog-pack-[0-9]{5}\.bin\Z")
HASH=re.compile(r"[0-9a-f]{64}\Z")
MAX_ROOT=4*1024*1024
MAX_PACK=1_000_000_000
MAX_RANGE=1024*1024
SCOPE="complete_static_projection_reconciled_not_published"

def gh(*args,token=None,body=None):
    env=os.environ.copy()
    if token:env["GH_TOKEN"]=token
    return subprocess.run(["gh",*args],input=body,env=env,check=True,stdout=subprocess.PIPE).stdout
def api(path,**kw):return json.loads(gh("api",path,**kw))
def private():
    r=api("repos/"+REPO);require(r["full_name"]==REPO and r["private"] is True and r["default_branch"]=="main","destination privacy/default branch")
def latest():
    r=api("repos/"+REPO+"/releases/latest");return (r["id"],r["tag_name"])
def asset_bytes(asset_id,limit):
    data=gh("api","-H","Accept: application/octet-stream",f"repos/{REPO}/releases/assets/{asset_id}")
    require(0<len(data)<=limit,"bounded asset")
    return data
def verify_sig(data,sig,public):
    require(len(sig)<=80,"signature size")
    with tempfile.TemporaryDirectory() as td:
        p=Path(td);(p/"data").write_bytes(data);(p/"sig").write_bytes(sig)
        subprocess.run(["openssl","dgst","-sha256","-verify",str(public),"-signature",str(p/"sig"),str(p/"data")],check=True,stdout=subprocess.DEVNULL)
def sign(data,private_key,public):
    with tempfile.TemporaryDirectory() as td:
        p=Path(td);(p/"data").write_bytes(data)
        subprocess.run(["openssl","dgst","-sha256","-sign",str(private_key),"-out",str(p/"sig"),str(p/"data")],check=True)
        sig=(p/"sig").read_bytes();verify_sig(data,sig,public);return sig
def configure_key(folder,with_private=False):
    folder.mkdir(mode=0o700,exist_ok=True)
    der=folder/"public.der";pem=folder/"public.pem"
    der.write_bytes(base64.b64decode(os.environ["MB_PUBLIC"],validate=True))
    subprocess.run(["openssl","pkey","-pubin","-inform","DER","-in",str(der),"-out",str(pem)],check=True)
    if with_private:
        key=folder/"key.pem";key.write_text(os.environ["MB_PRIVATE"]+"\n");key.chmod(0o600)
        derived=subprocess.run(["openssl","pkey","-in",str(key),"-pubout","-outform","DER"],check=True,stdout=subprocess.PIPE).stdout
        require(derived==der.read_bytes(),"wrong signing key");return pem,key
    return pem,None

def required_projection_job(pin,run):
    family=pin["family"];tag=pin["tag"]
    base="aria-static-v2-"+family+"-"
    revision=family=="genre" and tag.endswith("-r-"+pin["root_sha256"][:16]) and tag.startswith(base)
    if revision:
        require(run["path"]==".github/workflows/aria-index-genre-revision-real.yml" and run["conclusion"]=="success","genre revision run origin")
        return "project","aria-static-v2-genre-induction-revision-proof"
    return "project ("+family+")","aria-static-v2-"+family+"-proof"

def exact_zip(proof_pin):
    token=os.environ["ARIA_SOURCE_TOKEN"]
    run=api(f"repos/{SOURCE}/actions/runs/{proof_pin['run']}",token=token)
    require(run["head_sha"]==proof_pin["head"] and run["status"]=="completed","source run pin")
    jobs=api(f"repos/{SOURCE}/actions/runs/{proof_pin['run']}/jobs?per_page=100",token=token)["jobs"]
    job_name,artifact_name=required_projection_job(proof_pin,run)
    require(any(j["name"]==job_name and j["conclusion"]=="success" for j in jobs),"family run not green")
    a=api(f"repos/{SOURCE}/actions/artifacts/{proof_pin['artifact_id']}",token=token)
    require(a["name"]==artifact_name and a["workflow_run"]["id"]==proof_pin["run"] and a["digest"]=="sha256:"+proof_pin["artifact_sha256"] and not a["expired"],"proof artifact pin")
    z=gh("api",f"repos/{SOURCE}/actions/artifacts/{proof_pin['artifact_id']}/zip",token=token)
    require(len(z)<20*1024*1024 and sha(z)==proof_pin["artifact_sha256"],"artifact bytes")
    with zipfile.ZipFile(io.BytesIO(z)) as archive:
        names=archive.namelist();wanted={ROOT,SIG,PROOF,"SHA256SUMS","release-receipt.json"}
        require(len(names)==len(wanted) and set(names)==wanted and sum(i.file_size for i in archive.infolist())<20*1024*1024,"proof zip inventory")
        return {n:archive.read(n) for n in names}
def expected_release_tag(family,generation,root_sha,revision):
    require(family in FAMILIES and HASH.fullmatch(generation) and HASH.fullmatch(root_sha),"release tag lineage")
    base="aria-static-v2-"+family+"-"+generation[:16]
    if revision is None:return base
    require(family=="genre" and isinstance(revision,dict) and revision,"only a verified genre supplement may revise a frozen generation")
    return base+"-r-"+root_sha[:16]

def validate_revision_transition(prior,generation,families,revision):
    if prior is None:
        require(revision is None,"revision requires an activated base generation")
        return
    if revision is None:
        require(prior["generation"]!=generation,"same-generation replacement requires a verified revision")
        return
    require(prior["generation"]==generation,"revision base changed")
    require(all(prior["families"][k]==families[k] for k in FAMILIES if k!="genre"),"genre revision changed another family")
    require(prior["families"]["genre"]["root_sha256"]!=families["genre"]["root_sha256"],"revision identical to active genre root")

def validate_supplement_evidence(probes,route,label,total,page):
    required={"inferred","signed"} if label in ("progressive death metal","raw black metal") else {"inferred"}
    require(set(probes[route])==required,"missing supplemental evidence "+route)
    for category,probe in probes[route].items():
        n,i=probe["page"],probe["row"]
        require(type(n) is int and type(i) is int and n>=0 and 0<=i<50 and 50*n+i<total,"evidence position")
        evidence=probe["evidence"]
        require((category=="inferred" and evidence.startswith("inferred_from_")) or
                (category=="signed" and evidence=="musicbrainz_signed_community_tag"),"evidence class")
        actual=page("genre",route,n)["rows"][i]
        require(actual["identity"]==probe["identity"] and actual["evidence"]==evidence,"remote evidence identity "+route)

def validate_root(root,proof,raw,family,request):
    require(root["schema"]==2 and root["scope"]=="github_static_typed_catalog_candidate_not_production" and root["generation"]==request["generation"] and root["page_size"]==50,"root scope/generation")
    require(root["provenance"]["family"]==family and root["provenance"]["full_proof_sha256"]==request["full_proof_sha256"],"root family/lineage")
    require(proof["scope"]==SCOPE and proof["family"]==family and proof["generation"]==request["generation"] and proof["full_proof_sha256"]==request["full_proof_sha256"] and proof["root_sha256"]==sha(raw) and proof["independent_counts_equal"] is True,"projection receipt")
    revision=root["provenance"].get("genre_revision")
    require(revision==proof.get("genre_revision"),"genre revision receipt mismatch")
    expected_release_tag(family,request["generation"],sha(raw),revision)
    assets=root["assets"];require(0<len(assets)<=995 and proof["packs"]==len(assets) and proof["bytes"]==sum(a["size"] for a in assets.values()),"pack totals")
    require(all(PACK.fullmatch(n) and type(a["size"])==int and 0<a["size"]<=MAX_PACK and HASH.fullmatch(a["sha256"]) for n,a in assets.items()),"pack inventory")
    require(proof["total_rows"]==sum(proof["section_totals"].values()) and proof["total_rows"]>0,"section totals")
def inventory(root,files,release,pin):
    require(release["id"]==pin["release_id"] and release["tag_name"]==pin["tag"] and (release["draft"] or release["prerelease"]),"private stage identity")
    expected={n:dict(size=a["size"],sha256=a["sha256"]) for n,a in root["assets"].items()}
    for n in (ROOT,SIG,PROOF,"SHA256SUMS"):expected[n]=dict(size=len(files[n]),sha256=sha(files[n]))
    assets={a["name"]:a for a in release["assets"]}
    require(len(assets)==len(release["assets"]) and set(assets)==set(expected),"asset inventory mismatch")
    for n,e in expected.items():
        a=assets[n];require(a["state"]=="uploaded" and a["size"]==e["size"] and a["digest"]=="sha256:"+e["sha256"] and type(a["id"])==int and a["id"]>0,"asset bytes pin "+n)
    def entry(n):return {k:assets[n][k] for k in ("id","size")}
    return dict(root=entry(ROOT),root_sha256=sha(files[ROOT]),signature=entry(SIG),packs={n:entry(n) for n in root["assets"]})
def current_channel(public):
    tree=api("repos/"+REPO+"/git/trees/main?recursive=1")
    require(not tree["truncated"],"channel tree truncated")
    matches=[x for x in tree["tree"] if x["path"]==CHANNEL]
    if not matches:return None,0,None
    require(len(matches)==1 and matches[0]["type"]=="blob","channel path")
    r=api("repos/"+REPO+"/contents/"+CHANNEL+"?ref=main")
    require(r["sha"]==matches[0]["sha"] and r["type"]=="file" and r["size"]<=MAX_ROOT,"channel blob changed")
    envelope=json.loads(base64.b64decode(r["content"]));data=base64.b64decode(envelope["payload"],validate=True);sig=base64.b64decode(envelope["signature"],validate=True)
    verify_sig(data,sig,public);p=json.loads(data)
    require(p["schema"]==2 and p["scope"]=="aria_static_channel_v2" and type(p["sequence"])==int and p["sequence"]>0,"existing channel signature/schema")
    return r["sha"],p["sequence"],p

def stage(request,out,public,private_key):
    private();before=latest();require(re.fullmatch(r"musicbrainz-[0-9]+",before[1]),"compact latest pin")
    require(set(request["families"])==set(FAMILIES) and HASH.fullmatch(request["generation"]) and HASH.fullmatch(request["full_proof_sha256"]),"request lineage")
    families={};roots={};releases={};ids=set();out.mkdir(exist_ok=True)
    # All four independently authenticated before mutating any release visibility.
    for family in FAMILIES:
        pin=dict(request["families"][family],family=family)
        files=exact_zip(pin);raw=files[ROOT]
        require(len(raw)<=MAX_ROOT and sha(raw)==pin["root_sha256"],"root pin")
        verify_sig(raw,files[SIG],public)
        root=json.loads(raw);proof=json.loads(files[PROOF]);validate_root(root,proof,raw,family,request)
        require(pin["tag"]==expected_release_tag(family,request["generation"],sha(raw),root["provenance"].get("genre_revision")),"tag namespace")
        rel=api("repos/"+REPO+"/releases/"+str(pin["release_id"]))
        family_pin=inventory(root,files,rel,pin)
        for name in (ROOT,SIG,PROOF,"SHA256SUMS"):
            a=next(a for a in rel["assets"] if a["name"]==name);require(asset_bytes(a["id"],MAX_ROOT)==files[name],"metadata asset readback")
        all_ids=[family_pin["root"]["id"],family_pin["signature"]["id"]]+[p["id"] for p in family_pin["packs"].values()]
        require(not ids.intersection(all_ids) and len(set(all_ids))==len(all_ids),"shared asset")
        ids.update(all_ids);families[family]=family_pin;roots[family]=root;releases[family]=rel
        (out/(family+"-root.json")).write_bytes(raw)
        if family=="genre" and root["provenance"].get("genre_revision") is not None:
            (out/"genre-revision-proof.json").write_bytes(files[PROOF])
    route_map=roots["genre"]["provenance"]["genre_routes"]
    require(0<len(route_map)<=3000 and all(isinstance(k,str) and 0<len(k)<=256 and isinstance(v,str) and re.fullmatch(r"[A-Za-z0-9_.:-]{1,200}",v) for k,v in route_map.items()),"genre map")
    existing,seq,prior=current_channel(public)
    validate_revision_transition(prior,request["generation"],families,roots["genre"]["provenance"].get("genre_revision"))
    for family,rel in releases.items():
        if rel["draft"]:
            gh("release","edit",rel["tag_name"],"--repo",REPO,"--draft=false","--prerelease","--latest=false")
        check=api("repos/"+REPO+"/releases/"+str(rel["id"]))
        require(not check["draft"] and check["prerelease"] and check["tag_name"]==rel["tag_name"] and latest()==before,"nonlatest transition")
        require({a["name"]:(a["id"],a["size"],a["digest"]) for a in check["assets"]}=={a["name"]:(a["id"],a["size"],a["digest"]) for a in rel["assets"]},"release assets changed")
    payload=dict(schema=2,scope="aria_static_channel_v2",generation=request["generation"],sequence=seq+1,families=families,genre_routes=route_map)
    data=enc(payload);require(len(data)<=2*1024*1024,"channel payload size")
    signature=sign(data,private_key,public)
    envelope=enc(dict(payload=base64.b64encode(data).decode(),signature=base64.b64encode(signature).decode()))
    require(len(envelope)<=MAX_ROOT,"channel envelope size")
    (out/"envelope.json").write_bytes(envelope)
    receipt=dict(generation=request["generation"],sequence=seq+1,previous_blob=existing,latest=list(before),envelope_sha256=sha(envelope),release_ids={k:v["id"] for k,v in releases.items()})
    (out/"stage.json").write_bytes(enc(receipt));print("ARIA_STATIC_CHANNEL_STAGED "+json.dumps(receipt),flush=True)

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):return None
class RangeTransport:
    def __init__(self,token):
        require(bool(token),"read-only token absent")
        self.token=token;self.opener=build_opener(NoRedirect);self.calls=0;self.bytes=0
    def read(self,pin,start,length):
        require(type(start)==int and type(length)==int and 0<=start and 0<length<=MAX_RANGE and start+length<=pin["size"],"range bounds")
        end=start+length-1;h={"Range":f"bytes={start}-{end}","Accept-Encoding":"identity"}
        url=f"https://api.github.com/repos/{REPO}/releases/assets/{pin['id']}"
        try:r=self.opener.open(Request(url,headers=dict(h,Accept="application/octet-stream",Authorization="Bearer "+self.token)),timeout=30)
        except HTTPError as e:
            if e.code not in (301,302,303,307,308):raise
            dest=e.headers["Location"];u=urlsplit(dest)
            require(u.scheme=="https" and not u.username and not u.password and u.hostname in {"release-assets.githubusercontent.com","objects.githubusercontent.com"} and u.port in (None,443),"unexpected redirect")
            r=self.opener.open(Request(dest,headers=h),timeout=30)
        with r:
            require(r.status==206 and r.headers["Content-Range"]==f"bytes {start}-{end}/{pin['size']}","exact HTTP206 required")
            data=r.read(length+1);require(len(data)==length,"range length")
        self.calls+=1;self.bytes+=length;return data
    @functools.lru_cache(maxsize=128)
    def block(self,asset_id,size,offset,length,raw_length,hash_value):
        data=self.read(dict(id=asset_id,size=size),offset,length)
        require(sha(data)==hash_value and 0<raw_length<=RAW_LIMIT,"signed block hash/raw length")
        with gzip.GzipFile(fileobj=io.BytesIO(data)) as f:raw=f.read(raw_length+1)
        require(len(raw)==raw_length,"bounded decompression")
        return json.loads(raw)
    def reader(self,pins):
        def block(_path,root,ref):
            a=pins.get(ref["asset"]);require(a and a["size"]==root["assets"][ref["asset"]]["size"],"range asset pin")
            return self.block(a["id"],a["size"],ref["offset"],ref["length"],ref["raw_length"],ref["sha256"])
        return block
def decode_envelope(path,public):
    env=read(path);p=base64.b64decode(env["payload"],validate=True);s=base64.b64decode(env["signature"],validate=True);verify_sig(p,s,public);return json.loads(p)
def probe(out,public):
    private();receipt=read(out/"stage.json");payload=decode_envelope(out/"envelope.json",public)
    require(sha((out/"envelope.json").read_bytes())==receipt["envelope_sha256"] and payload["generation"]==receipt["generation"] and payload["sequence"]==receipt["sequence"],"staged envelope")
    transport=RangeTransport(os.environ["GH_TOKEN"]);roots={};readers={};start=time.monotonic()
    for f,pin in payload["families"].items():
        rel=api("repos/"+REPO+"/releases/"+str(receipt["release_ids"][f]))
        require(not rel["draft"] and rel["prerelease"],"readonly release access")
        raw=asset_bytes(pin["root"]["id"],MAX_ROOT);sig=asset_bytes(pin["signature"]["id"],80)
        require(len(raw)==pin["root"]["size"] and len(sig)==pin["signature"]["size"] and sha(raw)==pin["root_sha256"] and raw==(out/(f+"-root.json")).read_bytes(),"readonly root")
        verify_sig(raw,sig,public);roots[f]=json.loads(raw)
        require(rel["tag_name"]==expected_release_tag(f,payload["generation"],pin["root_sha256"],roots[f]["provenance"].get("genre_revision")),"readonly release tag")
        readers[f]=transport.reader(pin["packs"])
    def page(f,route,n=0):
        return get_page(None,roots[f],route,None if n==0 else dict(generation=payload["generation"],route=route,page=n),readers[f])
    def exact(kind,key):
        route=route_for(kind,key);first=page("lookup",route)
        if not first["rows"]:return []
        n=(first["total"]+PAGE-1)//PAGE;lo=0;hi=n
        while lo<hi:
            mid=(lo+hi)//2
            if page("lookup",route,mid)["rows"][-1]["key"]<key:lo=mid+1
            else:hi=mid
        rows=[]
        for i in range(lo,n):
            p=page("lookup",route,i)
            for row in p["rows"]:
                if row["key"]>key:return rows
                if row["key"]==key:rows.append(row)
        return rows
    catalogs={};pointers=0
    for sec in ("recordings","videos","artists","release_groups","official_editions","discogs_artists","discogs_releases","discogs_titles"):
        route="catalog/"+sec;first=page("catalog",route);require(first["total"]>50,"full catalog section")
        middle=page("catalog",route,first["total"]//100);tail=page("catalog",route,(first["total"]-1)//50)
        require(tail["next"] is None and len(first["rows"])==len(middle["rows"])==50,"catalog page traversal")
        catalogs[sec]=first["total"]
        for p in (first,middle,tail):
            for row in (p["rows"][0],p["rows"][-1]):
                ident=row["identity"];ns=ident["namespace"]
                if not ns.startswith("musicbrainz_"):continue
                matches=exact(ns,ident["id"]);require(len(matches)==1,"UUID pointer unique")
                ptr=matches[0];actual=page("catalog",ptr["catalog_route"],ptr["catalog_page"])["rows"][ptr["catalog_row"]]
                require(actual["identity"]==ident,"cross-family pointer mismatch");pointers+=1
    genre={}
    for label in ("progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop"):
        segment=payload["genre_routes"].get(label)
        require(segment is not None,"genre route "+label)
        r="genre/"+segment+"/tracks";first=page("genre",r);require(first["total"]>0,"genre direct rows")
        tail=page("genre",r,(first["total"]-1)//50);require(tail["next"] is None,"genre tail")
        genre[label]=first["total"]
    if roots["genre"]["provenance"].get("genre_revision") is not None:
        revision=read(out/"genre-revision-proof.json")
        require(revision["genre_revision"]==roots["genre"]["provenance"]["genre_revision"] and revision["root_sha256"]==payload["families"]["genre"]["root_sha256"],"revision proof lineage")
        # Test specifically the newly admitted shelves, including a formerly empty route.
        labels=("progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop","t-pop","k-pop","j-pop")
        supplement="supplement_artifact" in revision["genre_revision"]
        if supplement:labels+=("progressive death metal","raw black metal")
        for label in labels:
            segment=payload["genre_routes"][label]
            for section in ("tracks","albums","artists","singles_eps","other_releases","related_releases","related_artists"):
                route="genre/"+segment+"/"+section
                expected=revision["route_counts"][route]
                first=page("genre",route)
                require(first["total"]==expected,"revision total "+route)
                if section=="tracks":require(expected>0,"required genre track section empty "+route)
                if expected:
                    tail=page("genre",route,(expected-1)//50)
                    require(tail["next"] is None,"revision tail "+route)
                    if section=="tracks":
                        if supplement:
                            validate_supplement_evidence(revision["supplement_evidence_probes"],route,label,expected,page)
                        else:
                            require(any(r["evidence"].startswith("inferred_from_") for r in tail["rows"]),"missing inferred track evidence "+route)
                        genre[label]=expected
                else:require(not first["rows"] and first["next"] is None,"revision empty "+route)
    aid="49204a7a-ed85-407a-828f-6fd46f1d8126"
    rec=page("entities","entity/musicbrainz_artist/"+aid+"/artist_recordings")
    groups=page("entities","entity/musicbrainz_artist/"+aid+"/artist_release_groups")
    require(rec["total"]>0 and groups["total"]>0,"artist discography")
    editions=tracks=0
    for g in groups["rows"][:20]:
        ep=page("entities","entity/musicbrainz_release_group/"+g["identity"]["id"]+"/group_editions")
        if not ep["rows"]:continue
        for e in ep["rows"][:5]:
            tp=page("entities","entity/musicbrainz_release/"+e["identity"]["id"]+"/edition_tracks")
            if tp["total"]:
                editions=ep["total"];tracks=tp["total"];break
        if tracks:break
    require(tracks>0,"official edition tracks")
    title_ids=set()
    for key in ("get up","newjeans get up","newjeans newjeans get up"):
        title_ids.update(r["identity"]["id"] for r in exact("title",key) if not r["is_video"] and aid in r["credited_artist_ids"])
    require(len(title_ids)==2,"exact credited title candidates")
    require(latest()==tuple(receipt["latest"]),"latest changed")
    proof=dict(scope="private_static_v2_independent_http206_verified",generation=payload["generation"],envelope_sha256=receipt["envelope_sha256"],sequence=payload["sequence"],catalog_totals=catalogs,genre_totals=genre,cross_family_pointers=pointers,artist_recordings=rec["total"],artist_groups=groups["total"],edition_count=editions,edition_tracks=tracks,title_candidates=len(title_ids),http206_requests=transport.calls,range_bytes=transport.bytes,seconds=round(time.monotonic()-start,2))
    (out/"reader-proof.json").write_bytes(enc(proof));print("ARIA_STATIC_CHANNEL_READER_PROOF "+json.dumps(proof),flush=True)

def activate(out,public):
    private();r=read(out/"stage.json");p=read(out/"reader-proof.json");raw=(out/"envelope.json").read_bytes();payload=decode_envelope(out/"envelope.json",public)
    require(p["scope"]=="private_static_v2_independent_http206_verified" and p["generation"]==r["generation"]==payload["generation"] and p["envelope_sha256"]==r["envelope_sha256"]==sha(raw) and p["sequence"]==r["sequence"]==payload["sequence"] and p["http206_requests"]>0 and p["cross_family_pointers"]>0,"missing independent reader proof")
    prior,seq,_=current_channel(public)
    require(prior==r["previous_blob"] and seq+1==r["sequence"] and latest()==tuple(r["latest"]),"channel changed before activation")
    body=dict(message="Activate verified private Aria Index static v2 generation "+payload["generation"][:16],content=base64.b64encode(raw).decode(),branch="main")
    if prior:body["sha"]=prior
    response=json.loads(gh("api","-X","PUT","repos/"+REPO+"/contents/"+CHANNEL,"--input","-",body=enc(body)))
    installed=api("repos/"+REPO+"/contents/"+CHANNEL+"?ref=main")
    require(base64.b64decode(installed["content"])==raw and latest()==tuple(r["latest"]),"channel activation readback")
    print("ARIA_STATIC_CHANNEL_ACTIVATED "+json.dumps(dict(generation=payload["generation"],sequence=payload["sequence"],commit=response["commit"]["sha"],blob=installed["sha"],sha256=sha(raw))),flush=True)

def main():
    a=argparse.ArgumentParser();a.add_argument("mode",choices=("stage","probe","activate"));a.add_argument("--request",type=Path);a.add_argument("--output",type=Path,required=True);args=a.parse_args()
    with tempfile.TemporaryDirectory() as td:
        public,key=configure_key(Path(td),args.mode=="stage")
        if args.mode=="stage":stage(read(args.request),args.output,public,key)
        elif args.mode=="probe":probe(args.output,public)
        else:activate(args.output,public)
if __name__=="__main__":main()
