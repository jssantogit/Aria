"""Isolated replay of the pinned, unpublished genre bank. No active track data."""
import json
import os
import tempfile
from pathlib import Path
from aria_authorial_composition import BANK_ROOTS, GEN, ROOT, unpack_bank
from aria_index_static_v2 import get_page
from aria_source_index import require

def main():
    sample=Path(os.environ["ARIA_GENRE_SAMPLE"])
    active=json.loads(sample.read_bytes())
    require(active["generation"]==GEN,"reference generation changed")
    pages={}
    with tempfile.TemporaryDirectory(dir=sample.parent) as tmp:
        path=Path(tmp)
        revision=unpack_bank(path)
        roots={k:json.loads((path/k/ROOT).read_bytes()) for k in BANK_ROOTS}
        def collect(family,route):
            require(route not in pages,"duplicate route")
            batch=pages[route]=[]
            cursor=None
            while True:
                page=get_page(path/family,roots[family],route,cursor)
                require(len(batch)<20 and page["total"]<=1000,"bank bound")
                batch.append(page)
                cursor=page["next"]
                if cursor is None:break
            rows=[r for p in batch for r in p["rows"]]
            require(all(p["total"]==len(rows) for p in batch),"bank page accounting")
            return rows

        # Use only route keys from the live sample, never substitute its members.
        for label,segment in active["cases"].items():
            base=f"genre/{segment}/"
            playlists=collect("genre",base+"aria_editorial_playlists")
            stations=collect("genre",base+"aria_station_recipes")
            print("UNPUBLISHED_BANK",label,len(playlists),len(stations),flush=True)
            require(playlists and len(stations)==1,"bank route missing: "+label)
            for item in playlists:
                route="entity/aria_editorial_playlist/"+item["identity"]["id"]+"/members"
                require(route==item["member_route"],"bank member route")
                require(len(collect("entities",route))==item["member_count"],"bank members")
        Path(str(sample)+".bank").write_text(json.dumps(dict(
            generation=GEN,revision=revision,pins=BANK_ROOTS,cases=active["cases"],
            pages=pages,scope="unsigned_bank_replay_only")))

if __name__=="__main__":
    main()
