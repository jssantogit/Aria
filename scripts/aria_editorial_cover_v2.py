#!/usr/bin/env python3
"""Original editorial artwork pilot based on the approved Aria wordmark.
Two exact licensed portraits; no provider playlist/album artwork or audio."""
import argparse,hashlib,io,json,math,random,urllib.parse,urllib.request
from pathlib import Path
import cairosvg
from PIL import Image,ImageDraw,ImageFont,ImageColor,ImageOps,ImageFilter
from fontTools.ttLib import TTFont

N=1024
# The signature is the approved app wordmark, not a newly typeset logo.
# Pure editorial white/black retain the existing measured-contrast contract.
BRAND=Path("docs/branding/grafite-1.0")
BRAND_REVISION="grafite-1.0"
BRAND_SOURCE_COMMIT="ceb129798d4cdfa409a59b0efbdb26278fcd67ff"
BRAND_SOURCES={
    "aria-lockup-light.svg":("aria-wordmark-grafite.svg",b'fill="#F4F4F4"',b'fill="#FFFFFF"'),
    "aria-lockup-black.svg":("aria-wordmark-porcelana.svg",b'fill="#111111"',b'fill="#000000"'),
}
BRAND_SOURCE_SHA256={"aria-wordmark-grafite.svg":"3ad5a75c36ca581da6ebeb58967f775138db549d0665e63a5d55d6f79dc9b74a","aria-wordmark-porcelana.svg":"700a88319570358c51d3e5e151789b1eccd6fd5ec717df177e23ce6ce50ef413"}
def brand_bytes(variant):
    source,old,new=BRAND_SOURCES[variant]
    canonical=(BRAND/source).read_bytes()
    assert hash256(canonical)==BRAND_SOURCE_SHA256[source],"approved wordmark source drift"
    raw=(BRAND/variant).read_bytes()
    assert canonical.count(old)==1 and raw==canonical.replace(old,new,1),"editorial brand contour drift"
    return raw

def brand_proof(variant,raw):
    assert raw==brand_bytes(variant),"brand render bytes mismatch"
    source=BRAND_SOURCES[variant][0]
    return dict(brand_revision=BRAND_REVISION,brand_source_commit=BRAND_SOURCE_COMMIT,
                brand_source_svg=source,brand_source_sha256=hash256((BRAND/source).read_bytes()))

FONT=Path("/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf")
BOLD=Path("/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf")
CJK=Path("/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc")
VERSION="aria-editorial-v2-pilot"
PHOTOS={
 "ella":dict(filename="Ella Fitzgerald, New York, ca. Nov. 1946 (William P. Gottlieb 02861).jpg",sha1="65a56afe6e6d9be64f40b2675c9cdceecf0ca488",size=169648,dimensions=[1024,1010],credit="William P. Gottlieb, Library of Congress, November 1946",license="Public domain (PD-Gottlieb)",license_url="https://www.loc.gov/free-to-use/gottlieb-jazz-photos/"),
 "twice":dict(filename="Twice in a showcase on April 29, 2018 (1).jpg",sha1="9eaa8f03e25eaa148b67f9200ed94f64138ee7d4",size=475524,dimensions=[800,497],credit="시간은금! (0423chaeyoung.tistory.com), 29 April 2018",license="CC BY 4.0",license_url="https://creativecommons.org/licenses/by/4.0/"),
}
def hash256(b):return hashlib.sha256(b).hexdigest()
def rgb(s):return ImageColor.getrgb(s)
def mix(a,b,t):return tuple(round(x*(1-t)+y*t) for x,y in zip(a,b))
def luma(c):
    q=[v/255 for v in c];q=[v/12.92 if v<=.04045 else ((v+.055)/1.055)**2.4 for v in q]
    return sum(a*b for a,b in zip(q,[.2126,.7152,.0722]))
