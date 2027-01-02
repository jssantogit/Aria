#!/usr/bin/env python3
"""V5: preserve accepted V4 bytes, original printed poster plates,
licensed expressive type. No scrims, shadows, opaque labels or logo badges."""
import argparse,hashlib,io,json,subprocess,urllib.parse,urllib.request,zipfile
from pathlib import Path
import cairosvg
from PIL import Image,ImageDraw,ImageFont,ImageOps
from fontTools.ttLib import TTFont
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v3 as v3

ROOT=Path("docs/branding/editorial-v5-pilot")
PIN=(52214129698,"d2f27e5d7e684937810913a34978ad1bf11d6340",18015929618,"0383fc1fdc32c3e061e39601892c0f184c116c9db273dfb7fd542c3b5425e198")
FONT_REF="d50d12f162efc7bde4ce60f64b03949c56c9f317"
FONTS={
 "vocal":("ofl/fraunces/Fraunces-Italic[SOFT,WONK,opsz,wght].ttf","2ddf59a11b89a3d6b2816ea6ae7965026c08143a","22fa7ce5733434d0c634f6e55116f410858e938c",dict(wght=720,opsz=80,SOFT=65,WONK=1)),
 "metal":("ofl/barlowcondensed/BarlowCondensed-Black.ttf","9afd142246dc003dd340653580df49a454aeb172","2f22ba6ca4dbc12145ae40b14c3368f387cba0e2",{}),
 "kpop":("ofl/syne/Syne[wght].ttf","af1814d0f4d9d4302b57c9b0f5aab4c85847479a","f410e51ceb99dcbf9fb3048c09a525243001b542",dict(wght=780)),
 "period":("ofl/unbounded/Unbounded[wght].ttf","e3c064ddfa3acdd3af2e0f06cd2f2288cc4fcae3","1c7db28325aa3a1e8bd8978ef1d760daf3bb357b",dict(wght=700)),
 "night":("ofl/dmserifdisplay/DMSerifDisplay-Italic.ttf","5369414a2df59bf462a88aa0f04a81ff18f1eb80","be384f0ec9b54c6fed236106d3f6dfa029780b1b",{}),
 "discover":("ofl/bricolagegrotesque/BricolageGrotesque[opsz,wdth,wght].ttf","9a4ca271ff84357bb8f8830ce71b85ea3571f731","a397658a5c4ab27c349964553b7caca61a4346f6",dict(opsz=72,wdth=80,wght=780)),
}
ACCEPTED={"artist-ella","artist-twice","station-jazz","station-metal","station-kpop","period-1990","theme-jazz-mundo"}
REPO="jssantogit/Aria";N=1024;VERSION="aria-editorial-v5"
def sha(b):return hashlib.sha256(b).hexdigest()
def gitsha(b):return hashlib.sha1(("blob "+str(len(b))+"\0").encode()+b).hexdigest()
def download_font(path,h):
    url="https://raw.githubusercontent.com/google/fonts/"+FONT_REF+"/"+urllib.parse.quote(path)
    with urllib.request.urlopen(urllib.request.Request(url,headers={"User-Agent":"AriaEditorialPilot/5.0"}),timeout=30) as r:
        b=r.read(1024*1024+1)
    assert len(b)<=1024*1024 and gitsha(b)==h,("font pin",path)
    return b,url
def load_fonts(out):
    dest=out/"font-licenses";dest.mkdir()
    data={}
    for key,(path,h,license_hash,axes) in FONTS.items():
        b,url=download_font(path,h)
        license_bytes,license_url=download_font(path.rsplit("/",1)[0]+"/OFL.txt",license_hash)
        font_path=dest/(key+".ttf");font_path.write_bytes(b)
        (dest/(key+"-OFL.txt")).write_bytes(license_bytes)
        with TTFont(font_path) as tf:
            axis_list=[(a.axisTag,a.defaultValue,a.minValue,a.maxValue) for a in tf["fvar"].axes] if "fvar" in tf else []
            assert set(axes)<=set(t[0] for t in axis_list)
            vals=[axes.get(tag,default) for tag,default,low,high in axis_list]
            assert all(t[2]<=v<=t[3] for t,v in zip(axis_list,vals))
        data[key]=dict(path=font_path,font_sha256=sha(b),source=url,license=license_url,axes=vals,axis_values=axes)
    return data
def font(info,size):
    f=ImageFont.truetype(str(info["path"]),size)
    if info["axes"]:f.set_variation_by_axes(info["axes"])
    return f

