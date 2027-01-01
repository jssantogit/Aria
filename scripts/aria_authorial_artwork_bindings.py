#!/usr/bin/env python3
"""Bind visual recipes to the pinned authorial catalog, without publishing.
An existing master can be attached only to the exact canonical route, role
and period. Everything else receives a semantic recipe, not an image claim.
"""
import argparse, collections, hashlib, json, re, tempfile
from pathlib import Path
from uuid import UUID, uuid5, NAMESPACE_DNS
from aria_authorial_composition import (
    BASE, BANK_ROOTS, GEN, ROOT, archive, unpack_bank, route_rows
)
from aria_source_index import require
from aria_index_paged_catalog import enc, sha

VERSION="aria-artwork-recipe-v1"
NAMESPACE=uuid5(NAMESPACE_DNS,"aria.editorial.collection.identity.v1")
ROLE={
    ("aria_editorial_playlist","genre_panorama"):("genre_panorama","graphic-editorial"),
    ("aria_editorial_playlist","genre_discovery"):("genre_discovery","discovery-editorial"),
    ("aria_editorial_playlist","genre_year"):("genre_year","era-year"),
    ("aria_editorial_playlist","genre_decade"):("genre_decade","era-decade"),
    ("aria_station_recipe","genre"):("genre_station","station-gradient"),
}
# Exact approved concepts only; V6 stations were explicitly kept byte-for-byte.
EXACT=(
    ("jazz","genre_station",None,"visual-v6","station-jazz"),
    ("metal","genre_station",None,"visual-v6","station-metal"),
    ("k-pop","genre_station",None,"visual-v6","station-kpop"),
    ("urban contemporary gospel","genre_station",None,"static-matrix","long-station"),
    ("jazz","genre_year",1959,"static-matrix","genre-year"),
    ("metal","genre_decade",1980,"static-matrix","genre-decade"),
)
PINS={
    "visual-v6":(52215881007,"d408008e2d68e029f68ee97e8dafc2b7c583c202",18018880220,"5e51a6737326bd704604ed6ca56c1c4c3640358fd25324dac34a4bad29cf774d"),
    "static-matrix":(52221463611,"819c456c2c18e76c51816f15ba02f7991d1e47ee",18018924272,"0455a5acc52b36152333eec80b4290cfe0d4b387fe71b041d0aa0f2962069023"),
}

def recipe_for(row):
    ident=row["identity"]; ns=ident["namespace"]; cid=ident["id"]
    require(str(UUID(cid))==cid and row["ownership"]=="aria","invalid owner/identity")
    recipe=row["recipe"];scope=row["scope"]; role,family=ROLE[(ns,recipe)]
    require(str(uuid5(NAMESPACE,enc([ns,recipe,scope]).decode()))==cid,"identity/scope mismatch")
    m=re.fullmatch(r"genre/([A-Za-z0-9_-]{1,200})/tracks(?::(year|decade):([0-9]{4}))?",scope)
    require(m is not None,"invalid scope")
    segment,kind,period=m.groups()
    wanted={"genre_year":"year","genre_decade":"decade"}.get(role)
    require(kind==wanted,"scope/recipe mismatch")
    period=int(period) if period else None
    require(period is None or (1900<=period<=2026 and (kind!="decade" or period%10==0)),"invalid period")
    seed=sha(enc([VERSION,ns,cid,role,scope]))
    return dict(identity=ident,scope=scope,role=role,family=family,period=period,
                genre_segment=segment,version=VERSION,seed=seed,locale="pt-BR",
                surface="square",state="recipe_only",asset=None)

def read_exact_assets(out):
    result={}
    for family,pin in PINS.items():
        ids={concept for _,_,_,pack,concept in EXACT if pack==family}
        with archive(pin,20*1024*1024) as z:
            manifest=json.loads(z.read("manifest.json"))
            for entry in manifest["entries"]:
                concept=entry["id"]
                if concept not in ids:continue
                require((family,concept) not in result,"duplicate asset concept")
                variants=[]
                for f in entry["files"]:
                    name=f["path"]
                    require(re.fullmatch(r"[A-Za-z0-9_-]+\.webp",name) is not None,"invalid asset path")
                    raw=z.read(name)
                    require(sha(raw)==f["sha256"] and len(raw)==f["bytes"],"master integrity")
                    from PIL import Image
                    import io
                    with Image.open(io.BytesIO(raw)) as im:
                        require(im.format=="WEBP" and im.width==im.height and im.width in (512,1024),"cover variant")
                        im.load(); size=im.width
                    rel=f"masters/{family}/{name}"
                    dest=out/rel;dest.parent.mkdir(parents=True,exist_ok=True);dest.write_bytes(raw)
                    variants.append(dict(path=rel,sha256=f["sha256"],bytes=len(raw),size=size))
                require(set(v["size"] for v in variants)=={512,1024} and len(variants)==2,"required master/thumbnail")
                result[(family,concept)]=dict(pack=family,concept=concept,artifact=pin[2],archive_sha256=pin[3],variants=sorted(variants,key=lambda v:v["size"]))
    require(len(result)==len(EXACT),"missing approved concept")
    return result

