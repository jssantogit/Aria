#!/usr/bin/env python3
"""Restore a specific proven Aria metadata generation to private local storage.

No deployment, publication, deletion of an active generation or credential embedding.
Use the operator's existing authenticated GitHub CLI. The ten large artifacts are
downloaded and discarded one at a time. A failed restore never activates anything.
"""
import argparse,json,os,re,shutil,stat,subprocess,tempfile,zipfile
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_query_bank import start,ALL_COMPONENTS

REPO="jssantogit/Aria"
HEX=re.compile(r"[0-9a-f]{64}\Z")
HEAD=re.compile(r"[0-9a-f]{40}\Z")
def sha(value):
    require(type(value)==str and HEX.fullmatch(value) is not None,"invalid SHA256")
    return value

def pin_ok(p):
    require(isinstance(p,dict) and type(p.get("run"))==int and p["run"]>0 and type(p.get("artifact_id"))==int and p["artifact_id"]>0,"invalid artifact pin")
    require(type(p.get("head"))==str and HEAD.fullmatch(p["head"]) is not None,"invalid commit pin")
    sha(p.get("zip_sha256"))

def api_json(path):
    raw=subprocess.run(["gh","api",path],check=True,stdout=subprocess.PIPE).stdout
    return json.loads(raw)
def download(pin,path):
    pin_ok(pin);prefix=f"repos/{REPO}/actions"
    r=api_json(f'{prefix}/runs/{pin["run"]}')
    a=api_json(f'{prefix}/artifacts/{pin["artifact_id"]}')
    require(r["head_sha"]==pin["head"] and r["conclusion"]=="success","unverified workflow origin")
    require(a["workflow_run"]["id"]==pin["run"] and a["digest"]=="sha256:"+pin["zip_sha256"] and a["expired"] is False,"unavailable or changed artifact")
    with path.open("xb") as f:
        subprocess.run(["gh","api",f'{prefix}/artifacts/{pin["artifact_id"]}/zip'],check=True,stdout=f)
    require(path.stat().st_size==a["size_in_bytes"] and digest(path)==pin["zip_sha256"],"artifact digest/length mismatch")

def extract_exact(path,dest,expected):
    require(not dest.exists(),"destination exists")
    with zipfile.ZipFile(path) as z:
        infos=z.infolist();names=[i.filename for i in infos]
        require(len(names)==len(set(names)) and set(names)==set(expected),"unexpected or duplicate artifact entry")
        for i in infos:
            mode=(i.external_attr>>16)&0xffff
            require(not i.is_dir() and (not stat.S_IFMT(mode) or stat.S_ISREG(mode)) and not (i.flag_bits&1),"unsupported artifact member")
        require(shutil.disk_usage(dest.parent).free>sum(i.file_size for i in infos),"insufficient staging disk")
        dest.mkdir()
        for i in infos:
            with z.open(i) as src,(dest/i.filename).open("xb") as out:
                shutil.copyfileobj(src,out,1024*1024)
            require((dest/i.filename).stat().st_size==i.file_size,"artifact member size mismatch")
def verify_sums(folder,expected):
    lines=(folder/"SHA256SUMS").read_text().splitlines();seen={}
    for line in lines:
        m=re.fullmatch(r"([0-9a-f]{64}) [ *](.+)",line)
        require(m is not None and m[2] in expected and m[2] not in seen,"invalid inner checksum inventory")
        seen[m[2]]=m[1]
    require(set(seen)==set(expected),"missing inner checksum")
    for name,value in seen.items():require(digest(folder/name)==value,"inner checksum mismatch: "+name)

def fetch(pin,stage,name,expected,downloader=download):
    archive=stage/(name+".zip")
    downloader(pin,archive)
    require(digest(archive)==pin["zip_sha256"],"archive digest")
    folder=stage/name;extract_exact(archive,folder,expected|{"SHA256SUMS"});archive.unlink()
    verify_sums(folder,expected)
    return folder

def validate_proofs(full,global_proof,pins):
    require(full["scope"]=="ten_component_logical_source_package_proof_not_deployed" and full["complete"] and full["artifact_pins"]==pins,"unexpected full package proof")
    require(set(full["components"])==set(ALL_COMPONENTS),"incomplete component proof")
    require(global_proof["scope"]=="global_native_catalog_access_proof_not_deployed" and global_proof["generation"]==full["generation"],"global catalog proof generation mismatch")
    require(global_proof["components"]=={k:full["components"][k] for k in ("base","editions")},"catalog component lineage")
    required={"recordings","videos","artists","release_groups","discogs_artists","discogs_releases","discogs_titles","official_editions"}
    require(set(global_proof["checks"])==required and all(c["deep_tail_exhausted"] and c["first_rows"]>0 for c in global_proof["checks"].values()),"global catalog proof incomplete")
    return sha(full["generation"])

