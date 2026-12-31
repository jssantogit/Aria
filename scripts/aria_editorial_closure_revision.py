#!/usr/bin/env python3
"""Refine the approved closure matrix only where João identified visual
problems. Copy the unchanged twelve families byte for byte."""
import argparse,io,json,subprocess,time,zipfile
from pathlib import Path
from PIL import Image,ImageDraw,ImageOps
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v3 as v3
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity
import aria_editorial_closure_pilot as base

PIN=(52219249437,"0bcdcf24f9fef95d9e057c6faa4de1466118199a",18020385441,"dde21ac2308edbc6c5b841f84ffc77a44da078285af66c261074850137d4ef12")
CHANGE={"station-artist","artist-panorama","artist-collab","artist-discovery","artist-year","artist-decade","genre-hits-year","global-year","category-no-photo"}
def read_prior(out):
    run,head,aid,digest=PIN
    def gh(p):return subprocess.check_output(["gh","api",p])
    r=json.loads(gh(f"repos/{v5.REPO}/actions/runs/{run}"));a=json.loads(gh(f"repos/{v5.REPO}/actions/artifacts/{aid}"))
    assert r["head_sha"]==head and r["conclusion"]=="success"
    assert a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==head and a["digest"]=="sha256:"+digest and not a["expired"]
    raw=gh(f"repos/{v5.REPO}/actions/artifacts/{aid}/zip");assert len(raw)<20*1024**2 and v5.sha(raw)==digest
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        assert len(z.namelist())==len(set(z.namelist())) and sum(x.file_size for x in z.infolist())<70*1024**2
        old=json.loads(z.read("manifest.json"));assert old["scope"]=="visual_family_closure_not_runtime_not_published"
        byid={e["id"]:e for e in old["entries"]};assert len(byid)==len(old["entries"])==21 and CHANGE<=set(byid)
        # Pin every previous asset and only copy the approved unchanged bytes.
        images={}
        for id,e in byid.items():
            for f in e["files"]:
                name=f["path"];assert "/" not in name and name.endswith(".webp")
                b=z.read(name);assert len(b)==f["bytes"] and v5.sha(b)==f["sha256"]
                if id not in CHANGE:(out/name).write_bytes(b)
            if id not in CHANGE:
                with Image.open(out/e["files"][0]["path"]) as im:images[id]=im.convert("RGB")
        dest=out/"font-licenses";dest.mkdir();fonts={}
        assert set(old["fonts"])==set(v5.FONTS)
        for key,info in old["fonts"].items():
            _,h,license_h,_=v5.FONTS[key]
            for ext,expected in [(".ttf",h),("-OFL.txt",license_h)]:
                name=key+ext;b=z.read("font-licenses/"+name);assert v5.gitsha(b)==expected;(dest/name).write_bytes(b)
            assert v5.sha((dest/(key+".ttf")).read_bytes())==info["font_sha256"]
            fonts[key]=dict(info,path=dest/(key+".ttf"))
        return byid,images,fonts
