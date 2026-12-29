"""Read exact artist routes from pinned research packs. No admission by name."""
import json, os, time
from pathlib import Path
from aria_index_static_lookup import exact_rows, title_key, get_page
from aria_source_index import digest, require

import base64, hashlib, functools
from aria_index_static_channel_publish import (api, REPO, CHANNEL, configure_key, decode_envelope,
    RangeTransport, asset_bytes, MAX_ROOT, verify_sig)
PINS={"reference":"6e16ca81a9f5d62aae3c18f9540a8fee00ce529fb1af152b0fcabf9715503ba2"}
def roots(base):
    folder=base/"reference"
    ref=folder/"catalog-root-v2.json"
    require(digest(ref)==PINS["reference"],"candidate pin")
    bank={"reference":(folder,json.loads(ref.read_bytes()),None)}
    bank.update(signed_families(base,("catalog","lookup","entities")))
    return bank

def signed_families(base,families):
    bank={}
    public,_=configure_key(base/"verify")
    env=base/"channel.json"
    env.write_bytes(base64.b64decode(api(f"repos/{REPO}/contents/{CHANNEL}?ref=main")["content"]))
    payload=decode_envelope(env,public)
    require(payload["scope"]=="aria_static_channel_v2" and payload["schema"]==2,"signed channel")
    transport=RangeTransport(os.environ["GH_TOKEN"])
    transport.block=functools.lru_cache(maxsize=2048)(transport.block)
    for family in families:
        pin=payload["families"][family]
        raw=asset_bytes(pin["root"]["id"],MAX_ROOT)
        verify_sig(raw,asset_bytes(pin["signature"]["id"],80),public)
        root=json.loads(raw)
        require(hashlib.sha256(raw).hexdigest()==pin["root_sha256"] and root["generation"]==payload["generation"]
                and root["provenance"]["family"]==family,"signed family")
        if family=="genre":
            require(root["provenance"]["genre_routes"]==payload["genre_routes"],"genre route mismatch")
        PINS[family]=pin["root_sha256"]
        bank[family]=(None,root,transport.reader(pin["packs"]))
    return bank

def resolve(bank, name):
    def exact(family,kind,key):
        path,root,reader=bank[family]
        return list(exact_rows(path,root,kind,key,reader))
    hits=exact("lookup","name",title_key(name))
    artists=[]
    if len(hits)>8:return []
    for row in hits:
        uid=row["identity"]["id"]
        pointer,=exact("lookup","musicbrainz_artist",uid)
        root=bank["catalog"][1]
        route=pointer["catalog_route"]
        page=get_page(None,root,route,dict(generation=root["generation"],route=route,page=pointer["catalog_page"]),bank["catalog"][2])
        artist=page["rows"][pointer["catalog_row"]]
        require(artist["identity"]==row["identity"],"artist pointer mismatch")
        linked=exact("reference","reference_mbid/artist",uid)
        refs={}
        if linked:
            link,=linked
            for ref in link["references"]:
                provider,native=ref["provider"],ref["native_id"]
                back,=exact("reference","reference_native/artist/"+provider,native)
                require(back["identity"]==row["identity"] and back["references"]==link["references"],"reverse lookup")
                refs[provider]=native
        artists.append(dict(mbid=uid,name=row["name"],refs=refs))
    return artists

def project(bank):
    cases=[]
    for line in Path("scripts/aria_engine_cases.tsv").read_text().splitlines():
        genre,name=line.split("\t")
        start=time.monotonic()
        rows=resolve(bank,name)
        cases.append(dict(genre=genre,query=name,artists=rows,index_ms=round((time.monotonic()-start)*1000)))
        print("INDEX",name,len(rows),sum(bool(r["refs"]) for r in rows),cases[-1]["index_ms"],flush=True)
    require(any(r["refs"] for c in cases for r in c["artists"]),"no exact links")
    return dict(pins=dict(PINS),cases=cases)

if __name__=="__main__":
    projection=project(roots(Path(os.environ["RUNNER_TEMP"])))
    Path("projection").mkdir(exist_ok=True)
    Path("projection/index.json").write_text(json.dumps(projection))