def contrast(a,b):a,b=sorted((luma(a),luma(b)));return (b+.05)/(a+.05)
def ink_for(im,rect):
    crop=im.crop(rect);pixels=list(crop.getdata())
    candidates=[(0,0,0),(255,255,255)]
    scores=[min(contrast(k,p) for p in pixels) for k in candidates]
    i=max(range(2),key=scores.__getitem__)
    return candidates[i],scores[i]
def font(text,size,bold=True):
    path=BOLD if bold else FONT;index=0
    if any(0x3000<=ord(ch)<=0xd7ff for ch in text):
        path=CJK
        for i in range(10):
            try:f=ImageFont.truetype(str(path),size,index=i)
            except OSError:raise AssertionError("Korean face unavailable")
            if "KR" in f.getname()[0]:index=i;break
        else:raise AssertionError("Korean face unavailable")
    with TTFont(path,fontNumber=index if path.suffix==".ttc" else -1) as t:
        assert all(ch.isspace() or ord(ch) in t.getBestCmap() for ch in text),"glyph coverage"
    return ImageFont.truetype(str(path),size,index=index)
def image_photo(key):
    p=PHOTOS[key];name=p["filename"].replace(" ","_");h=hashlib.md5(name.encode()).hexdigest()
    url=f"https://upload.wikimedia.org/wikipedia/commons/{h[0]}/{h[:2]}/{urllib.parse.quote(name)}"
    req=urllib.request.Request(url,headers={"User-Agent":"AriaEditorialArtworkPilot/2.0 (bounded licensed photo; https://github.com/jssantogit/Aria)"})
    with urllib.request.urlopen(req,timeout=30) as r:
        assert urllib.parse.urlparse(r.geturl()).hostname=="upload.wikimedia.org"
        raw=r.read(1024*1024+1)
    assert len(raw)==p["size"] and hashlib.sha1(raw).hexdigest()==p["sha1"],"source photo pin"
    with Image.open(io.BytesIO(raw)) as im:
        assert im.format=="JPEG" and list(im.size)==p["dimensions"]
        return ImageOps.exif_transpose(im).convert("RGB"),dict(p,source="https://commons.wikimedia.org/wiki/File:"+urllib.parse.quote(name),download=url,sha256=hash256(raw),changes="crop or fit, resize, editorial frame; no invented likeness")
def grad(w,h,a,b,axis="diag"):
    a,b=rgb(a),rgb(b);im=Image.new("RGB",(128,128))
    vals=[]
    for y in range(128):
        for x in range(128):
            t=(y/127 if axis=="vertical" else (x/127+y/127)/2)
            t=t*t*(3-2*t);vals.append(mix(a,b,t))
    im.putdata(vals);return im.resize((w,h),Image.Resampling.BICUBIC)
def letter(im,text,rect,maxsize,minsize=44,bold=True,align="left",ink=None):
    x,y,w,h=rect;d=ImageDraw.Draw(im)
    for size in range(maxsize,minsize-1,-2):
        f=font(text,size,bold);box=d.multiline_textbbox((0,0),text,font=f,spacing=round(size*.05))
        tw,th=box[2]-box[0],box[3]-box[1]
        if tw<=w and th<=h:break
    else:raise AssertionError("text does not fit "+text)
    xx=x+(w-tw)//2 if align=="center" else x
    yy=y+h-th
    pos=(xx-box[0],yy-box[1]);bb=(xx,yy,xx+tw,yy+th)
    if ink is None:ink,score=ink_for(im,bb)
    else:score=min(contrast(ink,p) for p in im.crop(bb).getdata())
    assert score>=4.5,(text,score,bb)
    d.multiline_text(pos,text,font=f,fill=ink,spacing=round(size*.05),align=align)
    return dict(text=text,bounds=bb,contrast=round(score,3),size=size)
