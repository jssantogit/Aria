"""Read exact artist routes from pinned research packs. No admission by name."""
import json, os, time
from pathlib import Path
from aria_index_static_lookup import exact_rows, title_key, get_page
from aria_source_index import digest, require

PINS = {
    "lookup":"240ee18c9ad25cc8d74a37a3c5e78c96b48b9fa9b4f00f926bbee65381b07170",
    "catalog":"aa2dfcde69b546afd290e18aa05417a13d08b6cb40867844abbe68d3ad40ad17",
    "entities":"0db7e5e787444bee48b77ea92474950860f6f759317ddef29787045072edb50e",
    "genre":"3c3fc72711cc7f95e6138ed247affa6bca4424d4c035786523c8f0ca3744e5b3",
    "reference":"eb97dc5f94543f1313b673453eb3b0c2858ea5f66c73fe8237258c9cc4c2c596"
}
def roots(base):
    known = {digest(p):p for p in base.rglob("catalog-root-v2.json")}
    result = {}
    for family, pin in PINS.items():
        p = known[pin]
        result[family] = (p.parent,json.loads(p.read_bytes()))
    require(len({v[1]["generation"] for k,v in result.items() if k!="reference"})==1,"mixed catalog")
    return result

def resolve(bank, name):
    def exact(family,kind,key):
        return list(exact_rows(*bank[family],kind,key))
    hits=exact("lookup","name",title_key(name))
    artists=[]
    for row in hits:
        uid=row["identity"]["id"]
        pointer,=exact("lookup","musicbrainz_artist",uid)
        root=bank["catalog"][1]
        route=pointer["catalog_route"]
        page=get_page(*bank["catalog"],route,dict(generation=root["generation"],route=route,page=pointer["catalog_page"]))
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

if __name__=="__main__":
    bank=roots(Path(os.environ["RUNNER_TEMP"]))
    cases=[]
    for line in Path("scripts/aria_engine_cases.tsv").read_text().splitlines():
        genre,name=line.split("\t")
        start=time.monotonic()
        rows=resolve(bank,name)
        cases.append(dict(genre=genre,query=name,artists=rows,index_ms=round((time.monotonic()-start)*1000)))
        print("INDEX",name,len(rows),sum(bool(r["refs"]) for r in rows),cases[-1]["index_ms"],flush=True)
    require(any(r["refs"] for c in cases for r in c["artists"]),"no exact links")
    Path("projection").mkdir(exist_ok=True)
    Path("projection/index.json").write_text(json.dumps(dict(pins=PINS,cases=cases)))
