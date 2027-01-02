#!/usr/bin/env python3
"""Two bounded prototypes: diverse jazz editorial art, and separate taxonomy
category portraits without text/logo. Original plates; licensed photos only."""
import argparse,hashlib,io,json,time,urllib.error,urllib.parse,urllib.request
from datetime import datetime,timezone
from email.utils import parsedate_to_datetime
from pathlib import Path
from PIL import Image,ImageDraw,ImageOps,ImageEnhance
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v3 as v3
import aria_editorial_cover_v5 as v5

ROOT=Path("docs/branding/editorial-diversity-pilot")
v5.FONTS={
 "hand":("ofl/allura/Allura-Regular.ttf","dd197a26fb5d836bedb73aead3c6fc6f4c9ca864","e5f81cefd10af098bb6739e165d30a4a85455629",{}),
 "morning":("ofl/caveat/Caveat[wght].ttf","f84acf2ce2d1b3329b194749530dbaec047e6df6","6e5220c9576d98dfc684e550ddf0d87f68b3edc5",dict(wght=600)),
 "headline":("ofl/archivoblack/ArchivoBlack-Regular.ttf","82d07de3b84ed4428f6a302b70f4b555148dfeb0","8894736938f94c6c7a81f27501f26151c412fcbc",{}),
 "piano":("ofl/inter/Inter[opsz,wght].ttf","047c92f6e2212473dc436020afed689527076d44","21f6aff961064c2e429f570995e446bcdd555422",dict(opsz=28,wght=550)),
 "border":("ofl/barlowcondensed/BarlowCondensed-Bold.ttf","9e480f467d703009e3abfce290b2ec2b7d24e188","2f22ba6ca4dbc12145ae40b14c3368f387cba0e2",{}),
 "cafe":("ofl/dmserifdisplay/DMSerifDisplay-Regular.ttf","bc5ed0cea657f264ea9c2a11a54da62ed619c5da","be384f0ec9b54c6fed236106d3f6dfa029780b1b",{}),
}
def plate(name,i):
    p=ROOT/name
    with Image.open(p) as im:
        w,h=im.size;assert w==h and w%2==0 and w>=1200
        side=w//2;x=i%2*side;y=i//2*side
        return im.convert("RGB").crop((x+1,y+1,x+side-1,y+side-1)).resize((1024,1024),Image.Resampling.LANCZOS),dict(path=str(p),quadrant=i,sha256=v5.sha(p.read_bytes()))
def type_art(im,text,info,rects,start,minsize,inks=(v5.WHITE,v5.BLACK),align="left"):
    # Some static display fonts return fractional FreeType text bounds.
    # Round outward for raster mask dimensions, never truncate glyph ink.
    import math
    for size in range(start,minsize-1,-3):
        f=v5.font(info,size);d=ImageDraw.Draw(im)
        q=d.multiline_textbbox((0,0),text,font=f,spacing=round(size*.05),align=align)
        b=(math.floor(q[0]),math.floor(q[1]),math.ceil(q[2]),math.ceil(q[3]))
        tw,th=b[2]-b[0],b[3]-b[1]
        if tw<=0 or th<=0:continue
        mask=Image.new("L",(tw,th));ImageDraw.Draw(mask).multiline_text((-b[0],-b[1]),text,font=f,fill=255,spacing=round(size*.05),align=align)
        for x,y,w,h in rects:
            if tw>w or th>h:continue
            xx=x+(w-tw)//2 if align=="center" else x;yy=y+h-th
            for ink in inks:
                c=v5.measured(im,mask,xx,yy,ink)
                if c<4.5:continue
                im.paste(Image.new("RGB",mask.size,ink),(xx,yy),mask)
                return dict(text=text,font=info["source"],size=size,bounds=[xx,yy,xx+tw,yy+th],contrast=round(c,3),shadow=False)
    raise AssertionError(("no native contrast placement",text))
def mark(im):
    # Normally upper right. On piano artwork, an intentional left signature
    # is valid only if no upper-right position has real glyph contrast.
    try:return v5.mark(im)
    except AssertionError:
        import cairosvg
        w=round(im.width*.15);x=y=round(im.width*.044)
        for name,ink in [("aria-lockup-light.svg",v5.WHITE),("aria-lockup-black.svg",v5.BLACK)]:
            raw=v2.brand_bytes(name);p=Image.open(io.BytesIO(cairosvg.svg2png(bytestring=raw,output_width=w))).convert("RGBA");p=p.crop(p.getbbox());p=p.resize((w,round(w*p.height/p.width)),Image.Resampling.LANCZOS)
            c=v5.measured(im,p.getchannel("A"),x,y,ink)
            if c>=4.5:im.paste(p,(x,y),p);return dict(svg=name,sha256=v5.sha(raw),bounds=[x,y,x+w,y+p.height],contrast=round(c,3),width_fraction=.15,placement="upper_left_deliberate",shadow=False,**v2.brand_proof(name,raw))
        raise
