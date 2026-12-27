"""Reference provider-contribution and native-detail semantics.
Fixtures exercise the capability edges observed in AMS, Spotify and YTM.
Not provider transport, not an app integration, and no protected media retrieval.
"""
import json,os
from pathlib import Path
MUSIC_TYPES={"recording","artist","group","edition","playlist","station"}
def admitted(r,enabled):
    return r.get("kind") in MUSIC_TYPES and r.get("video") is not True and r.get("source") in enabled and bool(r.get("id"))
def playlist_owner(meta):
    if meta.get("owner")=="aria":return ("aria",None) if meta.get("authorial_recipe") else ("unknown",None)
    author=meta.get("author")
    if isinstance(author,dict) and author.get("id") and author.get("role") in ("artist","curator","user") and author.get("explicit") is True:return author["role"],author["id"]
    return "unknown",None
def playlist_page(meta,raw,state,enabled):
    # Native pages advance by raw occurrences, never by filtered visible count.
    fingerprint=(meta.get("id"),meta.get("source"),meta.get("market"),meta.get("revision"))
    if meta.get("source") not in enabled:return None
    if state is None:state=dict(fingerprint=fingerprint,next=0,items=[],seen_positions=set(),seen_recordings=set())
    if state["fingerprint"]!=fingerprint:return None
    out=list(state["items"]);positions=set(state["seen_positions"]);ids=set(state["seen_recordings"])
    expected=state["next"]
    for r in raw:
        if r.get("raw_position")!=expected or expected in positions:return None
        positions.add(expected);expected+=1
        if not admitted(r,enabled) or r["kind"]!="recording":continue
        if meta.get("owner")=="aria" and r["id"] in ids:return None
        ids.add(r["id"]);out.append(r)
    return dict(fingerprint=fingerprint,next=expected,items=out,seen_positions=positions,seen_recordings=ids)
def featured_artists(members):
    # No display-name matching, only credited typed identities.
    return sorted({a["id"] for r in members for a in r.get("artist_credits",[]) if a.get("kind")=="artist" and a.get("id") and a.get("verified") is True})
def artist_pick(artist,relation,enabled):
    return bool(relation.get("source") in enabled and relation.get("kind")=="artist_pick" and relation.get("subject_kind")=="artist" and relation.get("subject")==artist
                and relation.get("explicit") is True and relation.get("target_kind") in {"recording","group","edition","playlist"} and relation.get("target"))
def related(relation,source_kind,target_kind,subject,enabled):
    # Similar album from track never means track similarity.
    return bool(relation.get("source") in enabled and relation.get("verified") is True and relation.get("subject")==subject and
                relation.get("subject_kind")==source_kind and relation.get("target_kind")==target_kind and relation.get("target") and
                relation.get("kind")=="similar")
def chart(meta,rows,expected_market,expected_period,enabled):
    if meta.get("source") not in enabled or meta.get("market")!=expected_market or meta.get("period")!=expected_period:return None
    ranks=[r.get("rank") for r in rows]
    if any(type(x) is not int or x<=0 for x in ranks) or ranks!=sorted(set(ranks)):return None
    # Provider's actual positions survive exclusion of nonmusical entries.
    return [r for r in rows if admitted(r,enabled) and r["kind"] in {"recording","group","edition"} and r["source"]==meta["source"]]
def home(rows,enabled):
    labels={"launches":"Lançamentos","charts":"Paradas","editorial":"Playlists","essential":"Essenciais","dj_sets":"DJ mixes","radio":"Estações","artists":"Artistas","genre":"Explorar"}
    result={}
    for r in rows:
        if not admitted(r,enabled):continue
        role=r.get("role")
        if role not in labels:continue
        if role=="dj_sets" and not (r["kind"] in ("group","edition") and "dj-mix" in r.get("explicit_formats",[]) and r.get("format_verified") is True):continue
        if role=="radio" and not (r["kind"]=="station" and (r.get("seed_proven") is True or r.get("live_resource_proven") is True)):continue
        if role=="editorial" and r["kind"]!="playlist":continue
        if role=="essential" and not (r["kind"]=="playlist" and r.get("owner")=="aria" and r.get("authorial_recipe") in ("artist_essentials","genre_essentials")):continue
        result.setdefault(labels[role],[]).append(r)
    taxonomy=result.pop("Explorar",None)
    if taxonomy:result["Explorar"]=taxonomy
    return result
def next_search(meta,raw,state,enabled):
    # Each provider, type, market and query have independently bound continuation.
    finger=tuple(meta[k] for k in ("source","kind","market","query","revision"))
    if meta["source"] not in enabled:return None
    if state is None:state=dict(fingerprint=finger,offset=0,rows=[],seen=set())
    if state["fingerprint"]!=finger:return None
    out=list(state["rows"]);seen=set(state["seen"])
    for r in raw:
        if admitted(r,enabled) and r["kind"]==meta["kind"]:
            key=(r["kind"],r["id"])
            if key not in seen:seen.add(key);out.append(r)
    return dict(fingerprint=finger,offset=state["offset"]+len(raw),rows=out,seen=seen)
