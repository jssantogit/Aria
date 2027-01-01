#!/usr/bin/env python3
"""Bounded original artwork renderer for candidate semantic recipes.
No mass rasterization, artist likenesses, provider artwork or production writes.
"""
import argparse, collections, hashlib, io, json, random, textwrap, tempfile
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
import aria_editorial_cover_v3 as v3
import aria_editorial_cover_v5 as v5
from aria_authorial_composition import archive, unpack_bank, route_rows, ROOT
from aria_authorial_artwork_bindings import bind, PINS
from aria_index_paged_catalog import enc, sha
from aria_source_index import require

RENDER="aria-native-artwork-render-v1"
BINDINGS=(53190813866,"d8deb0340259196d0f1631785debdafbaa3b9bda",18422346124,"49b9c62314fe9b2e603a39f293f39e44e7e05a93c2bf3c8f63e49a9c1cbe758d")
ROLES=("genre_panorama","genre_discovery","genre_year","genre_decade","genre_station")
PALETTES=[
    ("#142D38","#63C7C4","#E7B259","#D5E4CB"),
    ("#312037","#C47296","#F0AC75","#CFA6D2"),
    ("#283627","#C7D65C","#EE855E","#CCE1BA"),
    ("#222647","#7C91EB","#EAC9AC","#B7A1D8"),
    ("#402B23","#E5A75C","#C35F4A","#F0DAA8"),
    ("#203738","#B5DDD0","#E97D73","#E9D3A2"),
]

def palette(r):
    return PALETTES[int(sha(r["genre_segment"].encode())[:8],16)%len(PALETTES)]

def variant(r):
    return int(r["seed"][8:16],16)%3

def font_pack(out):
    fonts={}
    with archive(PINS["visual-v6"],20*1024*1024) as z:
        manifest=json.loads(z.read("manifest.json"))
        for key in ("discover","metal","period","night"):
            info=dict(manifest["fonts"][key]);name="font-licenses/"+key+".ttf"
            raw=z.read(name);require(sha(raw)==info["font_sha256"],"font pin")
            path=out/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(raw)
            license_name="font-licenses/"+key+"-OFL.txt"
            (out/license_name).write_bytes(z.read(license_name))
            fonts[key]=dict(info,path=path)
    return fonts

