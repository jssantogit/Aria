"""Sample authenticated pages for replay by the Android discography reader."""
import json, os
from pathlib import Path
from aria_engine_index import roots, get_page, PINS, require, project

folder = Path("journey")
folder.mkdir(exist_ok=True)
bank = roots(Path(os.environ["RUNNER_TEMP"]))
if os.environ.get("REFERENCE_RUN"):
    projection = project(bank)
    (folder/"index.json").write_text(json.dumps(projection))
else:
    projection = json.loads((folder/"index.json").read_bytes())
for family in bank:
    require(PINS[family] == projection["pins"][family], "projection revision changed")
_, root, reader = bank["entities"]
pages = {}
def fetch(identity, section):
    ns, uid = identity["namespace"], identity["id"]
    route = f"entity/{ns}/{uid}/{section}"
    first = get_page(None, root, route, None, reader)
    pages[route] = [first]
    if first["next"]:
        second = get_page(None, root, route, first["next"], reader)
        require(second["total"] == first["total"], "unstable pagination")
        pages[route].append(second)
    return first

paths = {}
for case in projection["cases"]:
    for a in case["artists"]:
        if len(a["refs"]) < 2:
            continue
        uid = a["mbid"]
        groups = fetch(dict(namespace="musicbrainz_artist",id=uid),"artist_release_groups")
        # Sample each format independently, preserving the source type.
        candidates = []
        for kind in ("Album","EP","Single"):
            eligible = [r for r in groups["rows"] if r.get("primary_type")==kind and r.get("has_official_recordings")]
            candidates.extend(eligible[:3])
        for album in candidates:
            editions = fetch(album["identity"],"group_editions")
            release = next((r for r in editions["rows"] if r["track_count"]>0),None)
            if not release:
                continue
            tracks = fetch(release["identity"],"edition_tracks")
            require(tracks["total"]==release["track_count"],"edition count mismatch")
            paths[uid] = dict(group=album["identity"]["id"],release=release["identity"]["id"],
                              count=tracks["total"],kind=album["primary_type"])
            break
        print("INDEX_PATH",case["query"],groups["total"],paths.get(uid,{}).get("kind","missing"),paths.get(uid,{}).get("count",0),flush=True)
require(paths,"no signed album path")
(folder/"pages.json").write_text(json.dumps(dict(generation=root["generation"],
    binding=root["generation"]+":"+PINS["entities"],pages=pages,paths=paths)))
