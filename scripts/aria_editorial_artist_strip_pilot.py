#!/usr/bin/env python3
"""Correct artist sleeve composition: one continuous header and full-width
photo. Only the three awkward layouts change; the other 18 stay exact."""
import argparse,io,json,subprocess,time,zipfile
from pathlib import Path
from PIL import Image
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity
import aria_editorial_closure_pilot as base
import aria_editorial_closure_revision as revision

PIN=(52220154141,"3ce4a4039601ff72ce906974a9a016f460297626",18018998572,"8a0a2a98faf025ceb87865783fadce0cb367ee102ecc448209ec8799cc313b2d")
CHANGE={"artist-panorama","artist-discovery","artist-decade"}
def main():
    ap=argparse.ArgumentParser();ap.add_argument("--out",type=Path,required=True);a=ap.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    run,head,aid,digest=PIN
    def gh(path):return subprocess.check_output(["gh","api",path])
    r=json.loads(gh(f"repos/{v5.REPO}/actions/runs/{run}"));info=json.loads(gh(f"repos/{v5.REPO}/actions/artifacts/{aid}"))
    assert r["head_sha"]==head and r["conclusion"]=="success"
    assert info["workflow_run"]["id"]==run and info["workflow_run"]["head_sha"]==head and info["digest"]=="sha256:"+digest and not info["expired"]
    raw=gh(f"repos/{v5.REPO}/actions/artifacts/{aid}/zip");assert len(raw)<20*1024**2 and v5.sha(raw)==digest
    records={};images={};fonts={}
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        assert len(z.namelist())==len(set(z.namelist())) and sum(f.file_size for f in z.infolist())<80*1024**2
        m=json.loads(z.read("manifest.json"));assert m["scope"]=="visual_family_closure_revision_not_runtime_not_published"
        old={e["id"]:e for e in m["entries"]};assert len(old)==21 and CHANGE<=set(old)
        for id,e in old.items():
            for f in e["files"]:
                assert "/" not in f["path"] and f["path"].endswith(".webp")
                b=z.read(f["path"]);assert len(b)==f["bytes"] and v5.sha(b)==f["sha256"]
                if id not in CHANGE:(a.out/f["path"]).write_bytes(b)
            if id not in CHANGE:
                records[id]=dict(e,preserved_from_strip_source=aid)
                with Image.open(a.out/e["files"][0]["path"]) as im:images[id]=im.convert("RGB")
        dest=a.out/"font-licenses";dest.mkdir()
        assert set(m["fonts"])==set(v5.FONTS)
        for k,f in m["fonts"].items():
            _,h,lh,_=v5.FONTS[k]
            for suffix,pin in [(".ttf",h),("-OFL.txt",lh)]:
                name=k+suffix;b=z.read("font-licenses/"+name);assert v5.gitsha(b)==pin;(dest/name).write_bytes(b)
            fonts[k]=dict(f,path=dest/(k+".ttf"))
        (a.out/"CRÉDITOS.txt").write_bytes(z.read("CRÉDITOS.txt"))
    def txt(im,text,key,rects,hi,lo,ink):
        return diversity.type_art(im,text,fonts[key],rects,hi,lo,(ink,))
    def photo(id):
        oldsource=old[id]["art"]["source"];im,credit=diversity.fetch_photo(oldsource)
        assert credit["sha256"]==oldsource["sha256"] and credit["observed_sha1"]==oldsource["observed_sha1"]
        credit["changes"]="natural tonality, crop/resize only; single editorial header + full-width photograph, no tint, no inset"
        return im,dict(source=credit,artist=old[id]["art"]["artist"],source_photo_sha256=credit["sha256"],layout="single_header_full_width_no_extra_band")
    def add(id,im,meta,title):
        e=old[id];mark=diversity.mark(im)
        # Above the photo boundary; wordmark can never touch the image seam.
        assert mark["bounds"][3]+32<=meta["photo_top"] and max(t["bounds"][3] for t in title)+24<=meta["photo_top"]
        assert all(t["contrast"]>=4.5 for t in title) and mark["contrast"]>=4.5
        records[id]=dict(id=id,family=e["family"],title=e["title"],recipe=e["recipe"],layout_group=e["layout_group"],art=meta,text=title,logo=mark,files=base.save(im,a.out,id),shadow=False,scope="visual_concept_only")
        images[id]=im.copy();print("ARIA_ARTIST_STRIP",id,meta["photo_top"],mark["bounds"],flush=True)
    # The approved Essentials hierarchy: one readable header, one full-bleed
    # photo field, no top AND bottom strips, no right-hand component.
    photo_im,meta=photo("artist-panorama")
    h=300;im=base.square("#DED4BD");im.paste(base.crop(photo_im,(1024,1024-h),(.5,.18)),(0,h));meta["photo_top"]=h
    t=[txt(im,"Panorama","strong",[(47,125,930,145)],122,86,v5.BLACK)]
    add("artist-panorama",im,meta,t);time.sleep(3)
    photo_im,meta=photo("artist-discovery")
    h=300;im=base.square("#263236");im.paste(base.crop(photo_im,(1024,1024-h),(.62,.30)),(0,h));meta["photo_top"]=h
    t=[txt(im,"Descobertas","neutral",[(47,125,930,145)],115,83,v5.WHITE)]
    add("artist-discovery",im,meta,t);time.sleep(3)
    photo_im,meta=photo("artist-decade")
    h=350;im=base.square("#402F56");im.paste(base.crop(photo_im,(1024,1024-h),(.5,.16)),(0,h));meta["photo_top"]=h
    t=[txt(im,"Anos","neutral",[(48,77,360,78)],76,56,v5.WHITE),
       txt(im,"2010","strong",[(46,174,930,151)],168,114,v5.WHITE)]
    add("artist-decade",im,meta,t)
    assert len(records)==len(images)==21 and sum("preserved_from_strip_source" in e for e in records.values())==18
    groups={}
    for id,e in old.items():groups.setdefault(e["layout_group"],[]).append((e["title"],"Categoria" if id=="category-no-photo" else "Aria",images[id]))
    for k,rows in groups.items():revision.contact(a.out/(k+".png"),rows)
    # Separate Home aspect variants from square covers to avoid implying
    # that an intentionally wide/vertical banner is a corrupted square.
    revision.contact(a.out/"miniaturas.png",[r for k,rows in groups.items() if k!="home" for r in rows],True)
    revision.contact(a.out/"artistas-revisados.png",[(old[k]["title"],"Aria",images[k]) for k in ("artist-panorama","artist-discovery","artist-decade")])
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="artist_single_strip_visual_revision_not_published",preserved_artifact=PIN,entries=[records[k] for k in old],fonts={k:{x:v for x,v in f.items() if x!="path"} for k,f in fonts.items()}),ensure_ascii=False,indent=2))
    print("ARIA_ARTIST_STRIP_COMPLETE preserved_exact=18 revised=3 concepts=21 assets=42",flush=True)
if __name__=="__main__":main()
