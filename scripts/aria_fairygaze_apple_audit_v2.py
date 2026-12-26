#!/usr/bin/env python3
"""Bounded, offline factual metadata audit; no production index or provider calls."""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import re
import unicodedata
from urllib.parse import parse_qs, urlsplit

REPO = "fairygaze/music"
REV = "06856d4d785dce8b029551bcca4839ee1e4d0ccc"
SOURCE = "applemusic"
FIELDS = ["source","artist_key","artist_name","album","title","track_id",
          "track_url","release_id","release_url","duration","identity_key"]
ID = re.compile(r"[1-9][0-9]{0,11}")
MAX_FILE = 64 * 1024 * 1024
MAX_BYTES = 512 * 1024 * 1024
PARTS = 16
STEP = 4

def require(ok, reason):
    if not ok:
        raise ValueError(reason)

def norm(s):
    return " ".join(unicodedata.normalize("NFC", s).casefold().split()) if isinstance(s,str) else ""

def loose(s):
    # Diagnostic only, never a candidate admission rule; keep diacritics and version words.
    return " ".join("".join(c if c.isalnum() or unicodedata.category(c).startswith("M") else " "
                           for c in unicodedata.normalize("NFKC", s).casefold()).split())

def diff_fields(key, dur, other_key, other_dur):
    result = set()
    for name, left, right in zip(("credit", "title"), key, other_key):
        if left != right:
            result.add(name + ("_format" if loose(left) == loose(right) else "_content"))
    delta = abs(dur-other_dur)
    if delta > 2000:
        result.add("duration_2_to_5s" if delta <= 5000 else
                   "duration_5_to_15s" if delta <= 15000 else "duration_over_15s")
    return result

def artist_key_kind(key):
    if not isinstance(key, str) or not key:
        return "missing"
    if key.startswith("applemusic:name:"):
        return "name_namespace"
    # A numeric key is a claim, not a verified Apple artist ID.
    if re.fullmatch(r"applemusic:(?:(?:artist|id):)?[1-9][0-9]{0,11}", key):
        return "numeric_claim"
    return "other"

def native_id(v):
    return v if isinstance(v,str) and ID.fullmatch(v) else None

def duration_ms(v):
    if not isinstance(v,str) or not re.fullmatch(r"\d{1,3}:[0-5]\d(?::[0-5]\d)?",v):
        return None
    n=list(map(int,v.split(":")))
    s=n[0]*60+n[1] if len(n)==2 else n[0]*3600+n[1]*60+n[2]
    return 1000*s if 0<s<=86400 else None

def parse_apple_url(v):
    if not isinstance(v,str):
        return None
    try:
        p=urlsplit(v); parts=p.path.strip("/").split("/")
        if p.scheme!="https" or p.hostname!="music.apple.com" or p.username or p.password or p.port is not None or p.fragment:
            return None
        if len(parts) not in (3,4) or not re.fullmatch("[a-z]{2}",parts[0]):
            return None
        typ=parts[1]; last=native_id(parts[-1]); q=parse_qs(p.query,keep_blank_values=True)
        if not last:
            return None
        if typ=="album":
            if "i" not in q:
                return ("album",last,None,parts[0])
            if len(q["i"])==1 and native_id(q["i"][0]):
                return ("song",q["i"][0],last,parts[0])
        if typ=="song" and "i" not in q:
            return ("song",last,None,parts[0])
        if typ=="artist" and "i" not in q:
            return ("artist",last,None,parts[0])
    except ValueError:
        pass
    return None

def check(row):
    if row["source"]!=SOURCE:
        return None,"wrong_source"
    track=native_id(row["track_id"]); release=native_id(row["release_id"])
    url=parse_apple_url(row["track_url"]); album=parse_apple_url(row["release_url"])
    if not track or not release:
        return None,"invalid_id"
    if not url or url[0]!="song" or url[1]!=track or (url[2] is not None and url[2]!=release):
        return None,"track_url_conflict"
    if not album or album[0]!="album" or album[1]!=release:
        return None,"release_url_conflict"
    if url[3]!=album[3]:
        return None,"storefront_conflict"
    key=norm(row["artist_name"]),norm(row["title"])
    dur=duration_ms(row["duration"])
    if not all(key) or not norm(row["album"]) or not dur:
        return None,"metadata_incomplete"
    return (track,release,key,dur,url[3]),"valid"