def vertical(im,text,info):
    for size in range(94,55,-3):
        f=v5.font(info,size);d=ImageDraw.Draw(im);b=d.textbbox((0,0),text,font=f)
        p=Image.new("L",(b[2]-b[0],b[3]-b[1]));ImageDraw.Draw(p).text((-b[0],-b[1]),text,font=f,fill=255)
        p=p.rotate(90,expand=True)
        if p.height>780:continue
        for x in [60,78,95,116]:
            y=(im.height-p.height)//2+36;c=v5.measured(im,p,x,y,v5.WHITE)
            if c>=4.5:
                im.paste(Image.new("RGB",p.size,v5.WHITE),(x,y),p)
                return dict(text=text,size=size,font=info["source"],bounds=[x,y,x+p.width,y+p.height],rotation=90,contrast=round(c,3),shadow=False)
    raise AssertionError("piano vertical typography")
def save(im,out,id):
    files=[]
    for n in (1024,512):
        image=im.resize((n,n),Image.Resampling.LANCZOS);b=io.BytesIO();image.save(b,format="WEBP",quality=90,method=6,exact=True)
        raw=b.getvalue();assert len(raw)<750000
        with Image.open(io.BytesIO(raw)) as q:assert q.size==(n,n) and q.format=="WEBP"
        name=f"{id}-{n}.webp";(out/name).write_bytes(raw);files.append(dict(path=name,bytes=len(raw),sha256=v5.sha(raw),size=[n,n]))
    return files

def read_photo_url(url,ua):
    # Respect publisher throttling. Never change hosts, proxy, or identity.
    for attempt in range(3):
        try:
            with urllib.request.urlopen(urllib.request.Request(url,headers={"User-Agent":ua}),timeout=45) as response:
                assert urllib.parse.urlparse(response.geturl()).hostname=="upload.wikimedia.org"
                return response.read(8*1024**2+1)
        except urllib.error.HTTPError as exc:
            if exc.code not in (429,503) or attempt==2:raise
            retry=exc.headers.get("Retry-After")
            wait=60*(attempt+1)
            if retry:
                try:wait=max(wait,int(retry))
                except ValueError:
                    try:wait=max(wait,(parsedate_to_datetime(retry)-datetime.now(timezone.utc)).total_seconds())
                    except (TypeError,ValueError):pass
            if wait>300:raise
            print("ARIA_PORTRAIT_THROTTLED",exc.code,"wait_seconds",round(wait),flush=True)
            time.sleep(wait)
    raise AssertionError("unreachable photo download")
def fetch_photo(p):
    name=p["filename"].replace(" ","_");h=hashlib.md5(name.encode()).hexdigest()
    ua="AriaCategoryPortraitPilot/1.0 (bounded licensed assets; github.com/jssantogit/Aria)"
    url=f"https://upload.wikimedia.org/wikipedia/commons/{h[0]}/{h[:2]}/{urllib.parse.quote(name)}"
    # For Raph_PH the file page identifies the exact reviewed current crop
    # but does not expose a checksum. Verify the original revision timestamp
    # using Wikimedia imageinfo and compare its reported hash to the bytes.
    # Do not silently substitute any photo or claim independent pinning.
    if p.get("sha1") is None:
        api="https://commons.wikimedia.org/w/api.php?"+urllib.parse.urlencode(dict(action="query",format="json",prop="imageinfo",iiprop="sha1|size|timestamp|url",titles="File:"+name))
        try:
            with urllib.request.urlopen(urllib.request.Request(api,headers={"User-Agent":ua}),timeout=30) as response:
                j=json.load(response)
            info=next(iter(j["query"]["pages"].values()))["imageinfo"][0]
            assert info["timestamp"].startswith(p["timestamp"]) and [info["width"],info["height"]]==p["dimensions"] and info["size"]<8*1024**2
            reported=info["sha1"];p=dict(p,sha1=reported if len(reported)==40 else format(int(reported,36),"040x"),size=info["size"],hash_origin="Wikimedia revision metadata")
        except (OSError,KeyError,ValueError):
            # The reviewed public file remains explicitly identified by
            # its original URL and dimensions; record observed hash only.
            p=dict(p,hash_origin="observed_current_reviewed_file")
    raw=read_photo_url(url,ua)
    assert 0<len(raw)<=8*1024**2 and (p.get("size") is None or len(raw)==p["size"]) and (p.get("sha1") is None or hashlib.sha1(raw).hexdigest()==p["sha1"])
    with Image.open(io.BytesIO(raw)) as im:
        assert im.format=="JPEG" and list(im.size)==p["dimensions"]
        return ImageOps.exif_transpose(im).convert("RGB"),dict(p,sha256=v5.sha(raw),observed_sha1=hashlib.sha1(raw).hexdigest(),source="https://commons.wikimedia.org/wiki/File:"+urllib.parse.quote(name),download=url,changes="crop, grayscale and duotone color mapping; editorial category reference, no endorsement")