def taxonomy():
    pin=BASE["genre"]
    with archive(pin,20*1024*1024) as z:
        raw=z.read(ROOT)
        require(sha(raw)==pin[4],"taxonomy root")
        root=json.loads(raw)
    require(root["generation"]==GEN and root["provenance"]["family"]=="genre","taxonomy lineage")
    p=root["provenance"]
    return p["genre_routes"],set(p.get("ambiguous_genre_labels",[]))

def exact_keys(routes, ambiguous, masters):
    keys={}
    for tag,role,period,family,concept in EXACT:
        # Resolve the explicit tag via the authenticated unique taxonomy table, never a playlist title.
        if tag in ambiguous or tag not in routes:continue
        key=(routes[tag],role,period)
        require(key not in keys,"ambiguous exact visual binding")
        keys[key]=masters[(family,concept)]
    return keys

def bind(row, keys):
    recipe=recipe_for(row)
    key=(recipe["genre_segment"],recipe["role"],recipe["period"])
    if key in keys:
        recipe.update(state="verified_master_candidate",asset=keys[key])
    return recipe

def main():
    ap=argparse.ArgumentParser();ap.add_argument("--output",type=Path,required=True);args=ap.parse_args()
    out=args.output;out.mkdir(exist_ok=False)
    masters=read_exact_assets(out)
    routes,ambiguous=taxonomy();keys=exact_keys(routes,ambiguous,masters)
    with tempfile.TemporaryDirectory() as temp:
        bank=Path(temp);revision=unpack_bank(bank)
        roots={k:json.loads((bank/k/ROOT).read_bytes()) for k in BANK_ROOTS}
        catalog=bank/"catalog";root=roots["catalog"]
        entries={};counts=collections.Counter();by_genre=collections.defaultdict(set)
        for route in ("catalog/aria_editorial_playlists","catalog/aria_station_recipes"):
            for row in route_rows(catalog,root,route):
                r=bind(row,keys);cid=r["identity"]["id"]
                require(cid not in entries and row["artwork_ref"] is None,"duplicate/preexisting ref")
                entries[cid]=r; counts[r["role"]]+=1;counts[r["state"]]+=1
                by_genre[r["genre_segment"]].add(cid)
        require(len(entries)==20454 and counts["genre_station"]==348,"bank coverage")
        # Verify the catalog directory and each genre's listing yield identical semantic bindings.
        for segment,expected in by_genre.items():
            seen=set()
            for section in ("aria_editorial_playlists","aria_station_recipes"):
                for row in route_rows(bank/"genre",roots["genre"],f"genre/{segment}/{section}"):
                    r=bind(row,keys);cid=r["identity"]["id"]
                    require(cid in expected and cid not in seen and r==entries[cid],"genre/catalog binding mismatch")
                    seen.add(cid)
            require(seen==expected,"genre binding completeness")
        require(counts["verified_master_candidate"]>0,"no exact master bindings")
        manifest=dict(version=VERSION,state="unsigned_candidate_not_published",generation=GEN,
            bank_revision=revision,bank_roots=BANK_ROOTS,taxonomy_root=BASE["genre"][4],
            bindings=entries,summary=dict(counts),genre_routes=len(by_genre))
        raw=enc(manifest)
        (out/"artwork-bindings.json").write_bytes(raw)
        receipt=dict(bindings=len(entries),genre_routes=len(by_genre),counts=dict(counts),sha256=sha(raw),
                     exact=[dict(identity=r["identity"],scope=r["scope"],concept=r["asset"]["concept"]) for r in entries.values() if r["asset"]])
        (out/"binding-receipt.json").write_bytes(enc(receipt)+b"\n")
        print("ARIA_ARTWORK_BINDINGS_COMPLETE",json.dumps(receipt,ensure_ascii=False),flush=True)

if __name__=="__main__":
    main()