def load_baseline(obj):
    require(obj["scope"]=="typed_offline_provider_identity_hints_not_availability" and obj["summary"]["queue_distinct"]==15821,"unexpected baseline")
    by_key=defaultdict(list); by_id=defaultdict(list)
    for row in obj["recordings"]:
        k=norm(row["credit"]),norm(row["title"]); dur=row["duration_ms"]
        require(all(k) and isinstance(dur,int) and dur>0,"baseline metadata")
        by_key[k].append((row["mbid"],dur,tuple(row["linked_song_ids"])))
        for id_ in row["linked_song_ids"]:
            require(native_id(id_) is not None,"baseline song id")
            by_id[id_].append((row["mbid"],k,dur))
    return by_key,by_id

class Audit:
    def __init__(self,baseline):
        self.by_key,self.by_id=load_baseline(baseline)
        self.count=Counter(); self.storefronts=Counter()
        self.ids={}; self.conflicts=set(); self.releases=set()
        self.direct_good=set(); self.direct_bad=set(); self.candidates=defaultdict(set)
        self.direct_diffs=defaultdict(set); self.conflict_fields=defaultdict(set)
        self.artist_kinds=Counter(); self.blocked_candidate_ids=set()
        self.baseline_direct=set(x[0] for rows in self.by_id.values() for x in rows)
    def observe(self,row):
        self.count["sample_rows"]+=1
        key=row["artist_key"]
        self.artist_kinds[artist_key_kind(key)]+=1
        self.count["artist_key_name_namespace" if artist_key_kind(key)=="name_namespace" else "artist_key_other_or_missing"]+=1
        parsed,status=check(row); self.count[status]+=1
        if parsed is None: return
        aid,album,key,dur,store=parsed
        self.storefronts[store]+=1; self.releases.add(album)
        prior=self.ids.setdefault(aid,(key,dur,album))
        if prior!=(key,dur,album):
            self.conflicts.add(aid)
            pkey,pdur,palbum=prior
            for name,l,r in zip(("credit","title"),pkey,key):
                if l!=r: self.conflict_fields[aid].add(name)
            if pdur!=dur: self.conflict_fields[aid].add("duration")
            if palbum!=album: self.conflict_fields[aid].add("album_id")
        for mbid,bkey,bdur in self.by_id.get(aid,[]):
            diff=diff_fields(key,dur,bkey,bdur)
            if not diff:
                self.direct_good.add((mbid,aid))
            else:
                self.direct_bad.add((mbid,aid))
                self.direct_diffs[(mbid,aid)].update(diff)
        for mbid,bdur,known in self.by_key.get(key,[]):
            if abs(dur-bdur)>2000: continue
            if known:
                self.blocked_candidate_ids.add(aid)
            elif aid not in self.by_id:
                self.candidates[mbid].add(aid)
    def summary(self):
        unique={m:next(iter(ids)) for m,ids in self.candidates.items() if len(ids)==1}
        owners=Counter(a for ids in self.candidates.values() for a in ids)
        reasons=Counter()
        admissible=set()
        for m,ids in self.candidates.items():
            if len(ids)!=1:
                reasons["multiple_song_ids"]+=1
                continue
            a=unique[m]
            blocked=[]
            if owners[a]!=1: blocked.append("shared_across_baseline_recordings")
            if a in self.conflicts: blocked.append("conflicting_source_id")
            if a in self.blocked_candidate_ids: blocked.append("metadata_matches_already_linked_recording")
            if blocked:
                reasons.update(blocked)
            else:
                admissible.add(m)
        return {**dict(self.count),"distinct_valid_song_ids":len(self.ids),
                "duplicate_valid_rows":self.count["valid"]-len(self.ids),
                "distinct_release_ids":len(self.releases),"conflicting_song_ids":len(self.conflicts),
                "storefronts":dict(self.storefronts),"baseline_direct_recordings":len(self.baseline_direct),
                "direct_overlap_pairs":len(self.direct_good|self.direct_bad),
                "direct_metadata_agrees_pairs":len(self.direct_good-self.direct_bad),
                "direct_metadata_disagrees_pairs":len(self.direct_bad),
                "unlinked_baseline_metadata_candidates":len(self.candidates),
                "unlinked_unique_in_sample_only":len(admissible),
                "ambiguous_or_conflicting_candidates":len(self.candidates)-len(admissible),
                "candidate_quarantine_reasons_nonexclusive":dict(reasons),
                "direct_difference_reasons_nonexclusive":dict(Counter(f for fields in self.direct_diffs.values() for f in fields)),
                "direct_pairs_format_only":sum(bool(fs) and all(f.endswith("_format") for f in fs) for fs in self.direct_diffs.values()),
                "source_conflict_fields_nonexclusive":dict(Counter(f for fields in self.conflict_fields.values() for f in fields)),
                "artist_key_kinds":dict(self.artist_kinds)}

