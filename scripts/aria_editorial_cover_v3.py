#!/usr/bin/env python3
"""Art-directed V3: smaller official signature, full-bleed portraits,
genre-specific editorial illustration, texture, and integrated type."""
import argparse,hashlib,io,json,math,random
from pathlib import Path
import cairosvg
from PIL import Image,ImageDraw,ImageOps,ImageChops,ImageFilter,ImageFont
import aria_editorial_cover_v2 as v2

N=1024;VERSION="aria-editorial-v3"
v2.PHOTOS={
 "ella":dict(filename="Ella Fitzgerald (Gottlieb 02871) b.jpg",sha1="72ffa4337815549a2c31aa88ff26fd6e79044b12",size=282174,dimensions=[709,933],credit="William P. Gottlieb, Library of Congress, November 1946",license="Public domain (PD-Gottlieb)",license_url="https://www.loc.gov/free-to-use/gottlieb-jazz-photos/"),
 "twice":dict(filename="180717 열린음악회 트와이스 02.jpg",sha1="ef5a12bd17d98d82d3b1a705997fd6940ff5c747",size=957194,dimensions=[1038,811],credit="월아조운's (mcjoun.tistory.com), 17 July 2018",license="CC BY 4.0",license_url="https://creativecommons.org/licenses/by/4.0/"),
}
rgb=v2.rgb;mix=v2.mix;letter=v2.letter;sha=v2.hash256
def grain(im,seed,strength=4):
    rng=random.Random(seed)
    noise=Image.new("L",im.size)
    noise.putdata([128+rng.randrange(-strength,strength+1) for _ in range(im.width*im.height)])
    return ImageChops.add(im,noise.convert("RGB"),offset=-128)
def field(w,h,base,lights):
    im=Image.new("RGB",(192,192));values=[]
    for j in range(192):
        y=j/191
        for i in range(192):
            x=i/191;c=rgb(base)
            for col,cx,cy,rad,amount in lights:
                a=amount*math.exp(-((x-cx)**2+(y-cy)**2)/rad)
                c=mix(c,rgb(col),a)
            values.append(c)
    im.putdata(values);return im.resize((w,h),Image.Resampling.BICUBIC)
def fade(im,start,end,base):
    h=im.height;m=Image.new("L",(1,h))
    m.putdata([round(255*max(0,min(1,(y-start)/(end-start)))**1.8) for y in range(h)])
    return Image.composite(Image.new("RGB",im.size,base),im,m.resize(im.size))
def mark(im):
    # The official symbol + ria is now an optical signature, ~15% wide.
    width=round(im.width*.15);margin=round(im.width*.044)
    box=(im.width-margin-width,margin,im.width-margin,margin+round(width*.43))
    ink,score=v2.ink_for(im,box)
    f=v2.BRAND/("aria-lockup-black.svg" if ink==(0,0,0) else "aria-lockup-light.svg")
    raw=v2.brand_bytes(f.name);p=Image.open(io.BytesIO(cairosvg.svg2png(bytestring=raw,output_width=width))).convert("RGBA")
    p=p.crop(p.getbbox());p=p.resize((width,round(width*p.height/p.width)),Image.Resampling.LANCZOS)
    x=im.width-margin-width;y=margin;bounds=(x,y,x+width,y+p.height)
    c=min(v2.contrast(ink,k) for k in im.crop(bounds).getdata())
    assert c>=4.5,("brand",c)
    im.paste(p,(x,y),p)
    return dict(svg=str(f),sha256=sha(raw),bounds=bounds,contrast=round(c,3),width_fraction=round(width/im.width,4),**v2.brand_proof(f.name,raw))
def artist(key,photo,color):
    h=294;im=Image.new("RGB",(N,N),color)
    # Real photo fills the lower editorial field, no black letterbox.
    crop=ImageOps.fit(photo,(N,N-h),Image.Resampling.LANCZOS,centering=(.5,.16 if key=="twice" else .23))
    im.paste(crop,(0,h))
    return im,[letter(im,"Essenciais",(47,122,930,139),108,65,True)]