def logo(im):
    # Exact official black/white vector; no synthesized wordmark. Width is
    # 21% of cover, same optical placement on every family.
    w=round(im.width*.21);margin=round(im.width*.045)
    bbox=(im.width-margin-w,margin,im.width-margin,margin+round(w*.44))
    ink,score=ink_for(im,bbox)
    f=BRAND/("aria-lockup-black.svg" if ink==(0,0,0) else "aria-lockup-light.svg")
    raw=brand_bytes(f.name);p=cairosvg.svg2png(bytestring=raw,output_width=w)
    mark=Image.open(io.BytesIO(p)).convert("RGBA")
    mark=mark.crop(mark.getbbox());mark=mark.resize((w,round(mark.height*w/mark.width)),Image.Resampling.LANCZOS)
    xx=im.width-margin-w;yy=margin
    # Compute exact full logo rectangle contrast rather than average background.
    box=(xx,yy,xx+w,yy+mark.height)
    _,score_actual=ink_for(im,box)
    actual=min(contrast(ink,p) for p in im.crop(box).getdata())
    assert actual>=4.5,("logo contrast",actual)
    im.paste(mark,(xx,yy),mark)
    return dict(svg=str(f),sha256=hash256(raw),bounds=box,contrast=round(actual,3),**brand_proof(f.name,raw))
