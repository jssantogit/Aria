"""Aria original editorial cover concepts. Offline geometry only.
Not a production cover release; no provider assets, photos, logos or audio.
"""
import argparse,hashlib,io,json,math,random,platform
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont,ImageFilter,ImageColor,ImageOps,features,__version__ as PIL_VERSION
from fontTools.ttLib import TTFont
VERSION="aria-editorial-cover-concept-v1"
N=1024;SAFE=80;ACCENT="#FFB747";NEUTRAL="#0D0D0F"
FONT=Path("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf")
REGULAR=Path("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")
CJK=Path("/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc")
CASES=[
 dict(id="ess-artist-twice",family="artist",title="TWICE",caption="ESSENCIAIS DE ARTISTA",locale="pt-BR",palette=["#E9A0AB","#694D96"]),
 dict(id="ess-genre-progressive-metal",family="genre",title="Progressive Metal",caption="ESSENCIAIS DE GÊNERO",locale="pt-BR",palette=["#DE874B","#5C7895"]),
 dict(id="playlist-noites-jazz",family="theme",title="Noites de jazz",caption="PLAYLIST",locale="pt-BR",palette=["#70B6AA","#B48C5D"]),
 dict(id="discover",family="discover",title="Para descobrir",caption="DESCOBERTAS",locale="pt-BR",palette=["#9E8EE8","#CA7FBD"]),
 dict(id="station-kpop",family="station",title="Estação K-pop",caption="ESTAÇÕES ARIA",locale="pt-BR",palette=["#E27CB8","#70A1EC"]),
 dict(id="temporal-2010",family="temporal",title="Anos 2010",caption="RETROSPECTIVA",locale="pt-BR",palette=["#C2A365","#627BBC"]),
 dict(id="long-control",family="theme",title="Música para explorar novos horizontes",caption="PLAYLIST",locale="pt-BR",palette=["#A9A1CA","#4A938C"]),
 dict(id="korean-control",family="genre",title="한국의 팝",caption="ESSENCIAIS",locale="ko-KR",palette=["#D4AB6A","#5C98AC"]),
]
def sha(b):return hashlib.sha256(b).hexdigest()
def seed(case):return int(sha((VERSION+"\x1f"+case["id"]).encode())[:16],16)
def rgb(c):return ImageColor.getrgb(c)
def mix(a,b,f):return tuple(round(x*(1-f)+y*f) for x,y in zip(a,b))
def palette(case):return list(map(rgb,case["palette"]))
def font_ref(text,locale,bold=True):
    path=FONT if bold else REGULAR;idx=0
    if locale=="ko-KR" and any(ord(ch)>0x3000 for ch in text):
        path=CJK
        # Choose the real Korean face, not a guessed TTC order.
        for i in range(10):
            try:f=ImageFont.truetype(str(path),20,index=i)
            except OSError:break
            if "KR" in f.getname()[0]:idx=i;break
        else:raise AssertionError("Korean font face absent")
        assert "KR" in ImageFont.truetype(str(path),20,index=idx).getname()[0]
    with TTFont(path,fontNumber=idx if path.suffix==".ttc" else -1) as tf:
        cmap=tf.getBestCmap()
        assert all(ch.isspace() or ord(ch) in cmap for ch in text),("missing glyph",locale,text)
    return path,idx
def font(text,locale,size,bold=True):
    p,i=font_ref(text,locale,bold)
    return ImageFont.truetype(str(p),size,index=i)
def background(case):
    a,b=palette(case);rr=random.Random(seed(case));base=rgb(NEUTRAL);im=Image.new("RGB",(256,256));px=[]
    for j in range(256):
        y=j/255
        for i in range(256):
            x=i/255
            d=math.exp(-3.1*((x-.65)**2+(y-.38)**2))
            e=math.exp(-5.4*((x-.20)**2+(y-.13)**2))
            f=max(0,min(.8,.34*d+.10*e))
            c=mix(base,mix(a,b,min(1,max(0,.65*x+.15*y))),f)
            grain=rr.randint(-3,3)
            px.append(tuple(max(0,min(255,k+grain)) for k in c))
    im.putdata(px);return im.resize((N,N),Image.Resampling.BICUBIC)