def plate(name,index,ratio="square"):
    path=ROOT/name
    with Image.open(path) as p:
        w,h=p.size;assert w==h and w%2==0 and w>=1200
        q=w//2;x=index%2*q;y=index//2*q
        img=p.convert("RGB").crop((x+1,y+1,x+q-1,y+q-1))
        return ImageOps.fit(img,(768,1024) if ratio=="hero" else (1024,1024),Image.Resampling.LANCZOS),dict(path=str(path),sha256=sha(path.read_bytes()),quadrant=index)
def measured(im,mask,x,y,ink):
    # Contrast of actual opaque letter/mark pixels, not an invented drop
    # shadow or an over-conservative rectangle containing unrelated art.
    bounds=(x,y,x+mask.width,y+mask.height)
    if x<0 or y<0 or bounds[2]>im.width or bounds[3]>im.height:return 0
    pixels=im.crop(bounds).getdata();alphas=mask.getdata()
    scores=[v2.contrast(ink,p) for p,a in zip(pixels,alphas) if a>=180]
    return min(scores) if scores else 0
WHITE=(255,255,255);BLACK=(0,0,0)
def type_art(im,text,info,rects,start,minsize,inks=(WHITE,BLACK),align="left"):
    """Use pre-directed art space; choose among a few permitted placements.
    No alteration of artwork pixels behind title. Fail if it cannot fit."""
    for size in range(start,minsize-1,-3):
        f=font(info,size);d=ImageDraw.Draw(im)
        b=d.multiline_textbbox((0,0),text,font=f,spacing=round(size*.05),align=align)
        tw,th=b[2]-b[0],b[3]-b[1]
        if tw<=0 or th<=0:continue
        mask=Image.new("L",(tw,th));ImageDraw.Draw(mask).multiline_text((-b[0],-b[1]),text,font=f,fill=255,spacing=round(size*.05),align=align)
        for x,y,w,h in rects:
            if tw>w or th>h:continue
            xx=x+(w-tw)//2 if align=="center" else x
            yy=y+h-th
            for ink in inks:
                c=measured(im,mask,xx,yy,ink)
                if c<4.5:continue
                im.paste(Image.new("RGB",mask.size,ink),(xx,yy),mask)
                return dict(text=text,font_sha256=info["font_sha256"],font=info["source"],axes=info["axis_values"],size=size,bounds=[xx,yy,xx+tw,yy+th],contrast=round(c,3),shadow=False)
    raise AssertionError(("no native contrast placement",text))
def mark(im):
    # Official logo, optical width 15%, no background treatment. Placement
    # remains in upper-right zone; small shifts allowed to avoid artwork edge.
    w=round(im.width*.15);margin=round(im.width*.044)
    for variant,ink in [("aria-lockup-light.svg",WHITE),("aria-lockup-black.svg",BLACK)]:
        raw=v2.brand_bytes(variant)
        p=Image.open(io.BytesIO(cairosvg.svg2png(bytestring=raw,output_width=w))).convert("RGBA")
        p=p.crop(p.getbbox());p=p.resize((w,round(w*p.height/p.width)),Image.Resampling.LANCZOS)
        mask=p.getchannel("A")
        for mx,my in [(0,0),(.025,0),(0,.025),(.05,.01),(.075,.025),(.10,.04),(.15,.075),(.18,.085)]:
            x=im.width-margin-w-round(im.width*mx);y=margin+round(im.width*my)
            c=measured(im,mask,x,y,ink)
            if c>=4.5:
                im.paste(p,(x,y),p)
                return dict(svg=variant,sha256=sha(raw),bounds=[x,y,x+w,y+p.height],contrast=round(c,3),width_fraction=round(w/im.width,4),shadow=False,**v2.brand_proof(variant,raw))
    raise AssertionError("logo has no contrast-safe position")
def export(out,id,im,t,m):
    logo=mark(im);rec=dict(id=id,size=list(im.size),text=t,mark=logo,artwork_master=m,shadow=False,files=[])
    for scale in (1,.5):
        size=tuple(round(x*scale) for x in im.size);img=im.resize(size,Image.Resampling.LANCZOS)
        def encode():
            b=io.BytesIO();img.save(b,format="WEBP",method=6,quality=90,exact=True);return b.getvalue()
        raw=encode();assert raw==encode() and len(raw)<750000
        with Image.open(io.BytesIO(raw)) as check:assert check.size==size and check.format=="WEBP"
        path=f"{id}-{size[0]}x{size[1]}.webp";(out/path).write_bytes(raw)
        rec["files"].append(dict(path=path,sha256=sha(raw),size=list(size),bytes=len(raw)))
    print("ARIA_EDITORIAL_V5",id,json.dumps(dict(mark=logo["contrast"],title=[x["contrast"] for x in t],font=[x["size"] for x in t],shadow=False)))
    return rec