def station(title,palette):
    base,lights=palette
    im=field(N,N,base,lights)
    # Optical gradient rather than opaque color block; no added graphics.
    im=grain(im,77,2)
    return im,[letter(im,title,(49,740,928,230),114)]
def vocal_jazz():
    im=field(N,N,"#173C44",[("#276C76",.12,.20,.65,.8),("#3A394D",.97,.77,.45,.5)])
    d=ImageDraw.Draw(im)
    # A paper-cut, vintage microphone and sound field, rendered as a
    # mid-century editorial illustration instead of abstract stock shapes.
    d.ellipse((166,139,846,819),fill="#D6A34E")
    d.ellipse((198,168,814,786),fill="#E6BC62")
    for i in range(5):
        r=230+i*44;box=(505-r,460-r,505+r,460+r)
        d.arc(box,204,328,fill=("#B46A45" if i%2 else "#88482E"),width=6)
    # Offset echo silhouette, subtle dimensional ink shadow.
    d.rounded_rectangle((331,218,706,640),radius=177,fill="#AE5C3B")
    d.rounded_rectangle((300,186,675,608),radius=177,fill="#263D42")
    d.rounded_rectangle((320,203,655,590),radius=159,fill="#F5E2B6")
    for i in range(11):
        yy=255+i*24;inset=max(0,46-abs(5-i)*-9)
        d.rounded_rectangle((355+inset//2,yy,620-inset//2,yy+12),radius=6,fill="#31505A")
    d.arc((270,306,710,748),0,180,fill="#263D42",width=35)
    d.rounded_rectangle((479,715,505,840),radius=10,fill="#263D42")
    d.rounded_rectangle((393,826,590,849),radius=12,fill="#263D42")
    # Little halftone dots on the sound field, sparse rather than grid noise.
    for j in range(9):
        for i in range(8):
            x=132+i*18;y=555+j*18;r=max(1,5-(i+j)//4)
            if (x-160)**2+(y-615)**2<110**2:d.ellipse((x-r,y-r,x+r,y+r),fill="#D8AD65")
    im=grain(fade(im,612,804,"#173C44"),192,3)
    return im,[letter(im,"Vocal jazz",(47,764,930,199),112)]
def metal():
    im=field(N,N,"#181C25",[("#51444E",.34,.42,.25,.85),("#213B48",.84,.12,.45,.6)])
    d=ImageDraw.Draw(im)
    # Interlocking, angular rhythmic labyrinth: unequal intervals, metallic
    # duotone, instrument-inspired engraved detail. No arrow stack.
    cx,cy=528,445
    for j in range(22,0,-1):
        r=43+j*17;phase=j*.12
        points=[]
        for k in range(12):
            a=k*math.pi/6+phase
            rr=r*(1 if k%2==0 else .77)
            points.append((cx+rr*math.cos(a),cy+rr*.87*math.sin(a)))
        col=mix(rgb("#B3825F"),rgb("#516E7A"),j/22)
        d.line(points+[points[0]],fill=col,width=6 if j%4==0 else 2,joint="curve")
    for i in range(9):
        a=i*math.pi*2/9+.4;rr=405
        p1=(cx+70*math.cos(a),cy+70*math.sin(a))
        p2=(cx+rr*math.cos(a),cy+rr*.87*math.sin(a))
        d.line([p1,p2],fill="#94745F",width=2)
        d.ellipse((p2[0]-5,p2[1]-5,p2[0]+5,p2[1]+5),fill="#F1CA8D")
    d.polygon([(528,325),(607,418),(569,542),(462,522),(443,418)],fill="#222C34",outline="#E3B37D",width=5)
    d.line([(528,325),(569,542),(443,418),(607,418),(462,522),(528,325)],fill="#D1A16D",width=2)
    im=grain(fade(im,580,823,"#151B25"),764,3)
    return im,[letter(im,"Progressive\nMetal",(47,726,930,243),101)]
def star(d,x,y,r,n,color,inner=.31,tilt=0):
    pts=[]
    for k in range(2*n):
        a=k*math.pi/n+tilt;v=r if k%2==0 else r*inner
        pts.append((x+v*math.cos(a),y+v*math.sin(a)))
    d.polygon(pts,fill=color)
def kpop():
    im=field(N,N,"#48266B",[("#BF4B85",.27,.3,.33,.92),("#7F55D4",.75,.42,.22,.8),("#1E2859",.99,.9,.45,.75)])
    d=ImageDraw.Draw(im)
    # Youthful fashion-editorial cutouts, not generic overlapping circles.
    d.rounded_rectangle((109,202,734,662),radius=61,fill="#211C56")
    d.polygon([(65,375),(879,156),(920,362),(106,586)],fill="#F58D96")
    d.polygon([(143,511),(736,307),(930,491),(350,718)],fill="#EBCB65")
    star(d,512,413,284,5,"#EF526E",.36,-math.pi/2)
    star(d,526,417,235,5,"#F1DBE9",.35,-math.pi/2)
    star(d,526,417,166,5,"#8250B3",.35,-math.pi/2)
    for x,y,r in [(194,234,47),(832,614,53),(786,239,35)]:
        star(d,x,y,r,4,"#FBF1E9",.20,0)
    im=grain(fade(im,627,826,"#382458"),474,3)
    return im,[letter(im,"K-pop",(47,773,928,193),121)]
def print_type(im,text,rect,max_size,ink,stroke_color=None,offset=(0,0)):
    # Large sculptural numerals act as the title themselves; no repeated footer.
    x,y,w,h=rect;d=ImageDraw.Draw(im)
    for size in range(max_size,100,-4):
        f=v2.font(text,size);bb=d.textbbox((0,0),text,font=f)
        tw,th=bb[2]-bb[0],bb[3]-bb[1]
        if tw<=w and th<=h:break
    pos=(x+(w-tw)//2-bb[0],y+(h-th)//2-bb[1]);bounds=(pos[0]+bb[0],pos[1]+bb[1],pos[0]+bb[2],pos[1]+bb[3])
    color=rgb(ink) if isinstance(ink,str) else ink
    score=min(v2.contrast(color,p) for p in im.crop(bounds).getdata());assert score>=4.5,(text,score)
    if stroke_color is not None:d.text((pos[0]+offset[0],pos[1]+offset[1]),text,font=f,fill=stroke_color)
    d.text(pos,text,font=f,fill=ink)
    return dict(text=text,bounds=bounds,size=size,role="display_art_typography",contrast=round(score,3))
def period90():
    im=Image.new("RGB",(N,N),"#E9D8B6");d=ImageDraw.Draw(im)
    for i in range(14):
        x=-140+i*95
        d.line([(x,190),(x+380,605),(x+100,914)],fill="#CB9E80",width=2)
    d.polygon([(0,430),(350,302),(1024,530),(1024,1024),(0,1024)],fill="#214D55")
    d.polygon([(0,720),(598,423),(1024,670),(1024,1024),(0,1024)],fill="#AF4055")
    d.polygon([(0,812),(1024,704),(1024,1024),(0,1024)],fill="#1F5661")
    d.rounded_rectangle((82,237,942,773),radius=22,fill="#F0DFBD")
    # Offset ink layers: a designed retro print, not a label on a dark band.
    im=grain(im,90,4)
    tag=letter(im,"ANOS",(86,69,500,130),82,50,True)
    title=print_type(im,"90",(100,256,824,496),520,"#253E43","#DA785C",(16,18))
    return im,[tag,title]
def period2010():
    base=field(N,N,"#202040",[("#3F4A89",.32,.20,.38,.85),("#692B78",.85,.78,.45,.75)])
    im=base.copy()
    d=ImageDraw.Draw(im)
    # Fine repeated ellipses and bright edge marks reference the digital decade.
    for i in range(18):
        r=172+i*19;col=mix(rgb("#6A71D2"),rgb("#4CD3C4"),i/18)
        d.arc((512-r,507-r,512+r,507+r),20+i*2,300-i*2,fill=col,width=3)
    # Keep the top signature and small date label free of the illuminated
    # linework, with a gradual transition rather than a solid header strip.
    mask=Image.new("L",(1,N))
    mask.putdata([round(255*max(0,min(1,(y-216)/96))**1.6) for y in range(N)])
    im=Image.composite(im,base,mask.resize((N,N)))
    ImageDraw.Draw(im).rounded_rectangle((65,330,959,700),radius=18,fill="#20234B")
    im=grain(im,2010,3)
    tag=letter(im,"ANOS",(82,70,540,130),82)
    title=print_type(im,"2010",(81,339,862,326),300,"#F3DEEC","#9A69C9",(9,9))
    return im,[tag,title]
def theme():
    # Quiet limited-palette screenprint, atmospheric but not an emoji sunset.
    im=Image.new("RGB",(N,N),"#EDE5D1")
    paper=field(824,690,"#223855",[("#4C746F",.2,.1,.55,.70),("#9A665D",.8,.44,.23,.65)])
    d=ImageDraw.Draw(paper)
    d.ellipse((487,74,640,227),fill="#E0B878")
    for i,col in enumerate(["#697E78","#405B61","#2F4955","#223B4C"]):
        y=325+i*75;pts=[(x,y+int(24*math.sin(x/(58+i*16)+i))+int(9*math.sin(x/28+i))) for x in range(0,825,8)]
        d.polygon(pts+[(824,690),(0,690)],fill=col)
    # Window-light accents add depth and a restrained nocturnal atmosphere.
    for i in range(18):
        x=120+i*32;y=480+round(12*math.sin(i*.6));d.line((x,y,x+9,y-2),fill="#D7A66D",width=2)
    paper=grain(paper,41,5);im.paste(paper,(100,131))
    return im,[letter(im,"Jazz à noite",(102,832,820,132),93,48,False)]
def hero():
    w,h=768,1024
    im=field(w,h,"#1D2140",[("#7B3EB0",.7,.33,.32,.85),("#D18170",.12,.45,.38,.74),("#445B80",.85,.8,.28,.7)])
    d=ImageDraw.Draw(im)
    # An asymmetric opening made of overlapping, color-rich translucent
    # ribbon silhouettes, not repeated chevrons.
    for i,c in enumerate(["#A2579A","#E08D8A","#E0B783","#5E88AC","#7369B0"]):
        x=-75+i*110;points=[]
        for j in range(94):
            t=j/93;xx=x+290*math.sin(t*math.pi*.88);yy=145+t*623
            points.append((xx,yy))
        for j in range(93,-1,-1):
            t=j/93;xx=x+99+310*math.sin(t*math.pi*.88);yy=145+t*623
            points.append((xx,yy))
        d.polygon(points,fill=c)
    im=grain(fade(im,588,826,"#20203D"),133,3)
    return im,[letter(im,"Para\ndescobrir",(36,734,w-72,240),98)]
def export(out,case,im,text,photo):
    logo=mark(im);rec=dict(id=case,family=case.split("-")[0],size=list(im.size),text=text,mark=logo,photo=photo,files=[])
    for scale in (1,.5):
        size=tuple(round(x*scale) for x in im.size);thumb=im.resize(size,Image.Resampling.LANCZOS)
        def encode():
            buf=io.BytesIO();thumb.save(buf,format="WEBP",quality=88,method=6,exact=True);return buf.getvalue()
        raw=encode();assert raw==encode() and len(raw)<750000
        with Image.open(io.BytesIO(raw)) as check:assert check.size==size and check.format=="WEBP"
        path=f"{case}-{size[0]}x{size[1]}.webp";(out/path).write_bytes(raw)
        rec["files"].append(dict(path=path,sha256=sha(raw),size=list(size),bytes=len(raw)))
    print("ARIA_EDITORIAL_V3",case,json.dumps(dict(mark=logo["width_fraction"],logo_contrast=logo["contrast"],text=[t.get("contrast","display") for t in text],bytes=sum(x["bytes"] for x in rec["files"]))))
    return rec
def contact(out,records,small=False):
    size=155 if small else 276;gap=21;pad=35;cols=3
    # Square cards occupy compact rows; the vertical hero has only its own
    # extra height, not a large empty gap on every earlier row.
    rows=[records[i:i+cols] for i in range(0,len(records),cols)]
    row_heights=[max(round(size*im.height/im.width) for _,_,im in row)+69 for row in rows]
    sheet=Image.new("RGB",(2*pad+3*size+2*gap,2*pad+sum(row_heights)),"#090909");d=ImageDraw.Draw(sheet);y=pad
    for row,height in zip(rows,row_heights):
        for i,(title,sub,im) in enumerate(row):
            x=pad+i*(size+gap);h=round(size*im.height/im.width);thumb=im.resize((size,h),Image.Resampling.LANCZOS)
            mask=Image.new("L",thumb.size);ImageDraw.Draw(mask).rounded_rectangle((0,0,size-1,h-1),radius=round(size*.06),fill=255)
            sheet.paste(thumb,(x,y),mask)
            for txt,offset,color in [(title,7,"#FFFFFF"),(sub,29,"#B2B2B7")]:
                f=v2.font(txt,15 if small else 20,False)
                while d.textlength(txt,font=f)>size and f.size>10:f=v2.font(txt,f.size-1,False)
                d.text((x,y+h+offset),txt,font=f,fill=color)
        y+=height
    sheet.save(out,format="PNG",optimize=True)
def main():
    ap=argparse.ArgumentParser();ap.add_argument("--out",type=Path,required=True);a=ap.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    photos={k:v2.image_photo(k) for k in v2.PHOTOS};records=[];entries=[]
    def add(case,title,result,photo=None):
        im,text=result;e=export(a.out,case,im,text,photo);entries.append(e);records.append((title,"Aria",im))
    add("artist-ella","Ella Fitzgerald: essenciais",artist("ella",photos["ella"][0],"#B4CFCD"),photos["ella"][1])
    add("artist-twice","TWICE: essenciais",artist("twice",photos["twice"][0],"#DFA7BF"),photos["twice"][1])
    add("station-jazz","Estação de jazz",station("Jazz",("#00404E",[("#1295AB",.25,.17,.59,.93),("#077991",.87,.66,.45,.6)])))
    add("station-metal","Estação de metal",station("Metal",("#311B2B",[("#B24C5E",.26,.19,.54,.86),("#5A2E52",.88,.78,.45,.6)])))
    add("station-kpop","Estação de K-pop",station("K-pop",("#3D2864",[("#9168D4",.16,.11,.52,.8),("#BD619D",.8,.25,.28,.5)])))
    add("genre-vocal-jazz","Vocal jazz: essenciais",vocal_jazz())
    add("genre-progressive-metal","Progressive Metal: essenciais",metal())
    add("genre-kpop","K-pop: essenciais",kpop())
    add("period-1990","Anos 90",period90())
    add("period-2010","Anos 2010",period2010())
    add("theme-jazz-noite","Jazz à noite",theme())
    add("hero-discover","Para descobrir",hero())
    contact(a.out/"conceitos.png",records);contact(a.out/"miniaturas.png",records,True)
    (a.out/"CRÉDITOS.txt").write_text("\n".join([f"{k}: {p['credit']} | {p['license']} | {p['source']} | {p['license_url']} | crop/resize, composição editorial, sem endosso." for k,(_,p) in photos.items()]),encoding="utf-8")
    (a.out/"manifest.json").write_text(json.dumps(dict(version=VERSION,scope="visual_pilot_not_production_not_published",entries=entries),ensure_ascii=False,sort_keys=True,indent=2))
    assert len(entries)==12 and len({f["sha256"] for e in entries for f in e["files"]})==24
    print("ARIA_EDITORIAL_V3_COMPLETE concepts=12 assets=24")
if __name__=="__main__":main()