def motif(case):
    a,b=palette(case);layer=Image.new("RGBA",(N,N));d=ImageDraw.Draw(layer);rr=random.Random(seed(case));kind=case["family"]
    def line(points,color,width=3,alpha=200):d.line(points,fill=(*color,alpha),width=width,joint="curve")
    if kind=="artist":
        # Crossed orbit arcs are an abstract career trace, not an artist likeness.
        for j in range(16):
            pts=[]
            r=105+j*20;tilt=-.36+j*.035
            for i in range(142):
                t=.16+i*math.pi*1.88/141
                x=r*math.cos(t);y=.68*r*math.sin(t)
                pts.append((555+x*math.cos(tilt)-y*math.sin(tilt),444+x*math.sin(tilt)+y*math.cos(tilt)))
            line(pts,mix(a,b,j/15),max(2,5-j//6),198)
        d.ellipse((528,417,582,471),fill=(*a,235))
    elif kind=="genre":
        for j in range(19):
            x=116+j*40;h=170+int(210*(.5+.5*math.sin(j*.72+rr.random()*.3)))
            y=490-h//2
            poly=[(x,y+70),(x+20,y),(x+37,y+h-55),(x+17,y+h)]
            d.polygon(poly,fill=(*mix(a,b,j/18),175))
            line([poly[0],poly[1],poly[2]],mix(a,(246,246,240),.28),2,230)
        for i in range(3):
            line([(100,650+i*22),(900,450+i*22)],mix(a,b,.45),2,95)
    elif kind=="theme":
        for j in range(13):
            pts=[]
            for i in range(131):
                x=80+i*864/130;y=330+j*34+45*math.sin(x/180+j*.32)+13*math.sin(x/93+j*.25)
                pts.append((x,y))
            line(pts,mix(a,b,j/12),4,155)
        d.ellipse((625,220,830,425),outline=(*a,185),width=4)
    elif kind=="discover":
        c=(517,460)
        for j in range(25):
            angle=-2.8+j*.23
            endpoint=(c[0]+380*math.cos(angle),c[1]+330*math.sin(angle))
            line([(c[0],c[1]),(c[0]+105*math.cos(angle+.3),c[1]+90*math.sin(angle+.3)),endpoint],mix(a,b,j/24),3,165)
        pts=[(517,300),(665,478),(520,625),(373,477)]
        d.polygon(pts,fill=(*b,65),outline=(*a,245),width=5)
        line([pts[0],pts[2]],a,4,235)
        line([pts[1],pts[3]],a,3,185)
    elif kind=="station":
        cx,cy=525,460
        for j in range(14):
            r=55+j*25;col=mix(a,b,j/13)
            box=(cx-r,cy-r,cx+r,cy+r)
            d.arc(box,18+j*4,326-j*3,fill=(*col,210),width=4)
        d.ellipse((cx-23,cy-23,cx+23,cy+23),fill=(*a,230))
        # Small independent points keep the motif about continuity, not a broadcast icon.
        for i in range(7):
            t=.8+i*.71;x=cx+362*math.cos(t);y=cy+362*math.sin(t)
            d.ellipse((x-5,y-5,x+5,y+5),fill=(*b,200))
    elif kind=="temporal":
        for j in range(13):
            x=142+j*50;y=252+int(90*math.sin(j*.55))
            d.rounded_rectangle((x,y,x+31,y+375),radius=12,fill=(*mix(a,b,j/12),188))
            line([(x+15,y+20),(x+15,y+355)],mix(a,(245,245,240),.32),2,160)
        line([(104,680),(925,680)],b,3,160)
    else:raise ValueError(kind)
    return layer
def art(case):
    bg=background(case).convert("RGBA");mark=motif(case)
    glow=mark.filter(ImageFilter.GaussianBlur(15));bg=Image.alpha_composite(bg,glow)
    return Image.alpha_composite(bg,mark).convert("RGB")
def luminance(c):
    def f(v):
        v=v/255
        return v/12.92 if v<=.04045 else ((v+.055)/1.055)**2.4
    return .2126*f(c[0])+.7152*f(c[1])+.0722*f(c[2])
def text_fit(title,locale,draw):
    words=title.split()
    choices=[title]+[" ".join(words[:k])+"\n"+" ".join(words[k:]) for k in range(1,len(words))]
    for size in range(94,45,-2):
        f=font(title,locale,size)
        for candidate in choices:
            box=draw.multiline_textbbox((0,0),candidate,font=f,spacing=8)
            if box[2]-box[0]<=N-2*SAFE and box[3]-box[1]<=230:return candidate,f,box
    raise AssertionError("unfit title")
def labeled(case,image):
    # A gentle dark gradient, only for the textual presentation variant.
    mask=Image.new("L",(1,N));mask.putdata([int(225*max(0,min(1,(y-560)/235))**1.6) for y in range(N)])
    back=Image.composite(Image.new("RGB",(N,N),(7,7,9)),image,mask.resize((N,N)))
    d=ImageDraw.Draw(back);text,f,b=text_fit(case["title"],case["locale"],d)
    x=SAFE-b[0];y=N-SAFE-b[3]
    bb=d.multiline_textbbox((x,y),text,font=f,spacing=8)
    assert bb[0]>=SAFE and bb[1]>=650 and bb[2]<=N-SAFE and bb[3]<=N-SAFE
    worst=max(luminance(c) for c in back.crop(bb).getdata())
    contrast=(luminance((248,248,249))+.05)/(worst+.05)
    assert contrast>=4.5,(case["id"],contrast,bb)
    d.multiline_text((x,y),text,font=f,fill=(248,248,249),spacing=8)
    d.text((SAFE,SAFE),"ARIA",font=font("ARIA","pt-BR",32),fill=ACCENT)
    d.text((SAFE,SAFE+52),case["caption"],font=font(case["caption"],"pt-BR",24,False),fill="#E8E3DC")
    fp,idx=font_ref(case["title"],case["locale"])
    return back,dict(title_bounds=bb,contrast=round(contrast,3),font=fp.name,font_sha256=sha(fp.read_bytes()),font_index=idx)
def encode(image,size):
    img=image.resize((size,size),Image.Resampling.LANCZOS) if image.size!=(size,size) else image
    buf=io.BytesIO();img.save(buf,format="WEBP",quality=88,method=6,exact=True)
    raw=buf.getvalue()
    with Image.open(io.BytesIO(raw)) as check:
        check.load();assert check.format=="WEBP" and check.size==(size,size) and check.mode=="RGB"
    assert 0<len(raw)<650000
    return raw
def sheet(path,records,thumb=200):
    pad=25;cellw=thumb*2+60;cellh=thumb+86;cols=2
    out=Image.new("RGB",(cols*cellw+pad,math.ceil(len(records)/cols)*cellh+pad),"#090A0C")
    d=ImageDraw.Draw(out)
    for idx,(case,a,b) in enumerate(records):
        x=pad+(idx%cols)*cellw;y=pad+(idx//cols)*cellh
        for k,img in enumerate((a,b)):
            out.paste(img.resize((thumb,thumb),Image.Resampling.LANCZOS),(x+k*(thumb+15),y))
            d.text((x+k*(thumb+15),y+thumb+5),("Arte pura" if k==0 else "Com título"),font=font("Arte pura","pt-BR",16,False),fill="#B1B1B6")
        d.text((x,y+thumb+29),case["family"].upper()+" • "+case["id"],font=font(case["family"],"pt-BR",17),fill="#FFB747")
    out.save(path,format="PNG",optimize=True)
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args()
    a.out.mkdir(parents=True,exist_ok=True);seen=set();records=[];manifest=[]
    for case in CASES:
        base=art(case);assert base.tobytes()==art(case).tobytes(),"non-deterministic artwork"
        titled,proof=labeled(case,base);again,_=labeled(case,art(case))
        assert titled.tobytes()==again.tobytes(),"non-deterministic labeling"
        files=[]
        for variant,img in (("art",base),("title",titled)):
            for size in (1024,512):
                raw=encode(img,size)
                assert raw==encode(img,size),"non-deterministic WebP bytes in same run"
                h=sha(raw);assert h not in seen;seen.add(h)
                name=f'{case["id"]}-{variant}-{size}.webp';(a.out/name).write_bytes(raw)
                files.append(dict(path=name,variant=variant,size=size,bytes=len(raw),sha256=h))
        records.append((case,base,titled))
        manifest.append(dict(case=case,seed=seed(case),template=VERSION,files=files,proof=proof))
        print("ARIA_COVER_CONCEPT",case["id"],json.dumps(dict(contrast=proof["contrast"],files=len(files),bytes=sum(x["bytes"] for x in files))))
    sheet(a.out/"concepts.png",records,250);sheet(a.out/"miniatures.png",records,120)
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="original_art_concept_not_approved_for_production",template_version=VERSION,pillow=PIL_VERSION,python=platform.python_version(),webp=features.version("webp"),freetype=features.version("freetype2"),records=manifest),ensure_ascii=False,sort_keys=True,indent=2))
    assert len(seen)==len(CASES)*4
    print("ARIA_COVER_CONCEPT_RESULT concepts",len(CASES),"assets",len(seen),"render_repeat_verified",True)
if __name__=="__main__":main()
