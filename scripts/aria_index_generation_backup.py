#!/usr/bin/env python3
"""Preserve pinned ZIPs of a validated Aria metadata generation in its private release repo.
A draft never changes the compact client's latest release. Read back every part.
"""
import argparse,hashlib,json,os,re,subprocess,tempfile
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_restore import download,pin_ok,restore,sha
from aria_index_query_bank import ALL_COMPONENTS

REPO="jssantogit/Aria-Index"
GEN="af22953022f736739c20156755fcf1c375bda983c32088f3d826d255e09c4228"
TAG="aria-full-generation-"+GEN[:16]
PART=1_500_000_000
NAMES=set(ALL_COMPONENTS)|{"full","global","lookup"}

def call(*args,token=None):
    env=os.environ.copy()
    if token:env["GH_TOKEN"]=token
    return subprocess.run(["gh",*args],env=env,check=True,stdout=subprocess.PIPE,text=True).stdout

def private(token=None):
    data=json.loads(call("api","repos/"+REPO,token=token))
    require(data["private"] is True and data["full_name"]==REPO,"destination must remain private")

def release(token=None,tag=TAG):
    return json.loads(call("release","view",tag,"--repo",REPO,"--json","tagName,isDraft,url,assets",token=token))

def latest(token):
    return call("release","view","--repo",REPO,"--json","tagName","--jq",".tagName",token=token).strip()

def pieces(path,name,folder,part_size=PART):
    require(name in NAMES and 0<part_size<=PART,"invalid split")
    with path.open("rb") as f:
        i=0
        while True:
            chunk=folder/f"{name}.zip.part-{i:03d}"
            h=hashlib.sha256();n=0
            with chunk.open("xb") as out:
                while n<part_size:
                    block=f.read(min(1024*1024,part_size-n))
                    if not block:break
                    out.write(block);h.update(block);n+=len(block)
            if not n:chunk.unlink();break
            yield chunk,dict(name=chunk.name,size=n,sha256=h.hexdigest())
            i+=1
    require(i>0,"empty archive")

def validate_entry(name,entry,pin):
    require(name in NAMES and entry["pin"]==pin,"backup pin mismatch")
    parts=entry["parts"];require(isinstance(parts,list) and 0<len(parts)<1000,"missing parts")
    for i,p in enumerate(parts):
        require(p["name"]==f"{name}.zip.part-{i:03d}" and type(p["size"])==int and 0<p["size"]<=PART,"invalid part inventory")
        sha(p["sha256"])
    require(sum(p["size"] for p in parts)==entry["bytes"],"invalid archive length")

def assemble(name,entry,pin,destination,get):
    validate_entry(name,entry,pin)
    h=hashlib.sha256()
    try:
        with destination.open("xb") as out:
            for part in entry["parts"]:
                with tempfile.TemporaryDirectory(dir=destination.parent) as td:
                    p=Path(td)/part["name"];get(part["name"],p)
                    require(p.is_file() and not p.is_symlink() and p.stat().st_size==part["size"] and digest(p)==part["sha256"],"part readback digest")
                    with p.open("rb") as f:
                        while block:=f.read(1024*1024):
                            out.write(block);h.update(block)
        require(destination.stat().st_size==entry["bytes"] and h.hexdigest()==pin["zip_sha256"],"reconstructed archive digest")
    except Exception:
        # Caller owns an empty staging directory; never delete a preexisting path.
        raise

def get_asset(name,dest,token=None,tag=TAG):
    call("release","download",tag,"--repo",REPO,"--pattern",name,"--output",str(dest),token=token)