def artist(key,photo,color,fit):
    im=Image.new("RGB",(N,N),color);h=318
    region=(N,N-h)
    if fit:
        # The full group remains visible; no member is cropped out.
        fitted=ImageOps.contain(photo,region,Image.Resampling.LANCZOS)
        ImageDraw.Draw(im).rectangle((0,h,N,N),fill="#0C0C0E")
        im.paste(fitted,((N-fitted.width)//2,h+(region[1]-fitted.height)//2))
    else:
        im.paste(ImageOps.fit(photo,region,Image.Resampling.LANCZOS,centering=(.5,.28)),(0,h))
    t=letter(im,"Essenciais",(46,138,932,151),122)
    return im,[t]
def station(title,a,b):
    im=grad(N,N,a,b,"vertical")
    t=letter(im,title,(46,682,932,294),128)
    return im,[t]
def genre(kind):
    if kind=="jazz":
        im=Image.new("RGB",(N,N),"#E5BA65");d=ImageDraw.Draw(im)
        # Bold offset blocks, keyboard rhythm and a blue circular counterform.
        d.ellipse((65,106,790,825),fill="#27566D")
        d.ellipse((212,258,644,690),fill="#DB713A")
        for i in range(7):
            x=92+i*94;y=225+(i%2)*38
            d.polygon([(x,y),(x+60,y-22),(x+240,y+289),(x+175,y+330)],fill=("#F4EDD8" if i%2==0 else "#183A48"))
        d.rectangle((0,744,N,N),fill="#173948")
        label="Vocal jazz"
    elif kind=="metal":
        im=Image.new("RGB",(N,N),"#291D36");d=ImageDraw.Draw(im)
        # Asymmetric interlocked planes evoke progressive rhythmic structure.
        for i,c in enumerate(["#F8A249","#9E3A4C","#E87356","#536A8D","#EABF85","#553E63"]):
            x=28+i*142
            d.polygon([(x-220,120),(x+90,120),(x+430,565),(x+100,718),(x-30,535),(x+74,436)],fill=c)
        d.rectangle((0,0,N,156),fill="#291D36");d.rectangle((0,735,N,N),fill="#21182D");label="Progressive\nMetal"
    else:
        im=Image.new("RGB",(N,N),"#F6DBE7");d=ImageDraw.Draw(im)
        for i,c in enumerate(["#ED5A83","#7149C3","#FFB944","#38A7B1","#F35B5C"]):
            x=50+i*160
            d.rounded_rectangle((x-50,170+(i%2)*125,x+218,690-(i%2)*30),radius=134,fill=c)
            d.ellipse((x+20,335,x+167,482),fill="#F6DBE7")
        d.rectangle((0,744,N,N),fill="#6B408D");label="K-pop"
    return im,[letter(im,label,(46,758,932,230),115)]
def period(decade):
    if decade==1990:
        im=Image.new("RGB",(N,N),"#F1DBC0");d=ImageDraw.Draw(im)
        # Saturated offset forms and sticker-like blocks, not copied artwork.
        for pts,c in [([(0,184),(493,88),(920,530),(1060,310),(1060,764),(0,905)],"#A52C55"), ([(0,560),(428,170),(955,494),(1024,913),(0,913)],"#135D66"), ([(0,0),(165,0),(0,220)],"#E09346")]:d.polygon(pts,fill=c)
        d.rectangle((0,750,N,N),fill="#143E4E")
        d.rectangle((76,193,942,647),fill="#F7E8CD")
        t=letter(im,"90",(92,235,840,358),410,180,True,"center")
        sub=letter(im,"Anos 90",(46,790,932,187),120)
    else:
        im=grad(N,N,"#1C2754","#371B69");d=ImageDraw.Draw(im)
        for i in range(6):
            x=80+i*148;d.ellipse((x-100,185-i*9,x+400,685-i*9),outline=["#A759DC","#597BE0","#46D4C1"][i%3],width=22)
        d.rectangle((44,300,980,677),fill="#1B244B")
        d.rectangle((0,750,N,N),fill="#271E50")
        t=letter(im,"2010",(60,310,904,335),310,160,True,"center")
        sub=letter(im,"Anos 2010",(46,790,932,187),120)
    return im,[t,sub]
def themed():
    im=Image.new("RGB",(N,N),"#F5EDDE");d=ImageDraw.Draw(im)
    # A small editorial print inside warm negative space; handmade waves.
    art=grad(820,596,"#E99464","#284A68","vertical");a=ImageDraw.Draw(art)
    a.ellipse((490,64,716,290),fill="#F7D48C")
    rng=random.Random(705)
    for i,c in enumerate(["#B56555","#91666E","#52657C","#304C68"]):
        top=245+i*76;points=[(x,top+int(32*math.sin(x/(100+i*26)+i))) for x in range(0,821,10)]
        a.polygon(points+[(820,596),(0,596)],fill=c)
    im.paste(art,(102,186))
    return im,[letter(im,"Jazz à noite",(102,810,820,143),104,56,False)]
def hero():
    w,h=768,1024;im=grad(w,h,"#272B62","#33235A");d=ImageDraw.Draw(im)
    # Original 3:4 graphic driven by a rising rhythm of colored ribbon-like forms.
    for j,c in enumerate(["#E68D66","#E4B86E","#547FA9","#6F57AE","#B65D92"]):
        y=176+j*93
        pts=[(-100,y+100),(w*0.52,y-70),(w+140,y+60),(w+140,y+180),(w*.52,y+50),(-100,y+220)]
        d.polygon(pts,fill=c)
    d.rectangle((0,716,w,h),fill="#211B39")
    t=letter(im,"Para\ndescobrir",(36,742,w-72,220),102)
    return im,[t]
def manifest_entry(id,family,im,proof,out,photo=None):
    mark=logo(im)
    rec=dict(id=id,family=family,size=list(im.size),title=proof,mark=mark,photo=photo,files=[])
    for scale in [1,.5]:
        size=(round(im.width*scale),round(im.height*scale))
        thumb=im.resize(size,Image.Resampling.LANCZOS)
        buf=io.BytesIO();thumb.save(buf,format="WEBP",quality=90,method=6,exact=True)
        raw=buf.getvalue();assert len(raw)<750000
        with Image.open(io.BytesIO(raw)) as check:assert check.size==size and check.format=="WEBP"
        b=io.BytesIO();thumb.save(b,format="WEBP",quality=90,method=6,exact=True);assert b.getvalue()==raw
        name=f"{id}-{size[0]}x{size[1]}.webp";(out/name).write_bytes(raw)
        rec["files"].append(dict(path=name,sha256=hash256(raw),bytes=len(raw),size=list(size)))
    return rec
def contact(out,records,small=False):
    # Product-like contact sheet: dark surface with distinct families,
    # unbranded metadata below the artwork. Original covers remain squared.
    size=155 if small else 270;gap=23;pad=40;cols=3;cellh=round(size*4/3)+84
    sheet=Image.new("RGB",(pad*2+cols*size+(cols-1)*gap,pad*2+math.ceil(len(records)/cols)*cellh),"#090909")
    d=ImageDraw.Draw(sheet)
    for i,(id,label,sub,im) in enumerate(records):
        x=pad+(i%cols)*(size+gap);y=pad+(i//cols)*cellh
        h=round(size*im.height/im.width)
        thumb=im.resize((size,h),Image.Resampling.LANCZOS)
        mask=Image.new("L",thumb.size);ImageDraw.Draw(mask).rounded_rectangle((0,0,size-1,h-1),radius=round(size*.06),fill=255)
        sheet.paste(thumb,(x,y),mask)
        for txt,offset,color in [(label,8,"#FFFFFF"),(sub,31,"#ADADB2")]:
            f=font(txt,15 if small else 20,False)
            # Keep real label text available in manifest; fit captions in contact sheet.
            while d.textlength(txt,font=f)>size and f.size>10:f=font(txt,f.size-1,False)
            d.text((x,y+h+offset),txt,font=f,fill=color)
    sheet.save(out,format="PNG",optimize=True)
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    photos={k:image_photo(k) for k in PHOTOS};records=[];entries=[]
    def add(id,family,label,sub,result,photo=None):
        im,t=result;meta=manifest_entry(id,family,im,t,a.out,photo)
        entries.append(meta);records.append((id,label,sub,im))
        print("ARIA_EDITORIAL_V2",id,json.dumps(dict(size=meta["size"],logo=meta["mark"]["contrast"],title=[x["contrast"] for x in t],bytes=sum(x["bytes"] for x in meta["files"]))))
    add("ella-essenciais","artist","Ella Fitzgerald: essenciais","Aria",artist("ella",photos["ella"][0],"#8AC9D3",False),photos["ella"][1])
    add("twice-essenciais","artist","TWICE: essenciais","Aria",artist("twice",photos["twice"][0],"#F2A7B8",True),photos["twice"][1])
    add("station-jazz","station","Estação de jazz","Aria",station("Jazz","#006377","#004155"))
    add("station-metal","station","Estação de metal","Aria",station("Metal","#852A45","#35182E"))
    add("station-kpop","station","Estação de K-pop","Aria",station("K-pop","#6B47B2","#43247D"))
    add("genre-vocal-jazz","genre","Vocal jazz: essenciais","Aria",genre("jazz"))
    add("genre-prog-metal","genre","Progressive Metal: essenciais","Aria",genre("metal"))
    add("genre-kpop","genre","K-pop: essenciais","Aria",genre("kpop"))
    add("period-1990","period","Anos 90","Aria",period(1990))
    add("period-2010","period","Anos 2010","Aria",period(2010))
    add("jazz-noite","theme","Jazz à noite","Aria",themed())
    add("discover-hero","hero","Para descobrir","Aria",hero())
    contact(a.out/"conceitos.png",records);contact(a.out/"miniaturas.png",records,True)
    credits=["Piloto visual — fotografias de referência, não utilizadas como endosso. Todas as artes compostas são candidatas não publicadas.\n"]
    for k,(_,p) in photos.items():credits.append(f"{k}: {p['credit']} | {p['license']} | {p['source']} | {p['license_url']} | {p['changes']}")
    (a.out/"CRÉDITOS.txt").write_text("\n".join(credits),encoding="utf-8")
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="not_production_not_published",version=VERSION,entries=entries),ensure_ascii=False,sort_keys=True,indent=2))
    assert len(entries)==12 and len({f["sha256"] for e in entries for f in e["files"]})==24
    print("ARIA_EDITORIAL_V2_COMPLETE concepts=12 assets=24")
if __name__=="__main__":main()
