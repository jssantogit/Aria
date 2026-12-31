"""Bounded authenticated samples for Kotlin replay. No credentials in output."""
import json, os
from pathlib import Path
from aria_engine_index import signed_families, PINS, get_page, require

bank = signed_families(Path(os.environ["RUNNER_TEMP"]), ("genre", "entities","catalog"))
genre = bank["genre"][1]
routes = genre["provenance"]["genre_routes"]
pages, cases = {}, {}
print("LIVE_AUTHORIAL_DIRECTORY", {k:"authorial_directory" in v[1] for k,v in bank.items()}, flush=True)

def sample(family, route, limit):
    if route in pages:
        return pages[route][0]
    _, root, reader = bank[family]
    # Match Android's split directory routing on composed signed roots.
    if ("authorial_directory" in root and
        (route.endswith(("/aria_editorial_playlists","/aria_station_recipes"))
         or route.startswith("entity/aria_editorial_playlist/"))):
        root = dict(root, directory=root["authorial_directory"])
    cursor = None
    records = []
    for _ in range(limit):
        page = get_page(None,root,route,cursor,reader)
        require(not records or records[0]["total"] == page["total"], "total changed")
        records.append(page)
        cursor = page["next"]
        if cursor is None:
            break
    pages[route] = records
    return records[0]

for label in ("metal","death metal","technical death metal","progressive metal","djent",
              "jazz","vocal jazz","v-pop","k-pop","r&b"):
    segment = routes.get(label)
    if not segment or segment in cases.values():
        continue
    cases[label] = segment
    base = f"genre/{segment}/"
    tracks = sample("genre",base+"tracks",2)
    for kind in ("related_releases","related_artists"):
        sample("genre",base+kind,1)
    playlists = sample("genre",base+"aria_editorial_playlists",1)
    stations = sample("genre",base+"aria_station_recipes",1)
    print("GENRE_INPUT",label,tracks["total"],playlists["total"],stations["total"],flush=True)
    for row in playlists["rows"][:1]:
        route = "entity/aria_editorial_playlist/"+row["identity"]["id"]+"/members"
        require(row["member_route"] == route,"playlist route")
        sample("entities",route,20)
for kind in ("tracks","related_releases","related_artists"):
    rows = [row for route, batch in pages.items() if route.endswith("/"+kind)
            for page in batch for row in page["rows"]]
    fields = sorted({k for row in rows for k in row})
    print("GENRE_FIELDS",kind,len(rows),{k:sum(row.get(k) is not None for row in rows)
          for k in fields[:80]},flush=True)
require(len(cases)>=4,"insufficient distinct genre routes")
Path(os.environ["ARIA_GENRE_SAMPLE"]).write_text(json.dumps(dict(
    generation=genre["generation"],pins={k:PINS[k] for k in bank},cases=cases,pages=pages)))