def tests():
    enabled={"s","aria"}
    def row(id,kind="recording",position=0,**kw):
        r=dict(id=id,kind=kind,source="s",raw_position=position);r.update(kw);return r
    meta=dict(id="p",source="s",market="BR",revision=1,owner="external")
    r1=row("a",position=0,artist_credits=[dict(id="x",kind="artist",verified=True)])
    r2=row("a",position=1)
    vid=row("v",position=2,video=True)
    r3=row("b",position=3,artist_credits=[dict(id="x",kind="artist",verified=True),dict(id="z",kind="artist",verified=False)])
    first=playlist_page(meta,[r1,r2,vid],None,enabled)
    assert first["next"]==3 and len(first["items"])==2
    second=playlist_page(meta,[r3],first,enabled)
    assert second["next"]==4 and [r["id"] for r in second["items"]]==["a","a","b"]
    assert featured_artists(second["items"])==["x"]
    assert playlist_page(meta,[r2],first,enabled) is None
    assert playlist_page(dict(meta,revision=2),[r3],first,enabled) is None
    assert playlist_page(meta,[r3],first,{"aria"}) is None
    assert playlist_page(dict(meta,owner="aria"),[r1,r2],None,enabled) is None
    assert playlist_owner(dict(meta,author={"id":"a","role":"artist","explicit":True}))==("artist","a")
    assert playlist_owner(dict(meta,author={"id":"a","role":"artist","explicit":False}))==("unknown",None)
    assert playlist_owner(dict(meta,owner="aria",authorial_recipe="artist_essentials"))==("aria",None)
    pick=dict(subject="a",subject_kind="artist",kind="artist_pick",target_kind="playlist",target="p",source="s",explicit=True)
    assert artist_pick("a",pick,enabled) and not artist_pick("b",pick,enabled) and not artist_pick("a",dict(pick,explicit=False),enabled)
    rel=dict(subject="a",subject_kind="recording",target_kind="group",target="g",kind="similar",source="s",verified=True)
    assert related(rel,"recording","group","a",enabled)
    assert not related(rel,"recording","recording","a",enabled) and not related(rel,"recording","group","a",{"aria"})
    m=dict(source="s",market="BR",period="2026-W52")
    chart_rows=[row("a",rank=1),row("v",rank=2,video=True),row("b",rank=3)]
    assert [x["rank"] for x in chart(m,chart_rows,"BR","2026-W52",enabled)]==[1,3]
    assert chart(m,chart_rows,"US","2026-W52",enabled) is None and chart(m,list(reversed(chart_rows)),"BR","2026-W52",enabled) is None
    rows=[row("around","group",role="dj_sets",explicit_formats=["dj-mix"],format_verified=True),row("fake","group",role="dj_sets",explicit_formats=[],format_verified=False),
      row("p","playlist",role="editorial"),row("show","podcast",role="editorial"),row("v","recording",role="launches",video=True),
      row("station","station",role="radio",seed_proven=True),row("fake_station","station",role="radio",live_resource_proven=False),
      row("ess","playlist",role="essential",owner="aria",authorial_recipe="artist_essentials"),row("ext","playlist",role="essential",owner="s"),
      row("genre","group",role="genre"),row("technical","artist",role="spotify section")]
    h=home(rows,enabled)
    assert set(h)=={"DJ mixes","Playlists","Estações","Essenciais","Explorar"} and list(h)[-1]=="Explorar"
    assert [x["id"] for x in h["DJ mixes"]]==["around"] and [x["id"] for x in h["Estações"]]==["station"]
    sm=dict(source="s",kind="recording",market="BR",query="abc",revision=4)
    ss=next_search(sm,[r1,r2,vid,row("a","artist")],None,enabled)
    assert ss["offset"]==4 and len(ss["rows"])==1
    assert next_search(dict(sm,query="def"),[],ss,enabled) is None
    assert next_search(dict(sm,kind="artist"),[],ss,enabled) is None
    assert next_search(sm,[],ss,{"aria"}) is None
    print("ARIA_PROVIDER_EXPERIENCE_CONTRACT",json.dumps(dict(playlist_raw_positions=True,artist_pick_explicit=True,similar_album_typed=True,chart_market_period_and_positions=True,dj_mix_typed=True,nonmusic_exclusion=True,search_context=True,proof="synthetic")))
    (Path(os.environ["RUNNER_TEMP"])/"aria-provider-experience.json").write_text(json.dumps(dict(scope="synthetic_reference_contract",playlist_visible=len(second["items"]),playlist_consumed=second["next"],home=list(h),chart_positions=[1,3])))
if __name__=="__main__":tests()