def publish(pins,proof_pins,work,token):
    require(bool(token),"missing existing private release credential")
    allpins=dict(pins,**proof_pins);require(set(allpins)==NAMES,"incorrect backup inventory")
    for p in allpins.values():pin_ok(p)
    private(token);before=latest(token)
    # Refuse to overwrite any existing draft or completed release.
    tags=json.loads(call("release","list","--repo",REPO,"--limit","100","--json","tagName",token=token))
    require(not any(t["tagName"]==TAG for t in tags),"draft already exists; inspect before retry")
    call("release","create",TAG,"--repo",REPO,"--draft","--title",TAG,"--notes",
         "Private immutable-source backup, not latest or deployed. MusicBrainz CC0 core and CC BY-NC-SA 3.0 supplementary, Discogs community metadata CC0, Wikidata and AcousticBrainz CC0; component manifests contain source provenance. Metadata, no media/playback grants.",token=token)
    entries={}
    for name,pin in sorted(allpins.items()):
        with tempfile.TemporaryDirectory(dir=work) as td:
            folder=Path(td);archive=folder/"source.zip";download(pin,archive)
            parts=[];remote_hash=hashlib.sha256()
            for local,part in pieces(archive,name,folder):
                private(token)
                call("release","upload",TAG,"--repo",REPO,str(local),token=token)
                rb=folder/"readback";get_asset(part["name"],rb,token)
                require(rb.stat().st_size==part["size"] and digest(rb)==part["sha256"],"private part readback mismatch")
                with rb.open("rb") as f:
                    while block:=f.read(1024*1024):remote_hash.update(block)
                parts.append(part);rb.unlink();local.unlink()
            require(remote_hash.hexdigest()==pin["zip_sha256"],"remote archive reconstruction differs")
            entries[name]=dict(pin=pin,bytes=archive.stat().st_size,parts=parts)
            print("ARIA_BACKUP_COMPONENT "+json.dumps(dict(name=name,bytes=archive.stat().st_size,parts=len(parts))),flush=True)
    manifest=dict(scope="private_full_generation_backup_readback_verified_not_deployed",generation=GEN,entries=entries)
    p=work/"backup-manifest.json";p.write_text(json.dumps(manifest,sort_keys=True)+"\n")
    call("release","upload",TAG,"--repo",REPO,str(p),token=token)
    rb=work/"manifest-readback.json";get_asset(p.name,rb,token);require(digest(rb)==digest(p),"backup manifest readback")
    info=release(token);expected={x["name"]:x["size"] for e in entries.values() for x in e["parts"]};expected[p.name]=p.stat().st_size
    require(info["isDraft"] and info["tagName"]==TAG and {a["name"]:a["size"] for a in info["assets"]}==expected,"draft inventory mismatch")
    private(token);require(latest(token)==before,"latest release changed")
    print("ARIA_FULL_BACKUP "+json.dumps(dict(generation=GEN,tag=TAG,url=info["url"],assets=len(expected),bytes=sum(e["bytes"] for e in entries.values()),manifest_sha256=digest(p))),flush=True)

def restore_backup(root,pins,proof_pins,tag=TAG,expected_manifest_sha256=None):
    private()
    allpins=dict(pins,**proof_pins)
    require(set(allpins)==NAMES,"incorrect restore inventory")
    with tempfile.TemporaryDirectory() as td:
        p=Path(td)/"backup-manifest.json";get_asset(p.name,p,tag=tag)
        if expected_manifest_sha256 is not None:require(digest(p)==expected_manifest_sha256,"backup manifest pin mismatch")
        m=read(p)
        require(m["scope"]=="private_full_generation_backup_readback_verified_not_deployed" and m["generation"]==GEN and set(m["entries"])==NAMES,"wrong backup manifest")
        by_id={}
        for name,pin in allpins.items():
            e=m["entries"][name];validate_entry(name,e,pin);by_id[pin["artifact_id"]]=(name,e)
        def down(pin,dest):
            name,e=by_id[pin["artifact_id"]]
            assemble(name,e,pin,dest,lambda n,p:get_asset(n,p,tag=tag))
        return restore(root,pins,proof_pins,down)

def main():
    p=argparse.ArgumentParser();p.add_argument("mode",choices=["publish","restore"]);p.add_argument("--root",type=Path,required=True);a=p.parse_args()
    here=Path(__file__).parent
    pins=read(here/"aria_index_full_package_pins.json");pp=read(here/"aria_index_restore_proof_pins.json")
    if a.mode=="publish":
        a.root.mkdir(parents=True,exist_ok=True);publish(pins,pp,a.root,os.environ.get("ARIA_BACKUP_TOKEN"))
    else:print(json.dumps(restore_backup(a.root,pins,pp)))
if __name__=="__main__":main()
