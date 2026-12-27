"""Research-only collection/recipe persistence using the existing range-page format.
Three additive family examples + unchanged lookup. No signing, channel publication,
artwork generation, playback or personal history.
"""
from pathlib import Path
from uuid import UUID,uuid5,NAMESPACE_DNS
import collections,hashlib,json,os,shutil,subprocess,tempfile,zipfile
from aria_index_static_v2 import build,get_page,route_segment,PAGE
TMP=Path(os.environ["RUNNER_TEMP"])
WIDE=(17999704900,"f5539cc3479900710350a65e2dcb5f1babce27229b5bdcc1ebf0133c0f42bc4b")
ESS=(18000832849,"1a3d47af636d6fb39990ba41b5398f741289f974dd14339399e10b1778669a5d")
NAMESPACE=uuid5(NAMESPACE_DNS,"aria.editorial.collection.identity.v1")
VERSION="research-v1"
def sha(x):return hashlib.sha256(x).hexdigest()
def encoded(x):return json.dumps(x,ensure_ascii=False,sort_keys=True,separators=(",",":")).encode()
def artifact(pin):
    aid,digest=pin;p=TMP/f"collection-{aid}.zip"
    with p.open("wb") as f:subprocess.run(["gh","api",f"repos/jssantogit/Aria/actions/artifacts/{aid}/zip"],stdout=f,check=True)
    assert sha(p.read_bytes())==digest
    return zipfile.ZipFile(p)
def stable_id(kind,recipe,scope):
    # Scope must be a stable typed entity key. Research genre labels are frozen
    # sample keys only; production maps the verified canonical taxonomy route.
    return str(uuid5(NAMESPACE,encoded([kind,recipe,scope]).decode()))
def identity(kind,id):return dict(namespace=kind,id=id)
def make_playlist(recipe,scope,title,members,generation):
    out=[]
    for r in members:
        rid=str(UUID(r["id"]))
        # Store only typed exact identities and evidenced metadata; no native URL or playback claim.
        out.append(dict(identity=identity("musicbrainz_recording",rid),title=r["title"],credit=r.get("credit"),
                        evidence=r.get("genres",{}),position=len(out),origin="index"))
    assert out and len({r["identity"]["id"] for r in out})==len(out)
    id=stable_id("aria_editorial_playlist",recipe,scope)
    revision=sha(encoded([VERSION,recipe,scope,out]))
    meta=dict(identity=identity("aria_editorial_playlist",id),title=title,recipe=recipe,scope=scope,recipe_version=VERSION,
               editorial_revision=revision,generation=generation,member_count=len(out),artwork_ref=None,ownership="aria",
               publication_state="research_candidate",member_route=f"entity/aria_editorial_playlist/{id}/members")
    return meta,out
def make_station(mode,scope,title,generation):
    id=stable_id("aria_station_recipe",mode,scope)
    policy=dict(buffer=20,repeat_same_recording=False,availability="resolve_at_use",album_diversity_preferred=True)
    if mode=="artist_catalog":
        policy.update(seed_credit_only=True,artist_cooldown=0)
    elif mode=="artist_related":
        policy.update(seed_related_cycle=["seed","seed","related","seed","related"],related_artist_cooldown=3,
                      fallback="eligible_seed_or_related_only",artist_cooldown_scope="related_only")
    else:
        policy.update(artist_cooldown=3,artist_cooldown_scope="all")
    return dict(identity=identity("aria_station_recipe",id),title=title,recipe=mode,scope=scope,recipe_version="station-research-v2",
      editorial_revision=sha(encoded(["station-research-v2",mode,scope,policy])),generation=generation,ownership="aria",artwork_ref=None,
      queue_policy=policy,
      detail_route=f"entity/aria_station_recipe/{id}/descriptor",publication_state="research_candidate")