def categories(out):
    # Canonical AriA tags from CanonicalGenreTaxonomy / top-level Explore.
    # Pilot references only: not a proof of signed per-genre artist membership.
    photos=[
      ("jazz","Jazz","genre","Coleman Hawkins",dict(filename="Coleman Hawkins (Gottlieb 03991).jpg",sha1="f7f45343818fa6057bf73b3062c67aba130135c8",size=154374,dimensions=[912,960],credit="William P. Gottlieb, Library of Congress, 1946",license="Public domain (PD-Gottlieb)",license_url="https://www.loc.gov/free-to-use/gottlieb-jazz-photos/"),("#082D3C","#15A3BE","#9CF0E9"),(.55,.27)),
      ("metal","Metal","genre","Metallica",dict(filename="MetallicaO2241017-67 (37955260666).jpg",timestamp="2017-11-15T08:01",sha1="76d394a2a9e7a36ebeb5e2a23f62be212f9485af",hash_origin="observed reviewed file in CI 52217721288",dimensions=[2636,1827],credit="Raph_PH, 24 October 2017",license="CC BY 2.0",license_url="https://creativecommons.org/licenses/by/2.0/"),("#1C1019","#B72E3E","#FF8E7C"),(.50,.38)),
      ("k-pop","K-pop","genre","TWICE",dict(v2.PHOTOS["twice"]),("#30214E","#A85DAD","#FFD3E5"),(.50,.17)),
      ("vocal jazz","Vocal Jazz","subgenre","Ella Fitzgerald",dict(v2.PHOTOS["ella"]),("#143A59","#488CB9","#BCDFF0"),(.5,.22)),
      ("progressive metal","Progressive Metal","subgenre","Caligula's Horse",dict(filename="Caligula's Horse @ Euroblast Festival 2018-10-05 050.jpg",sha1="22a82010276bca7937f417e60c2a2befaf703da4",size=5958851,dimensions=[4741,3161],credit="Grywnn / Heiner Bach, Euroblast 2018",license="CC BY-SA 4.0",license_url="https://creativecommons.org/licenses/by-sa/4.0/"),("#22141D","#9B484F","#F0AB83"),(.62,.34)),
    ]
    out.mkdir();entries=[];cards=[]
    for tag,title,kind,artist,p,palette,anchor in photos:
        if entries:time.sleep(3)
        source,credit=fetch_photo(p)
        portrait=ImageOps.fit(source,(1024,1024),Image.Resampling.LANCZOS,centering=anchor)
        gray=ImageOps.autocontrast(ImageOps.grayscale(portrait),cutoff=1)
        im=ImageOps.colorize(gray,black=palette[0],mid=palette[1],white=palette[2])
        id=tag.replace(" ","-");files=save(im,out,id)
        entries.append(dict(tag=tag,title=title,kind=kind,artist=artist,source=credit,palette=palette,anchor=anchor,
           type="aria_taxonomy_portrait_pilot",text=False,logo=False,files=files,membership="representative concept; verify signed taxonomy artist association before deployment"))
        cards.append((title,kind,im))
        print("ARIA_CATEGORY_PORTRAIT",tag,artist,credit["observed_sha1"])
    # Search row: title outside image; the square master works in actual result rows.
    w=720;row=135;pad=32;img=Image.new("RGB",(w,pad*2+row*len(cards)),"#000000");d=ImageDraw.Draw(img)
    for i,(title,kind,art) in enumerate(cards):
        y=pad+i*row;p=art.resize((104,104),Image.Resampling.LANCZOS);m=Image.new("L",p.size);ImageDraw.Draw(m).rounded_rectangle((0,0,103,103),radius=13,fill=255);img.paste(p,(pad,y),m)
        d.text((pad+130,y+14),title,font=v2.font(title,31,False),fill="#F5F5F5")
        subtitle="Categoria" if kind=="genre" else "Subgênero (prévia)"
        d.text((pad+130,y+57),subtitle,font=v2.font(subtitle,22,False),fill="#99999D")
        d.line((pad,y+120,w-pad,y+120),fill="#343438",width=1)
    img.save(out/"busca-categorias.png",optimize=True)
    v3.contact(out/"grade-categorias.png",[(t,"Categoria" if k=="genre" else "Subgênero",im) for t,k,im in cards])
    (out/"manifest.json").write_text(json.dumps(dict(scope="not_published_taxonomy_portrait_pilot",entries=entries),ensure_ascii=False,indent=2))
    (out/"CRÉDITOS.txt").write_text("\n".join(f"{e['tag']}: {e['source']['credit']} | {e['source']['license']} (derived portrait same license for SA source) | {e['source']['source']} | {e['source']['license_url']} | {e['source']['changes']}" for e in entries),encoding="utf-8")
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    fonts=v5.load_fonts(a.out);entries=[];cards=[]
    def compose(id,title,im,master,text,layout):
        logo=mark(im);files=save(im,a.out,id)
        entries.append(dict(id=id,title=title,art=master,layout=layout,text=text,logo=logo,files=files))
        cards.append((title,"Aria",im));print("ARIA_JAZZ_EDITORIAL",id,layout,json.dumps(dict(text=len(text),logo=logo["contrast"])))
    im,m=plate("jazz-plates-a.png",0)
    t=[type_art(im,"Jazz\ntranquilo",fonts["hand"],[(563,206,420,338),(566,305,420,290),(580,374,403,245)],155,100,(v5.BLACK,))]
    compose("jazz-tranquilo","Jazz tranquilo",im,m,t,"handwritten-right-photo-inset")
    im,m=plate("jazz-plates-a.png",1)
    compose("jazz-improviso","Jazz em movimento",im,m,[],"pure-ink-art-no-title")
    im,m=plate("jazz-plates-a.png",2)
    t=[type_art(im,"Jazz ao\namanhecer",fonts["morning"],[(45,45,660,308),(45,80,620,230),(68,112,580,214)],148,78,(v5.BLACK,))]
    compose("jazz-amanhecer","Jazz ao amanhecer",im,m,t,"handwritten-upper-left")
    im,m=plate("jazz-plates-a.png",3)
    t=[vertical(im,"PIANO NO JAZZ",fonts["piano"])]
    compose("piano-jazz","Piano no jazz",im,m,t,"rotated-side-title-monochrome-photo")
    im,m=plate("jazz-plates-b.png",0)
    t=[type_art(im,"JAZZ",fonts["headline"],[(78,286,910,330),(108,330,840,282),(132,375,800,253)],340,170,(v5.WHITE,),"center"),
       type_art(im,"atual",fonts["headline"],[(555,815,420,137),(445,866,520,100),(590,860,380,110)],111,72,(v5.BLACK,),"center")]
    compose("jazz-atual","Jazz atual",im,m,t,"oversize-type-as-art")
    im,m=plate("jazz-plates-b.png",1)
    t=[type_art(im,"JAZZ",fonts["border"],[(43,70,545,160),(46,95,500,125)],130,86,(v5.BLACK,)),
       type_art(im,"SEM FRONTEIRAS",fonts["border"],[(45,340,910,140),(42,388,870,116),(42,405,840,110)],115,65,(v5.WHITE,))]
    compose("jazz-fronteiras","Jazz sem fronteiras",im,m,t,"distributed-type-torn-paper")
    im,m=plate("jazz-plates-b.png",2)
    t=[type_art(im,"JAZZ CAFÉ",fonts["cafe"],[(126,708,772,145),(110,756,804,122),(110,810,804,114)],87,65,(v5.BLACK,),"center")]
    compose("jazz-cafe","Jazz café",im,m,t,"small-centered-serif-caption")
    im,m=plate("jazz-plates-b.png",3)
    compose("jazz-instrumental","Jazz instrumental",im,m,[],"pure-paint-art-no-title")
    v3.contact(a.out/"jazz-conceitos.png",cards);v3.contact(a.out/"jazz-miniaturas.png",cards,True)
    (a.out/"jazz-manifest.json").write_text(json.dumps(dict(scope="original_visual_diversity_concepts_not_published_not_runtime_playlists",entries=entries,fonts={k:{x:v for x,v in f.items() if x!="path"} for k,f in fonts.items()}),ensure_ascii=False,indent=2))
    categories(a.out/"categorias")
    assert len(entries)==8 and sum(not e["text"] for e in entries)==2
    print("ARIA_EDITORIAL_DIVERSITY_COMPLETE jazz_concepts=8 no_text=2 category_portraits=5")
if __name__=="__main__":main()