def contact(path,records,small=False):
    # Up to two lines; clipped/ellipsized in the contact preview only.
    # Long labels never overlap neighbouring cards. Full labels in manifest.
    size=155 if small else 270;gap=23;pad=35;cols=3
    rows=[records[i:i+cols] for i in range(0,len(records),cols)]
    heights=[max(round(size*im.height/im.width) for _,_,im in row)+84 for row in rows]
    sheet=Image.new("RGB",(pad*2+size*cols+gap*(cols-1),pad*2+sum(heights)),"#0A0A0A")
    d=ImageDraw.Draw(sheet);y=pad
    def wrap(label,font):
        words=label.split();lines=[];line=""
        for w in words:
            trial=(line+" "+w).strip()
            if d.textlength(trial,font=font)<=size:line=trial
            else:
                if line:lines.append(line)
                line=w
        if line:lines.append(line)
        if len(lines)>2:lines=lines[:2];lines[-1]+="…"
        for i,s in enumerate(lines):
            if d.textlength(s,font=font)>size:
                s=s.removesuffix("…")
                while s and d.textlength(s+"…",font=font)>size:s=s[:-1]
                lines[i]=s+"…"
        return lines
    for row,rh in zip(rows,heights):
        for j,(title,subtitle,img) in enumerate(row):
            x=pad+j*(size+gap);h=round(size*img.height/img.width);p=img.resize((size,h),Image.Resampling.LANCZOS)
            mask=Image.new("L",p.size);ImageDraw.Draw(mask).rounded_rectangle((0,0,size-1,h-1),radius=round(size*.06),fill=255);sheet.paste(p,(x,y),mask)
            f=v2.font(title,14 if small else 20,False);step=19 if small else 24
            lines=wrap(title,f)
            for k,s in enumerate(lines):d.text((x,y+h+7+k*step),s,font=f,fill="#F6F6F7")
            d.text((x,y+h+9+step*len(lines)),subtitle,font=v2.font(subtitle,15 if small else 20,False),fill="#ADADB2")
        y+=rh
    sheet.save(path,optimize=True)
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    old,images,fonts=read_prior(a.out);entries={k:dict(e,preserved_from_closure=PIN[2]) for k,e in old.items() if k not in CHANGE}
    # Use exact original licensed photographs, not the colorized category
    # thumbs, not generated portraits. Keep original colors/monochrome.
    photos={}
    for key,anchor in [("ella","station-artist"),("twice","artist-collab"),("prog","artist-discovery")]:
        source=old[anchor]["art"]["source"]
        im,credit=diversity.fetch_photo(source)
        assert credit["observed_sha1"]==source["observed_sha1"] and credit["sha256"]==source["sha256"]
        credit["changes"]="crop/resize only; original photograph tonality preserved, no duotone; editorial layout"
        photos[key]=(im,dict(source=credit,artist=old[anchor]["art"]["artist"],source_photo_sha256=credit["sha256"]))
        print("ARIA_CLOSURE_NATURAL_PHOTO",key,credit["observed_sha1"],flush=True);time.sleep(3)
    def txt(im,text,key,rects,hi,lo,inks=(v5.WHITE,v5.BLACK),align="left"):
        return diversity.type_art(im,text,fonts[key],rects,hi,lo,inks,align)
    def add(id,im,proof,text=(),brand=True):
        e=old[id];logo=diversity.mark(im) if brand else None
        entries[id]=dict(id=id,family=e["family"],title=e["title"],recipe=e["recipe"],layout_group=e["layout_group"],art=proof,text=list(text),logo=logo,files=base.save(im,a.out,id),shadow=False,scope="visual_concept_only")
        images[id]=im.copy()
        print("ARIA_CLOSURE_REVISED",id,json.dumps({"text_sizes":[t["size"] for t in text],"logo":None if logo is None else logo["contrast"]}),flush=True)
    ella,ep=photos["ella"];twice,tp=photos["twice"];prog,pp=photos["prog"]
    # Station: one centered portrait in its own gradient field. The real artist
    # is not the category's tinted decorative thumbnail.
    im=v3.field(1024,1024,"#163347",[("#326782",.18,.12,.55,.75)])
    circle=base.crop(ella,(612,612),(.5,.20));mask=Image.new("L",circle.size);ImageDraw.Draw(mask).ellipse((0,0,611,611),fill=255)
    im.paste(circle,(206,155),mask)
    t=[txt(im,"Ella Fitzgerald","neutral",[(48,804,928,165)],104,69,(v5.WHITE,),"center")]
    add("station-artist",im,ep,t)
    # A complete edge-to-edge photograph with a deliberate editorial caption
    # band, no right-side inset/rectangle. Preserve the singer's expression.
    im=base.square("#DED4BD");im.paste(base.crop(ella,(1024,684),(.5,.18)),(0,104))
    t=[txt(im,"Panorama","strong",[(48,832,928,144)],132,91,(v5.BLACK,))]
    add("artist-panorama",im,ep,t)
    # Reuse successful series architecture, replacing only the tint.
    im=base.square("#E9B7C9");im.paste(base.crop(twice,(1024,690),(.5,.17)),(0,334))
    t=[txt(im,"Colaborações","neutral",[(48,141,925,165)],112,77,(v5.BLACK,))]
    add("artist-collab",im,tp,t)
    # Caligula's Horse: photograph fills the entire width. Text is below in
    # the cover's intentional band, not an inset photo card in the corner.
    im=base.square("#263236");im.paste(base.crop(prog,(1024,695),(.62,.30)),(0,105))
    t=[txt(im,"Descobertas","neutral",[(47,847,930,133)],125,82,(v5.WHITE,))]
    add("artist-discovery",im,pp,t)
    im=base.square("#B2C7D4");im.paste(base.crop(ella,(1024,540),(.5,.18)),(0,484))
    t=[txt(im,"Ella Fitzgerald","neutral",[(50,103,916,100)],86,55,(v5.BLACK,)),
       txt(im,"1959","strong",[(48,215,920,237)],245,175,(v5.BLACK,))]
    add("artist-year",im,ep,t)
    # A year/decade series retains its date hierarchy; no corner photo.
    im=base.square("#402F56");im.paste(base.crop(twice,(1024,612),(.5,.18)),(0,104))
    t=[txt(im,"Anos","neutral",[(47,742,340,90)],78,55,(v5.WHITE,)),
       txt(im,"2010","strong",[(47,826,930,163)],183,131,(v5.WHITE,))]
    add("artist-decade",im,tp,t)
    # Period art conveys era instead of generic shapes. Layout uses the
    # authored negative spaces; no dark scrim or title shadow.
    im,m=base.plate("revision-plates.png",0)
    t=[txt(im,"K-pop","neutral",[(47,580,420,130),(47,625,385,112)],115,77,(v5.WHITE,)),
       txt(im,"2025","strong",[(45,752,405,220),(45,790,365,174)],162,111,(v5.WHITE,))]
    add("genre-hits-year",im,m,t)
    im,m=base.plate("revision-plates.png",1)
    t=[txt(im,"Música em","neutral",[(48,606,510,120),(48,650,470,102)],95,60,(v5.BLACK,)),
       txt(im,"2009","strong",[(46,770,600,210),(46,805,530,168)],197,120,(v5.BLACK,))]
    add("global-year",im,m,t)
    im,m=base.plate("revision-plates.png",2)
    add("category-no-photo",im,dict(m,representation="original anonymous choir illustration; no artist likeness or identity claim"),(),False)
    assert len(entries)==len(images)==21 and sum("preserved_from_closure" in e for e in entries.values())==12
    assert all(t["contrast"]>=4.5 and not t["shadow"] for e in entries.values() for t in e["text"])
    groups={}
    for id,e in old.items():groups.setdefault(e["layout_group"],[]).append((e["title"],"Categoria" if id=="category-no-photo" else "Aria",images[id]))
    for k,rows in groups.items():contact(a.out/(k+".png"),rows)
    contact(a.out/"miniaturas.png",[r for rows in groups.values() for r in rows],True)
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="visual_family_closure_revision_not_runtime_not_published",preserved_artifact=PIN,entries=[entries[k] for k in old],fonts={k:{x:v for x,v in f.items() if x!="path"} for k,f in fonts.items()}),ensure_ascii=False,indent=2))
    (a.out/"CRÉDITOS.txt").write_text("\n".join(f"{k}: {p['source']['credit']} | {p['source']['license']} | {p['source']['source']} | {p['source']['license_url']} | natural tonality, crop/resize (SA derivative inherits license)" for k,(_,p) in photos.items()),encoding="utf-8")
    print("ARIA_CLOSURE_REVISION_COMPLETE preserved_exact=12 revised=9 concepts=21 assets=42",flush=True)
if __name__=="__main__":main()
