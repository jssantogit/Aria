#!/usr/bin/env python3
"""V4 art-directed hybrid pilot. Two original illustration sheets, official
brand and typography applied deterministically. Not a production publication."""
import argparse,json,math
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont,ImageFilter,ImageOps
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v3 as v3

N=1024
VERSION="aria-editorial-v4-art-directed-pilot"
PLATES=Path("docs/branding/editorial-v4-pilot")
SERIF=Path("/usr/share/fonts/truetype/noto/NotoSerif-BoldItalic.ttf")
SERIF_REG=Path("/usr/share/fonts/truetype/noto/NotoSerif-Regular.ttf")
SANS=v2.BOLD

def plate(name,index,ratio="square"):
    path=PLATES/name
    with Image.open(path) as sheet:
        w,h=sheet.size;assert w==h and w%2==0 and w>=1200
        side=w//2;x=index%2*side;y=index//2*side
        # One-pixel inset isolates exact quadrant boundaries.
        pic=sheet.convert("RGB").crop((x+1,y+1,x+side-1,y+side-1))
        size=(768,1024) if ratio=="hero" else (N,N)
        return ImageOps.fit(pic,size,Image.Resampling.LANCZOS,centering=(.50,.5)),dict(
            source=str(path),sha256=v2.hash256(path.read_bytes()),quadrant=index,method="original generated artwork, isolated quadrant; typography and brand deterministic")

def protect(im,box,ink,goal=4.6):
    """Local feathered tonal treatment under type, not a hard bar.
    Keep the original plate untouched if legibility is already sufficient."""
    score=min(v2.contrast(ink,p) for p in im.crop(box).getdata())
    if score>=goal:return score
    delta=35;blur=18
    for opacity in (50,85,125,165,205,240,255):
        mask=Image.new("L",im.size)
        d=ImageDraw.Draw(mask);d.rectangle((box[0]-delta,box[1]-delta,box[2]+delta,box[3]+delta),fill=opacity)
        mask=mask.filter(ImageFilter.GaussianBlur(blur))
        bg=(8,12,22) if ink==(255,255,255) else (250,242,224)
        candidate=Image.composite(Image.new("RGB",im.size,bg),im,mask)
        score=min(v2.contrast(ink,p) for p in candidate.crop(box).getdata())
        if score>=goal:
            im.paste(candidate);return score
    raise AssertionError(("legibility",box,score))

def editorial_type(im,text,rect,font_path=SANS,maxsize=126,minsize=44,ink=(255,255,255),align="left"):
    x,y,w,h=rect;d=ImageDraw.Draw(im)
    assert font_path.exists(),font_path
    for size in range(maxsize,minsize-1,-2):
        f=ImageFont.truetype(str(font_path),size)
        box=d.multiline_textbbox((0,0),text,font=f,spacing=round(size*.04))
        tw,th=box[2]-box[0],box[3]-box[1]
        if tw<=w and th<=h:break
    else:raise AssertionError(("fit",text))
    xx=x+(w-tw)//2 if align=="center" else x
    yy=y+h-th
    bounds=(xx,yy,xx+tw,yy+th)
    score=protect(im,bounds,ink)
    ImageDraw.Draw(im).multiline_text((xx-box[0],yy-box[1]),text,font=f,spacing=round(size*.04),fill=ink,align=align)
    return dict(text=text,bounds=bounds,contrast=round(score,3),size=size,font=font_path.name,method="feathered local legibility only")
def prepare_mark(im):
    w=round(im.width*.15);margin=round(im.width*.044)
    box=(im.width-margin-w,margin,im.width-margin,margin+round(w*.45))
    ink,score=v2.ink_for(im,box)
    if score<4.6:protect(im,box,ink)