def read_all(path,root,route,expect):
    cursor=None;got=[]
    while True:
        p=get_page(path,root,route,cursor)
        assert p["total"]==len(expect)
        got+=p["rows"];cursor=p["next"]
        if cursor is None:break
    assert got==expect
    if len(got):
        tail=get_page(path,root,route,dict(generation=root["generation"],route=route,page=(len(got)-1)//PAGE))
        assert tail["next"] is None and tail["rows"]==expect[((len(got)-1)//PAGE)*PAGE:]
    return got
def ui_pages(path,root,route):
    # Independently buffer wire pages of up to 50 and expose stable windows of 20.
    cursor=None;buffer=[];windows=[]
    while True:
        if len(buffer)<20:
            p=get_page(path,root,route,cursor)
            buffer+=p["rows"];cursor=p["next"]
        windows.append(buffer[:20]);buffer=buffer[20:]
        if cursor is None:
            while buffer:windows.append(buffer[:20]);buffer=buffer[20:]
            break
    return windows
def main():
    with artifact(WIDE) as z:
        sample=json.loads(z.read("aria-wide-sample.json"));replay=json.loads(z.read("aria-wide-replay.json"))
    with artifact(ESS) as z:ess=json.loads(z.read("curator-pilot.json"))
    generation=sample["generation"];assert generation==replay["generation"]
    assert sample["sequence"]==3 and sample["genre_root_sha256"]=="e485340e3f16de32f63fa3fa803a57ce92095f9fc379cf99ce2e8c24a635ebc2"
    families={"catalog":{},"genre":{},"entities":{}}
    playlists=[];stations=[]
    for label,r in replay["results"].items():
        scope={"kind":"research_genre_label","id":label}
        # Only a prototype route; production uses exact signed taxonomy segment.
        route="genre/"+route_segment("research:"+label)
        items=[]
        for recipe,title,key in (("genre_panorama","Panorama: "+label,"panorama"),("genre_discover","Para descobrir: "+label,"discovery")):
            p,mem=make_playlist(recipe,scope,title,r[key],generation)
            playlists.append(p);items.append(p);families["entities"][p["member_route"]]=mem
        families["genre"][route+"/aria_editorial_playlists"]=items
        s=make_station("genre",scope,"Estação: "+label,generation);stations.append(s)
        families["genre"][route+"/aria_station_recipes"]=[s]
        families["entities"][s["detail_route"]]=[s]
    for name,a in ess["artists"].items():
        scope={"kind":"musicbrainz_artist","id":str(UUID(a["mbid"]))}
        members=[dict(r,credit=name) for r in a["arms"]["group_phase"]["items"]]
        p,mem=make_playlist("artist_essentials",scope,name+": essenciais",members,generation)
        playlists.append(p);families["entities"][p["member_route"]]=mem
        families["entities"][f'entity/musicbrainz_artist/{scope["id"]}/aria_editorial_playlists']=[p]
        s=make_station("artist_related",scope,"Estação: "+name,generation);stations.append(s)
        families["entities"][s["detail_route"]]=[s]
        families["entities"][f'entity/musicbrainz_artist/{scope["id"]}/aria_station_recipes']=[s]
    families["catalog"]["catalog/aria_editorial_playlists"]=playlists
    families["catalog"]["catalog/aria_station_recipes"]=stations
    # Stable identities and editorial revision independent of data refresh/locale; changed members change revision.
    a=playlists[0];members=families["entities"][a["member_route"]]
    inputs=[dict(id=r["identity"]["id"],title=r["title"],credit=r["credit"],genres=r["evidence"]) for r in members]
    same,_=make_playlist(a["recipe"],a["scope"],"Translated title",inputs,"f"*64)
    changed,_=make_playlist(a["recipe"],a["scope"],a["title"],list(reversed(inputs)),generation)
    assert same["identity"]==a["identity"]==changed["identity"]
    assert same["editorial_revision"]==a["editorial_revision"]!=changed["editorial_revision"]
    assert all(p["artwork_ref"] is None for p in playlists+stations)
    assert len({p["identity"]["id"] for p in playlists+stations})==len(playlists+stations)
    # A paging-only fixture uses 53 real signed metadata rows, not an editorial ranking.
    raw=sample["routes"]["k-pop"]["rows"][:53]
    fixture=[dict(id=r["identity"]["id"],title=r["title"],credit=r.get("credit")) for r in raw]
    assert len(fixture)==len({r["id"] for r in fixture})==53
    p53,mem53=make_playlist("paging_fixture",{"kind":"research_fixture","id":"53"},"Paging fixture",fixture,generation)
    families["entities"][p53["member_route"]]=mem53
    output=TMP/"aria-collection-store";output.mkdir(exist_ok=True)
    report={}
    for family,routes in families.items():
        dest=output/family
        # PackWriter creates the family directory and rejects preexisting output.
        assert not dest.exists(),"family output already exists"
        root=build(dest,generation,routes.items(),dict(family=family,source_generation=generation,scope="authorial_metadata_research"))
        assert root["route_count"]==len(routes) and root["provenance"]["family"]==family
        for route,expect in routes.items():read_all(dest,root,route,expect)
        report[family]=dict(routes=len(routes),rows=sum(map(len,routes.values())),bytes=sum(v["size"] for v in root["assets"].values()),
                            root_sha=sha((dest/"catalog-root-v2.json").read_bytes()))
        if family=="entities":
            windows=ui_pages(dest,root,p53["member_route"])
            assert [len(x) for x in windows]==[20,20,13] and sum(windows,[])==mem53
            try:get_page(dest,root,p53["member_route"],dict(generation="f"*64,route=p53["member_route"],page=1))
            except (ValueError,AssertionError):pass
            else:raise AssertionError("stale generation accepted")
        # Verify corrupted nominated directory bytes fail closed, without damaging deliverable.
        with tempfile.TemporaryDirectory(dir=TMP) as td:
            copied=Path(td)
            ref=root["directory"]["ref"]
            for name in root["assets"]:shutil.copyfile(dest/name,copied/name)
            corrupt=copied/ref["asset"]
            with corrupt.open("r+b") as f:
                f.seek(ref["offset"]);b=f.read(1);f.seek(ref["offset"]);f.write(bytes([b[0]^1]))
            try:get_page(copied,root,next(iter(routes)))
            except Exception:pass
            else:raise AssertionError("corrupted authenticated block accepted")
        print("ARIA_COLLECTION_FAMILY",family,json.dumps(report[family],sort_keys=True))
    manifest=dict(scope="research_unsigned_additive_routes_not_published",generation=generation,
        existing_channel_families=["catalog","genre","entities","lookup"],prototype_families=report,lookup="unchanged",
        playlists=len(playlists),stations=len(stations),public_members=sum(p["member_count"] for p in playlists),
        paging_ui=[20,20,13],wire_page=PAGE,stable_identity=True,changed_members_revision=True,artwork_optional=True,personal_history="not_stored",
        sample_artifacts={"wide":WIDE,"essentials":ESS})
    (output/"proof.json").write_text(json.dumps(manifest,ensure_ascii=False,indent=2,sort_keys=True))
    print("ARIA_COLLECTION_STORE",json.dumps(manifest,sort_keys=True))
if __name__=="__main__":main()