def hash_file(p):
    with p.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()

def run(a):
    from huggingface_hub import HfApi, hf_hub_download
    import pyarrow.parquet as pq
    api=HfApi(token=False)
    info=api.dataset_info(REPO,revision=REV,token=False)
    require(info.sha==REV,"upstream revision mismatch")
    files=list(api.list_repo_tree(REPO,path_in_repo=SOURCE,recursive=False,revision=REV,repo_type="dataset",token=False))
    parts=sorted([x for x in files if re.fullmatch(r"applemusic/part-\d{12}\.parquet",x.path)],key=lambda x:x.path)
    manifest_file=next(x for x in files if x.path=="applemusic/manifest.json")
    require(manifest_file.size<=4096,"unexpected manifest size")
    def fetch(entry):
        p=Path(hf_hub_download(REPO,entry.path,repo_type="dataset",revision=REV,token=False,cache_dir=str(a.cache),etag_timeout=30))
        require(p.stat().st_size==entry.size,"declared file size mismatch")
        sha=hash_file(p)
        lfs=getattr(entry,"lfs",None)
        if lfs and getattr(lfs,"sha256",None):
            require(sha==lfs.sha256,"LFS checksum mismatch")
        return p,sha
    mf,msha=fetch(manifest_file); manifest=json.loads(mf.read_text())
    require(manifest["source"]==SOURCE and manifest["schema_version"]==1 and manifest["parts"]==len(parts)==208,"unexpected source/parts")
    require(manifest["rows"]==103788427,"manifest changed")
    selected=[parts[i*(len(parts)-1)//(PARTS-1)] for i in range(PARTS)]
    require(all(0<x.size<=MAX_FILE for x in selected) and sum(x.size for x in selected)<=MAX_BYTES,"sample byte budget")
    audit=Audit(json.loads(a.baseline.read_text()))
    observed=[]
    for entry in selected:
        p,sha=fetch(entry); pf=pq.ParquetFile(p)
        require(set(FIELDS)<=set(pf.schema_arrow.names),"schema missing columns")
        n=0
        for batch in pf.iter_batches(batch_size=16384,columns=FIELDS):
            positions={k:batch.schema.get_field_index(k) for k in FIELDS}
            require(all(j>=0 for j in positions.values()),"batch schema")
            for i in range((-n)%STEP,batch.num_rows,STEP):
                row={k:batch.column(j)[i].as_py() for k,j in positions.items()}
                audit.observe(row)
            n+=batch.num_rows
        require(n==pf.metadata.num_rows and n>0,"row count mismatch")
        observed.append({"path":entry.path,"bytes":entry.size,"sha256":sha,"rows":n})
        print("AUDITED_PART",entry.path,n,flush=True)
    s=audit.summary()
    require(s["sample_rows"]>0 and s["valid"]>0 and s.get("wrong_source",0)==0,"sample unusable")
    card=getattr(info,"card_data",None)
    license_ = getattr(card,"license",None) if card else None
    result={"scope":"bounded_research_only_not_admitted","repo":REPO,"revision":REV,
            "created_at":str(info.created_at),"last_modified":str(info.last_modified),
            "declared_license":license_,"source_manifest":manifest,"source_manifest_sha256":msha,
            "listed_compressed_bytes":sum(x.size for x in parts),"sample_parts":observed,
            "sample_step":STEP,"audit_version":2,"baseline_sha256":hash_file(a.baseline),"summary":s,
            "limitations":["ordered partition sample, not uniform across artists; no population extrapolation",
            "IDs are dataset claims, not verified AMS availability; no ISRC exists in required schema",
            "name/title/duration candidates only; uniqueness within sample is not global identity proof",
            "artist_key is not necessarily a native Apple artist ID; numeric claims not validated, no inferred artist IDs",
            "quarantine categories can overlap; no fuzzy match admitted; exact baseline matches are limited to this review queue",
            "no license admission, source rows or crosswalk exported; no media or Apple network calls"]}
    a.output.write_text(json.dumps(result,indent=2,ensure_ascii=False)+"\n")
    print("FAIRYGAZE_APPLE_AUDIT",json.dumps(s,sort_keys=True),flush=True)

if __name__=="__main__":
    p=argparse.ArgumentParser()
    for field in ("baseline","cache","output"):
        p.add_argument("--"+field,type=Path,required=True)
    run(p.parse_args())