def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    photos={k:v2.image_photo(k) for k in v2.PHOTOS};records=[];entries=[]
    def add(case,title,result,photo=None,art=None):
        im,t=result;prepare_mark(im)
        e=v3.export(a.out,case,im,t,photo);e["artwork_master"]=art
        entries.append(e);records.append((title,"Aria",im))
    # Retain the V3 families that were already closer to the target.
    add("artist-ella","Ella Fitzgerald: essenciais",v3.artist("ella",photos["ella"][0],"#B4CFCD"),photos["ella"][1])
    add("artist-twice","TWICE: essenciais",v3.artist("twice",photos["twice"][0],"#DFA7BF"),photos["twice"][1])
    add("station-jazz","Estação de jazz",v3.station("Jazz",("#00404E",[("#1295AB",.25,.17,.59,.93),("#077991",.87,.66,.45,.6)])))
    add("station-metal","Estação de metal",v3.station("Metal",("#311B2B",[("#B24C5E",.26,.19,.54,.86),("#5A2E52",.88,.78,.45,.6)])))
    add("station-kpop","Estação de K-pop",v3.station("K-pop",("#3D2864",[("#9168D4",.16,.11,.52,.8),("#BD619D",.8,.25,.28,.5)])))
    # Each original master uses its own art direction and appropriate type.
    im,m=plate("editorial-plates-a.png",0)
    t=[editorial_type(im,"Vocal\njazz",(52,715,800,254),SERIF,125,68)]
    add("genre-vocal-jazz","Vocal jazz: essenciais",(im,t),art=m)
    im,m=plate("editorial-plates-a.png",1)
    t=[editorial_type(im,"Progressive\nMetal",(48,735,960,239),SANS,110,64)]
    add("genre-progressive-metal","Progressive Metal: essenciais",(im,t),art=m)
    im,m=plate("editorial-plates-a.png",2)
    t=[editorial_type(im,"K-pop",(49,750,800,219),SANS,137,70)]
    add("genre-kpop","K-pop: essenciais",(im,t),art=m)
    im,m=plate("editorial-plates-b.png",0)
    t=[editorial_type(im,"ANOS",(330,284,390,107),SANS,77,55,(0,0,0)),
       editorial_type(im,"90",(285,405,520,332),SANS,410,170,(0,0,0),"center")]
    add("period-1990","Anos 90",(im,t),art=m)
    im,m=plate("editorial-plates-b.png",1)
    t=[editorial_type(im,"ANOS",(95,280,470,100),SANS,74,52),
       editorial_type(im,"2010",(68,405,828,270),SANS,284,128)]
    add("period-2010","Anos 2010",(im,t),art=m)
    im,m=plate("editorial-plates-a.png",3)
    t=[editorial_type(im,"Jazz\nà noite",(55,714,730,251),SERIF,112,60)]
    add("theme-jazz-noite","Jazz à noite",(im,t),art=m)
    im,m=plate("editorial-plates-b.png",2,"hero")
    t=[editorial_type(im,"Para\ndescobrir",(37,735,694,247),SANS,105,60)]
    add("hero-discover","Para descobrir",(im,t),art=m)
    im,m=plate("editorial-plates-b.png",3)
    t=[editorial_type(im,"Jazz pelo\nmundo",(55,390,430,225),SERIF_REG,94,48,(0,0,0))]
    add("theme-jazz-mundo","Jazz pelo mundo (conceito)",(im,t),art=m)
    v3.contact(a.out/"conceitos.png",records);v3.contact(a.out/"miniaturas.png",records,True)
    (a.out/"CRÉDITOS.txt").write_text("\n".join([f"{k}: {p['credit']} | {p['license']} | {p['source']} | {p['license_url']} | crop/resize, composição editorial, sem endosso." for k,(_,p) in photos.items()])+ "\nPlacas A/B: ilustrações originais geradas para este piloto; não são artes de álbuns nem de provedores.\n",encoding="utf-8")
    (a.out/"manifest.json").write_text(json.dumps(dict(version=VERSION,scope="visual_pilot_not_production_not_published",entries=entries),ensure_ascii=False,sort_keys=True,indent=2))
    assert len(entries)==13 and len({f["sha256"] for e in entries for f in e["files"]})==26
    print("ARIA_EDITORIAL_V4_COMPLETE concepts=13 assets=26")
if __name__=="__main__":main()
