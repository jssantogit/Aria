#!/usr/bin/env python3
"""Read-only coverage audit from the exact verified static genre receipt."""
import base64,collections,hashlib,json,sys,zipfile
from pathlib import Path
from aria_source_index import require

ARTIFACT_SHA="e646cf64a8fa9e6098bf46bdfbf500433a01d40d7c79cb0bb77abe623f6f8a39"
ROOT_SHA="5fbdb307c3d763a860e7fc9af4454a4879f163b4ef490639d7af4e0a623bdf48"
GENERATION="af22953022f736739c20156755fcf1c375bda983c32088f3d826d255e09c4228"
FULL_PROOF="adb42b65f046264908d1f020ad763a9c366986100e85716f39cb1ed9656cac22"
SECTIONS={"tracks","artists","albums","singles_eps","other_releases","related_releases","related_artists","discogs_releases","discogs_titles"}
def sha(data):return hashlib.sha256(data).hexdigest()
def main():
    blob=Path(sys.argv[1]).read_bytes();require(sha(blob)==ARTIFACT_SHA,"receipt ZIP hash")
    with zipfile.ZipFile(sys.argv[1]) as z:
        raw=z.read("catalog-root-v2.json");proof=json.loads(z.read("projection-proof.json"))
    root=json.loads(raw)
    require(sha(raw)==ROOT_SHA==proof["root_sha256"] and root["generation"]==proof["generation"]==GENERATION and root["provenance"]["full_proof_sha256"]==proof["full_proof_sha256"]==FULL_PROOF and proof["independent_counts_equal"] is True,"verified lineage")
    routes=collections.defaultdict(dict)
    sums=collections.Counter()
    for route,n in proof["route_counts"].items():
        prefix,segment,section=route.split("/")
        require(prefix=="genre" and section in SECTIONS and type(n)==int and n>=0 and section not in routes[segment],"route contract")
        routes[segment][section]=n;sums[section]+=n
    require(len(routes)==365 and len(proof["route_counts"])==3285 and all(set(r)==SECTIONS for r in routes.values()) and dict(sums)==proof["section_totals"] and sum(sums.values())==proof["total_rows"],"route counts reconciliation")
    labels=root["provenance"]["genre_routes"]
    by_casefold={k.casefold():v for k,v in labels.items() if k.casefold() in labels and labels[k.casefold()]==v}
    def label(segment):
        rid=base64.urlsafe_b64decode(segment+"="*((-len(segment))%4)).decode()
        aliases=[k for k,v in labels.items() if v==segment and k.casefold()==rid.casefold() and k!=rid]
        return sorted(aliases,key=lambda k:(not any(c.isupper() for c in k),k))[0] if aliases else rid
    def summary(segment):
        n=routes[segment]
        return dict(genre=label(segment),tracks=n["tracks"],artists=n["artists"],albums=n["albums"],singles_eps=n["singles_eps"],other_releases=n["other_releases"],related_tracks=n["related_releases"]+n["related_artists"],discogs_titles=n["discogs_titles"],discogs_releases=n["discogs_releases"])
    focus=["rock","metal","pop","jazz","blues","hip hop","hip-hop","rap","electronic","classical","folk","country","soul","r&b","reggae","latin","latin pop","progressive metal","death metal","technical death metal","djent","vocal jazz","k-pop","j-pop","v-pop","t-pop","city pop"]
    main=[];seen=set();missing=[]
    for key in focus:
        seg=labels.get(key) or by_casefold.get(key)
        if seg is None:missing.append(key);continue
        if seg not in seen:main.append(summary(seg));seen.add(seg)
    all_rows=[summary(seg) for seg in routes]
    def direct(n):return n["tracks"]+n["artists"]+n["albums"]+n["singles_eps"]+n["other_releases"]
    weak=[n for n in all_rows if min(n["tracks"],n["artists"],n["albums"])<20]
    zero=[n for n in all_rows if direct(n)==0]
    empty=[n for n in all_rows if direct(n)==0 and n["related_tracks"]==0 and n["discogs_titles"]==0 and n["discogs_releases"]==0]
    # Separate zero/direct scarcity from truly empty and abundant native/context candidates.
    least=sorted([n for n in weak if n not in zero],key=lambda n:(min(n["tracks"],n["artists"],n["albums"]),direct(n),n["genre"]))[:15]
    contextual=sorted([n for n in zero if n not in empty],key=lambda n:-(n["related_tracks"]+n["discogs_titles"]+n["discogs_releases"]))[:10]
    print("ARIA_GENRE_COUNTS "+json.dumps(dict(generation=GENERATION,route_count=len(routes),main=main,unmatched_labels=missing,critical_counts=dict(below20_any_core=len(weak),zero_all_direct=len(zero),zero_all_sources=len(empty)),empty_examples=[n["genre"] for n in sorted(empty,key=lambda n:n["genre"])[:25]],weak_examples=least,context_only_examples=contextual,totals=dict(sums)),ensure_ascii=False,sort_keys=True),flush=True)
if __name__=="__main__":main()