def validate_lookup(folder,fullpath,full,glob):
    manifest=read(folder/"manifest.json");proof=read(folder/"proof.json")
    require(manifest["scope"]=="exact_title_credit_candidate_lookup_not_identity_grant" and manifest["generation"]==full["generation"],"lookup generation mismatch")
    require(manifest["full_package_proof_sha256"]==digest(fullpath) and manifest["database_sha256"]==digest(folder/"title-lookup.sqlite"),"lookup base or digest mismatch")
    require(proof["scope"]=="title_lookup_real_source_candidate_proof_not_identity_grant" and proof["generation"]==full["generation"] and proof["lookup_manifest_sha256"]==digest(folder/"manifest.json") and proof["counts"]==manifest["counts"],"lookup proof mismatch")
    n=manifest["counts"];g=glob["checks"]
    require(n["recording_search"]==g["recordings"]["source_rows"]+g["videos"]["source_rows"] and n["artist_search"]==g["artists"]["source_rows"],"lookup catalog coverage mismatch")
    return dict(database_sha256=manifest["database_sha256"],manifest_sha256=digest(folder/"manifest.json"),proof_sha256=digest(folder/"proof.json"))

def restore(root,pins,proof_pins,downloader=download):
    require(set(pins)==set(ALL_COMPONENTS),"exact ten component pins required")
    require(set(proof_pins)=={"full","global","lookup"},"exact full, global and auxiliary lookup proof pins required")
    for pin in [*pins.values(),*proof_pins.values()]:pin_ok(pin)
    root=Path(root);root.mkdir(mode=0o700,parents=True,exist_ok=True)
    require(root.is_dir() and not root.is_symlink(),"invalid private staging root")
    if os.name=="posix":require(stat.S_IMODE(root.stat().st_mode)&0o077==0,"restore root must be owner-private")
    with tempfile.TemporaryDirectory(prefix=".aria-stage-",dir=root) as td:
        stage=Path(td)
        receipt=fetch(proof_pins["full"],stage,"full-receipt",{"full-proof.json","receipt-pins.json"},downloader)
        cat=fetch(proof_pins["global"],stage,"global-receipt",{"global-catalog-proof.json"},downloader)
        fullpath=receipt/"full-proof.json";catpath=cat/"global-catalog-proof.json"
        full=read(fullpath);glob=read(catpath)
        require(glob["full_package_proof_sha256"]==digest(fullpath),"global proof does not name full receipt")
        generation=validate_proofs(full,glob,pins)
        target=root/generation
        require(not target.exists() and not target.is_symlink(),"generation already present; do not overwrite")
        # Keep receipts and database set in one atomic generation directory.
        for k,(filename,_) in ALL_COMPONENTS.items():
            fetch(pins[k],stage,k,{filename,"manifest.json"},downloader)
        db,m=start(stage,complete=True)
        try:
            require(m["generation"]==generation and m["components"]==full["components"],"restored generation differs from proof")
        finally:db.close()
        lookup=fetch(proof_pins["lookup"],stage,"title-lookup",{"title-lookup.sqlite","manifest.json","proof.json"},downloader)
        lookup_receipt=validate_lookup(lookup,fullpath,full,glob)
        size=sum(p.stat().st_size for p in stage.rglob("*") if p.is_file())
        (stage/"restore-receipt.json").write_text(json.dumps(dict(scope="verified_local_restore_not_activated",generation=generation,artifact_pins=pins,proof_pins=proof_pins,full_proof_sha256=digest(fullpath),
          global_proof_sha256=digest(catpath),title_lookup=lookup_receipt,staged_bytes=size),sort_keys=True)+"\n")
        require(not target.exists() and not target.is_symlink(),"generation already present")
        # Root remains operator-private. No active pointer is changed.
        os.rename(stage,target)
        return dict(generation=generation,directory=str(target),staged_bytes=size,activated=False)
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--root",type=Path,required=True)
    p.add_argument("--pins",type=Path,default=Path(__file__).with_name("aria_index_full_package_pins.json"))
    p.add_argument("--proof-pins",type=Path,default=Path(__file__).with_name("aria_index_restore_proof_pins.json"))
    a=p.parse_args();print(json.dumps(restore(a.root,read(a.pins),read(a.proof_pins)),sort_keys=True))
if __name__=="__main__":main()
