#!/usr/bin/env python3
"""V6 typography calibration: same accepted visual plates, restrained open
grotesks. Preserve unchanged cards byte-for-byte. No shadows or artwork edit."""
import argparse,io,json,subprocess,zipfile
from pathlib import Path
from PIL import Image
import aria_editorial_cover_v5 as v5
import aria_editorial_cover_v3 as v3

PIN=(52215165980,"4ed2ddc0d0177381af5f232b1082641b9ffc1f47",18017129435,"1ff8baf4d194584711efc850706dca8f24f575e6f4b637316d70b7ec54ec3033")
UNCHANGED={"artist-ella","artist-twice","station-jazz","station-metal","station-kpop","genre-vocal-jazz","theme-jazz-noite","period-1990","theme-jazz-mundo"}
v5.FONTS={
 "metal":("ofl/inter/Inter[opsz,wght].ttf","047c92f6e2212473dc436020afed689527076d44","21f6aff961064c2e429f570995e446bcdd555422",dict(opsz=28,wght=650)),
 "kpop":("ofl/manrope/Manrope[wght].ttf","75274da58537d6123b14f2cd0c355ad4681fc2b3","e271172a9ed0cddc895aabb6509f1c7d880b492d",dict(wght=660)),
 "period":("ofl/dmsans/DMSans[opsz,wght].ttf","c672f98060af9b2c85fca704ebd5ad9a8717c1df","4430b85ac62998e2edb914360f9ebdfe43f4deaa",dict(opsz=30,wght=700)),
 "discover":("ofl/dmsans/DMSans[opsz,wght].ttf","c672f98060af9b2c85fca704ebd5ad9a8717c1df","4430b85ac62998e2edb914360f9ebdfe43f4deaa",dict(opsz=24,wght=650)),
}
def preserve(out):
    run,head,aid,h=PIN
    def gh(path):return subprocess.check_output(["gh","api",path])
    m=json.loads(gh(f"repos/{v5.REPO}/actions/runs/{run}"));a=json.loads(gh(f"repos/{v5.REPO}/actions/artifacts/{aid}"))
    assert m["head_sha"]==head and m["conclusion"]=="success" and m["status"]=="completed"
    assert a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==head and a["digest"]=="sha256:"+h and not a["expired"] and a["size_in_bytes"]<15*1024**2
    data=gh(f"repos/{v5.REPO}/actions/artifacts/{aid}/zip");assert len(data)<15*1024**2 and v5.sha(data)==h
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        assert len(z.namelist())==len(set(z.namelist())) and sum(i.file_size for i in z.infolist())<40*1024**2
        manifest=json.loads(z.read("manifest.json"));assert manifest["scope"]=="visual_pilot_not_production_not_published" and manifest["version"]=="aria-editorial-v5"
        kept={}
        for e in manifest["entries"]:
            if e["id"] not in UNCHANGED:continue
            for f in e["files"]:
                name=f["path"];assert "/" not in name and name.endswith(".webp")
                b=z.read(name);assert v5.sha(b)==f["sha256"] and len(b)==f["bytes"]
                (out/name).write_bytes(b)
            with Image.open(out/e["files"][0]["path"]) as im:master=im.convert("RGB")
            kept[e["id"]]=(dict(e,preserved_from_v5=aid),master)
        assert set(kept)==UNCHANGED
        for key in ("vocal","night"):
            path="font-licenses/"+key+".ttf";b=z.read(path);assert v5.sha(b)==manifest["fonts"][key]["font_sha256"]
            (out/path).write_bytes(b);lpath="font-licenses/"+key+"-OFL.txt";(out/lpath).write_bytes(z.read(lpath))
        (out/"CRÉDITOS.txt").write_bytes(z.read("CRÉDITOS.txt"))
        return kept,{k:manifest["fonts"][k] for k in ("vocal","night")}
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    fonts=v5.load_fonts(a.out);kept,previous_fonts=preserve(a.out);records=[];entries=[]
    def keep(id,title):
        e,im=kept[id];entries.append(e);records.append((title,"Aria",im));print("ARIA_EDITORIAL_V6_PRESERVED",id)
    def add(id,title,im,m,t):
        e=v5.export(a.out,id,im,t,m)
        entries.append(e);records.append((title,"Aria",im))
        print("ARIA_EDITORIAL_V6",id,json.dumps(dict(font=[x["size"] for x in t],contrast=[x["contrast"] for x in t],shadow=False)))
    keep("artist-ella","Ella Fitzgerald: essenciais")
    keep("artist-twice","TWICE: essenciais")
    keep("station-jazz","Estação de jazz")
    keep("station-metal","Estação de metal")
    keep("station-kpop","Estação de K-pop")
    keep("genre-vocal-jazz","Vocal jazz: essenciais")
    im,m=v5.plate("plates-a.png",1)
    t=[v5.type_art(im,"Progressive\nMetal",fonts["metal"],[(46,630,595,342),(44,691,570,288),(45,761,520,218)],105,78)]
    add("genre-progressive-metal","Progressive Metal: essenciais",im,m,t)
    im,m=v5.plate("plates-b.png",2)
    t=[v5.type_art(im,"K-pop",fonts["kpop"],[(45,761,590,210),(43,801,530,175),(40,845,500,132)],138,95)]
    add("genre-kpop","K-pop: essenciais",im,m,t)
    keep("period-1990","Anos 90")
    im,m=v5.plate("plates-a.png",3)
    t=[v5.type_art(im,"ANOS",fonts["period"],[(51,405,450,93),(53,468,440,80)],69,48),
       v5.type_art(im,"2010",fonts["period"],[(45,550,596,274),(45,620,530,205),(48,710,520,156)],216,140)]
    add("period-2010","Anos 2010",im,m,t)
    keep("theme-jazz-noite","Jazz à noite")
    im,m=v5.plate("plates-b.png",1,"hero")
    t=[v5.type_art(im,"Para\ndescobrir",fonts["discover"],[(36,675,490,304),(30,730,475,246),(35,800,430,178)],100,70)]
    add("hero-discover","Para descobrir",im,m,t)
    keep("theme-jazz-mundo","Jazz pelo mundo (conceito)")
    v3.contact(a.out/"conceitos.png",records);v3.contact(a.out/"miniaturas.png",records,True)
    manifest=dict(version="aria-editorial-v6",scope="visual_pilot_not_production_not_published",preserved_artifact=PIN,entries=entries,
      fonts={**previous_fonts,**{k:{x:v for x,v in e.items() if x!="path"} for k,e in fonts.items()}})
    (a.out/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,sort_keys=True,indent=2))
    assert len(entries)==13 and sum(bool(e.get("preserved_from_v5")) for e in entries)==9
    print("ARIA_EDITORIAL_V6_COMPLETE concepts=13 preserved_exact=9 typography_only=4 assets=26")
if __name__=="__main__":main()