def composition(r):
    base,a,b,c=palette(r);v=variant(r)
    rng=random.Random(int(r["seed"][:16],16));role=r["role"]
    if role=="genre_station":
        coords=[(.12,.18),(.82,.24),(.48,.13)][v]
        im=v3.field(1024,1024,base,[(a,*coords,.18,.50),(b,.72,.73,.24,.22)])
        return v3.grain(im,int(r["seed"][:8],16),1)
    im=Image.new("RGB",(1024,1024),base);d=ImageDraw.Draw(im)
    # Native negative space above for mark and below for expressive typography.
    if role=="genre_panorama":
        if v==0:
            # Layered printed radial record arcs and off-register accents.
            for k in range(10):
                rad=62+k*28;box=(414-rad,325-rad,414+rad,325+rad)
                d.arc(box,18+8*k,290-4*k,fill=(a,c,b)[k%3],width=14)
            d.ellipse((360,271,468,379),fill=b)
        elif v==1:
            # A deliberately asymmetrical paper-cut composition.
            for i in range(7):
                x=50+i*113;y=230+rng.randint(-64,64)
                d.polygon([(x,y),(x+108,y-65),(x+76,y+280),(x-22,y+235)],fill=(a,b,c)[i%3])
        else:
            # Etched signal field: alternating angular strokes, not a stock photo.
            for i in range(9):
                x=74+i*95;h=rng.randint(100,265)
                d.line([(x,475),(x+42,475-h),(x+84,475)],fill=(a,b,c)[i%3],width=17,joint="curve")
    elif role=="genre_discovery":
        if v==0:
            for k in range(6):
                x=100+k*110
                d.arc((x,125,x+325,560),205,350,fill=(a,b,c)[k%3],width=26)
        elif v==1:
            for i in range(7):
                x=84+i*118;y=210+rng.randint(-70,70)
                d.polygon([(x,y),(x+96,y+45),(x+48,y+206),(x-45,y+160)],fill=(c,a,b)[i%3])
        else:
            for k in range(8):
                off=k*37
                d.ellipse((90+off,145+off//2,720-off//2,535-off//3),outline=(a,b,c)[k%3],width=9)
    elif role=="genre_year":
        if v==0:
            for i in range(6):
                x=55+i*135
                d.rectangle((x,135,x+87,415+rng.randint(-40,55)),fill=(a,b,c)[i%3])
        elif v==1:
            for i in range(5):
                x=110+i*136;y=135+i*20
                d.ellipse((x,y,x+180,y+180),outline=(a,b,c)[i%3],width=22)
        else:
            for i in range(9):
                x=40+i*96
                d.line([(x,170),(x+180,390)],fill=(a,c,b)[i%3],width=22)
    elif role=="genre_decade":
        if v==0:
            for i in range(6):
                x=80+i*150
                d.polygon([(x,150),(x+126,150),(x+65,449),(x-60,449)],fill=(a,b,c)[i%3])
        elif v==1:
            for i in range(5):
                q=50+i*36;d.rectangle((90+q,100+q,750-q,470-q//2),outline=(a,c,b)[i%3],width=13)
        else:
            for i in range(9):
                x=75+i*93;y=150+(i%3)*75
                d.polygon([(x,y),(x+108,y+95),(x,y+190),(x-75,y+95)],fill=(a,b,c)[i%3])
    else:
        raise ValueError(role)
    return v3.grain(im,int(r["seed"][:8],16),2)

def layout(r,title,fonts):
    im=composition(r);role=r["role"];v=variant(r);text=[]
    def place(value,font,rect,size,minsize=42):
        text.append(v5.type_art(im,value,fonts[font],[rect],size,minsize))
    if role=="genre_station":
        label=title.removeprefix("Estação: ")
        place("\n".join(textwrap.wrap(label,width=16,break_long_words=False)),"discover",(52,630,910,325),116,38)
    elif role in ("genre_year","genre_decade"):
        year=str(r["period"]);suffix=(" em " if role=="genre_year" else ": anos ")+year
        label=title.removesuffix(suffix)
        place(label,"night" if v==1 else "discover",(48,470,920,165),80,36)
        place(year,"period" if v!=2 else "metal",(48,655,928,300),265,140)
    elif v!=2:
        label=title.split(": ",1)[-1]
        prefix="Panorama" if role=="genre_panorama" else "Descobertas"
        place(prefix,"night" if v==1 else "discover",(50,575,920,120),90,42)
        place("\n".join(textwrap.wrap(label,width=17,break_long_words=False)),"discover",(50,720,920,235),112,38)
    # v2 of these two editorial roles uses art-only; UI supplies the title.
    mark=v5.mark(im)
    boxes=[x["bounds"] for x in text]+[mark["bounds"]]
    for i,a in enumerate(boxes):
        for b in boxes[i+1:]:
            require(a[2]<=b[0] or b[2]<=a[0] or a[3]<=b[1] or b[3]<=a[1],"text/mark overlap")
    return im,text,mark

def encode(im,size):
    b=io.BytesIO();im.resize((size,size),Image.Resampling.LANCZOS).save(b,format="WEBP",quality=90,method=6,exact=True)
    raw=b.getvalue()
    with Image.open(io.BytesIO(raw)) as q:
        q.load();require(q.size==(size,size) and q.format=="WEBP","render media")
    require(len(raw)<750000,"render size")
    return raw

def key(r,title,fonts):
    logo={p.name:sha(p.read_bytes()) for p in sorted(v5.v2.BRAND.glob("aria-lockup-*.svg"))}
    return sha(enc([RENDER,r["seed"],r["locale"],title,{k:v["font_sha256"] for k,v in fonts.items()},logo]))

def sample(entries,rows):
    # One real identity for every role/variant; select distinct genres when possible.
    grouped=collections.defaultdict(list)
    for row in rows:
        r=entries[row["identity"]["id"]]
        if r["state"]=="recipe_only" and len(row["title"])<=37:
            grouped[(r["role"],variant(r))].append((r,row["title"]))
    selected=[];used=set()
    for role in ROLES:
        for v in range(3):
            pairs=sorted(grouped[(role,v)],key=lambda p:p[0]["seed"])
            require(pairs,"missing sample")
            pair=next((p for p in pairs if p[0]["genre_segment"] not in used),pairs[0])
            selected.append(pair);used.add(pair[0]["genre_segment"])
    return selected

def main():
    ap=argparse.ArgumentParser();ap.add_argument("--output",type=Path,required=True);a=ap.parse_args();out=a.output
    out.mkdir(exist_ok=False);fonts=font_pack(out)
    with archive(BINDINGS,20*1024*1024) as z:
        raw=z.read("artwork-bindings.json");data=json.loads(raw);receipt=json.loads(z.read("binding-receipt.json"))
        require(sha(raw)==receipt["sha256"] and len(data["bindings"])==20454,"binding pin")
        entries=data["bindings"]
    with tempfile.TemporaryDirectory() as tmp:
        bank=Path(tmp);require(unpack_bank(bank)==data["bank_revision"],"bank revision")
        root=json.loads((bank/"catalog"/ROOT).read_bytes())
        rows=[r for route in ("catalog/aria_editorial_playlists","catalog/aria_station_recipes") for r in route_rows(bank/"catalog",root,route)]
        selected=sample(entries,rows)
    records=[];previews=[]
    for r,title in selected:
        im,text,mark=layout(r,title,fonts);k=key(r,title,fonts)
        again,_,_=layout(r,title,fonts)
        variants=[]
        for size in (1024,512):
            raw=encode(im,size);require(raw==encode(again,size),"repeatability")
            path=f"{k}-{size}.webp";(out/path).write_bytes(raw)
            variants.append(dict(path=path,sha256=sha(raw),size=size,bytes=len(raw)))
        records.append(dict(recipe=r,title=title,variant=variant(r),cache_key=k,files=variants,text=text,mark=mark))
        previews.append((title,im))
    require(len({v["sha256"] for r in records for v in r["files"]})==30,"duplicate outputs")
    for thumb,name in [(240,"contact.png"),(120,"miniatures.png")]:
        cellw=thumb+24;cellh=thumb+54
        sheet=Image.new("RGB",(cellw*3,cellh*5),"#131416");d=ImageDraw.Draw(sheet)
        for i,(title,im) in enumerate(previews):
            x=i%3*cellw+12;y=i//3*cellh+10
            sheet.paste(im.resize((thumb,thumb),Image.Resampling.LANCZOS),(x,y))
            d.text((x,y+thumb+6),"\n".join(textwrap.wrap(title,width=26)),font=v5.font(fonts["discover"],11),fill="white")
        sheet.save(out/name)
    (out/"manifest.json").write_bytes(enc(dict(version=RENDER,state="visual_pilot_not_published",bindings_sha256=receipt["sha256"],entries=records)))
    print("ARIA_RENDER_COMPLETE concepts=15 assets=30 repeated_exact=30 masters_changed=0",flush=True)

if __name__=="__main__":
    main()
