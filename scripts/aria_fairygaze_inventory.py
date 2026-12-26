#!/usr/bin/env python3
"""Inventory only published factual source manifests and file sizes, never Parquet rows."""
import argparse
import hashlib
import json
from pathlib import Path
import re

REPO="fairygaze/music"
REV="06856d4d785dce8b029551bcca4839ee1e4d0ccc"
SOURCES=("applemusic","bandcamp","beatport","deezer","discogs","film-tv","lastfm",
         "metal-archives","musicbrainz","newgrounds","onlineradiobox","soundcloud",
         "vgmdb","youtube-videos","youtube")
VIEWER_ROWS=775718530

def inventory_entry(source,manifest,parts,manifest_hash):
    if manifest.get("source")!=source or manifest.get("schema_version")!=1:
        raise ValueError("manifest source/schema mismatch: "+source)
    if type(manifest.get("rows")) is not int or manifest["rows"]<=0:
        raise ValueError("invalid rows: "+source)
    if type(manifest.get("parts")) is not int or manifest["parts"]!=len(parts) or not parts:
        raise ValueError("invalid part count: "+source)
    if any(type(size) is not int or size<=0 for size in parts.values()):
        raise ValueError("invalid part size: "+source)
    return {"source":source,"declared_rows":manifest["rows"],"parts":len(parts),
            "compressed_bytes":sum(parts.values()),"manifest_sha256":manifest_hash}

def main(output,cache):
    from huggingface_hub import HfApi,hf_hub_download
    api=HfApi(token=False)
    info=api.dataset_info(REPO,revision=REV,token=False)
    if info.sha!=REV: raise ValueError("revision mismatch")
    entries=[]
    for source in SOURCES:
        files=list(api.list_repo_tree(REPO,path_in_repo=source,recursive=False,revision=REV,repo_type="dataset",token=False))
        parts={x.path:x.size for x in files if re.fullmatch(re.escape(source)+r"/part-\d{12}\.parquet",x.path)}
        manifest=next(x for x in files if x.path==source+"/manifest.json")
        if not (0<manifest.size<=4096): raise ValueError("manifest byte budget")
        p=Path(hf_hub_download(REPO,manifest.path,repo_type="dataset",revision=REV,token=False,cache_dir=str(cache),etag_timeout=30))
        data=p.read_bytes()
        if len(data)!=manifest.size: raise ValueError("manifest size mismatch")
        entry=inventory_entry(source,json.loads(data),parts,hashlib.sha256(data).hexdigest())
        entries.append(entry)
        print("SOURCE_INVENTORY",json.dumps(entry,sort_keys=True),flush=True)
    rows=sum(x["declared_rows"] for x in entries)
    bytes_=sum(x["compressed_bytes"] for x in entries)
    card=getattr(info,"card_data",None)
    result={"scope":"manifest_inventory_not_unique_recordings_or_admission","repo":REPO,"revision":REV,
            "created_at":str(info.created_at),"last_modified":str(info.last_modified),
            "declared_license":getattr(card,"license",None) if card else None,
            "sources":entries,"total_declared_rows":rows,"total_compressed_bytes":bytes_,
            "viewer_reported_rows":VIEWER_ROWS,"viewer_count_agrees":rows==VIEWER_ROWS,
            "limitations":["manifest claims only; zero Parquet data downloaded",
                           "no cross-source deduplication or current catalog overlap measured",
                           "provider rights/provenance not established"]}
    output.write_text(json.dumps(result,indent=2)+"\n")
    print("INVENTORY_TOTAL",json.dumps({k:v for k,v in result.items() if k not in ("sources","limitations")},sort_keys=True))

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--output",type=Path,required=True)
    p.add_argument("--cache",type=Path,required=True)
    a=p.parse_args()
    main(a.output,a.cache)