def preserve(out):
    run,head,aid,h=PIN
    def gh(path):return subprocess.check_output(["gh","api",path])
    m=json.loads(gh(f"repos/{REPO}/actions/runs/{run}"));a=json.loads(gh(f"repos/{REPO}/actions/artifacts/{aid}"))
    assert m["head_sha"]==head and m["conclusion"]=="success" and m["status"]=="completed"
    assert a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==head and a["digest"]=="sha256:"+h and not a["expired"] and a["size_in_bytes"]<10*1024**2
    data=gh(f"repos/{REPO}/actions/artifacts/{aid}/zip");assert len(data)<10*1024**2 and sha(data)==h
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        assert len(z.namelist())==len(set(z.namelist())) and sum(i.file_size for i in z.infolist())<30*1024**2
        manifest=json.loads(z.read("manifest.json"));assert manifest["scope"]=="visual_pilot_not_production_not_published"
        kept={}
        for e in manifest["entries"]:
            if e["id"] not in ACCEPTED:continue
            for f in e["files"]:
                name=f["path"];assert "/" not in name and name.endswith(".webp")
                b=z.read(name);assert sha(b)==f["sha256"] and len(b)==f["bytes"]
                (out/name).write_bytes(b)
            with Image.open(out/e["files"][0]["path"]) as im:master=im.convert("RGB")
            kept[e["id"]]=(dict(e,preserved_from_v4=aid),master)
        assert set(kept)==ACCEPTED
        (out/"CRÉDITOS.txt").write_bytes(z.read("CRÉDITOS.txt"))
        return kept
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    fonts=load_fonts(a.out);kept=preserve(a.out);records=[];entries=[]
    def keep(id,title):
        e,im=kept[id];entries.append(e);records.append((title,"Aria",im));print("ARIA_EDITORIAL_V5_PRESERVED",id)
    def add(id,title,result):
        im,m,t=result;e=export(a.out,id,im,t,m);entries.append(e);records.append((title,"Aria",im))
    keep("artist-ella","Ella Fitzgerald: essenciais")
    keep("artist-twice","TWICE: essenciais")
    keep("station-jazz","Estação de jazz")
    keep("station-metal","Estação de metal")
    keep("station-kpop","Estação de K-pop")
    im,m=plate("plates-a.png",0)
    t=[type_art(im,"Vocal\njazz",fonts["vocal"],[(47,680,380,293),(42,740,355,234),(52,792,330,178)],130,80)]
    add("genre-vocal-jazz","Vocal jazz: essenciais",(im,m,t))
    im,m=plate("plates-a.png",1)
    t=[type_art(im,"PROGRESSIVE\nMETAL",fonts["metal"],[(46,663,580,311),(44,727,490,248),(45,787,460,183)],153,82)]
    add("genre-progressive-metal","Progressive Metal: essenciais",(im,m,t))
    im,m=plate("plates-b.png",2)
    t=[type_art(im,"K-pop",fonts["kpop"],[(45,761,590,210),(43,801,530,175),(40,845,500,132)],142,84)]
    add("genre-kpop","K-pop: essenciais",(im,m,t))
    keep("period-1990","Anos 90")
    im,m=plate("plates-a.png",3)
    t=[type_art(im,"ANOS",fonts["period"],[(51,405,450,93),(53,468,440,80)],69,48),
       type_art(im,"2010",fonts["period"],[(45,557,596,270),(45,620,530,205),(48,710,520,156)],174,110)]
    add("period-2010","Anos 2010",(im,m,t))
    im,m=plate("plates-b.png",0)
    t=[type_art(im,"Jazz\nà noite",fonts["night"],[(45,615,440,293),(44,688,425,250),(42,743,385,224)],137,80)]
    add("theme-jazz-noite","Jazz à noite",(im,m,t))
    im,m=plate("plates-b.png",1,"hero")
    t=[type_art(im,"Para\ndescobrir",fonts["discover"],[(36,695,490,284),(30,752,475,224),(35,810,430,167)],112,68)]
    add("hero-discover","Para descobrir",(im,m,t))
    keep("theme-jazz-mundo","Jazz pelo mundo (conceito)")
    v3.contact(a.out/"conceitos.png",records);v3.contact(a.out/"miniaturas.png",records,True)
    manifest=dict(version=VERSION,scope="visual_pilot_not_production_not_published",preserved_artifact=PIN,entries=entries,
        fonts={k:{x:v for x,v in e.items() if x!="path"} for k,e in fonts.items()})
    (a.out/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,sort_keys=True,indent=2))
    assert len(entries)==13 and sum(bool(e.get("preserved_from_v4")) for e in entries)==7
    print("ARIA_EDITORIAL_V5_COMPLETE concepts=13 preserved_exact=7 revised=6 assets=26")
if __name__=="__main__":main()
