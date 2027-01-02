"""Review-only catalog variants paired with immutable art direction controls."""
import argparse, base64, io, json, tempfile, zipfile
from pathlib import Path
from PIL import Image, ImageDraw
from aria_authorial_composition import archive
from aria_index_paged_catalog import sha, enc
from aria_source_index import require
import aria_editorial_closure_pilot as original
import aria_editorial_diversity_pilot as jazz
import aria_editorial_cover_v3 as station
import aria_editorial_cover_v5 as typography
import aria_editorial_cover_v2 as branding

BINDINGS=(53190813866,"d8deb0340259196d0f1631785debdafbaa3b9bda",18422346124,"49b9c62314fe9b2e603a39f293f39e44e7e05a93c2bf3c8f63e49a9c1cbe758d")
PACK=(53190306743,"5d56313233b5636ba8d22172aae4755a6256fdfb",18421442944,"2bc1118ba697584b815fdb6b2886c1507cda7ebaae8c4720c5ef70bb2b28376b")
VERSION="aria-family-replay-v3-grafite"

def inputs(out):
    with archive(BINDINGS,10*1024**2) as z:
        raw=z.read("artwork-bindings.json")
        require(sha(raw)==json.loads(z.read("binding-receipt.json"))["sha256"],"binding manifest")
        recipes=json.loads(raw)["bindings"]
    with archive(PACK,48*1024**2) as z:
        packs={p["family"]:p for p in json.loads(z.read("asset-pack-manifest.json"))["sources"]}
        refs={};fonts={}
        for family in ("static-matrix","jazz-and-search","visual-v6","crafted"):
            pin=packs[family];raw=z.read(pin["archive"])
            require(sha(raw)==pin["sha256"],"source bytes")
            with zipfile.ZipFile(io.BytesIO(raw)) as src:
                meta=json.loads(src.read("jazz-manifest.json" if family=="jazz-and-search" else "manifest.json"))
                for e in meta["entries"]:
                    f=max(e["files"],key=lambda f:f["bytes"] if not f.get("size") else max(f["size"]))
                    data=src.read(f["path"]);require(sha(data)==f["sha256"],"control digest")
                    refs[e["id"]]=(data,f["sha256"],family)
                if family in ("static-matrix","jazz-and-search"):
                    for k,info in meta["fonts"].items():
                        fontdir=out/"font-licenses"/family;fontdir.mkdir(parents=True,exist_ok=True)
                        for ext in (".ttf","-OFL.txt"):
                            (fontdir/(k+ext)).write_bytes(src.read("font-licenses/"+k+ext))
                        path=fontdir/(k+".ttf")
                        require(sha(path.read_bytes())==info["font_sha256"],"font bytes")
                        fonts[k]=dict(info,path=path)
    return recipes,refs,fonts

def index(recipes):
    rows={}
    for cid,r in recipes.items():
        require(cid==r["identity"]["id"],"foreign binding")
        if r["state"]!="recipe_only":continue
        tag=base64.urlsafe_b64decode(r["genre_segment"]+"==").decode()
        key=(tag,r["role"],r["period"])
        require(key not in rows,"duplicate semantic key")
        rows[key]=r
    return rows

def gallery(out,pairs,font):
    for size in (240,120):
        # Two pairs per row. Labels are measured independently from the art.
        w=size+24;h=size+64
        sheet=Image.new("RGB",(4*w,((len(pairs)+1)//2)*h),"#111214")
        d=ImageDraw.Draw(sheet)
        for i,(left,right,label) in enumerate(pairs):
            for col,(im,caption) in enumerate(((left,"Referência"),(right,label))):
                x=(i%2*2+col)*w+12;y=i//2*h+12
                sheet.paste(im.resize((size,size),Image.Resampling.LANCZOS),(x,y))
                for n in range(16,7,-1):
                    f=typography.font(font,n)
                    if d.textlength(caption,font=f)<=size:break
                require(d.textlength(caption,font=f)<=size,"caption overflow")
                d.text((x,y+size+8),caption,font=f,fill="#aeafb5" if not col else "white")
        sheet.save(out/f"comparacao-{size}.png")
        if size==240:
            b=io.BytesIO();sheet.save(b,"JPEG",quality=87)
            s=base64.b64encode(b.getvalue()).decode()
            for i in range(0,len(s),3200):print("ARIA_PAIR64",s[i:i+3200],flush=True)

def main():
    import aria_editorial_crafted_direction as craft
    ap=argparse.ArgumentParser();ap.add_argument("--output",type=Path,required=True)
    out=ap.parse_args().output;out.mkdir()
    recipes,refs,fonts=inputs(out);rows=index(recipes);pairs=[];records=[]
    def txt(im,value,key,*args,**kwargs):
        return jazz.type_art(im,value,fonts[key],*args,**kwargs)
    def add(control,key,label,im,text=(),proof=None):
        data,digest,family=refs[control]
        r=rows[key] if key else None
        mark=craft.p.mark(im)
        require(mark["contrast"]>=4.5 and all(t["contrast"]>=4.5 for t in text),"contrast")
        if control=="dancehall-craft":require(mark["bounds"][0]>=810 and mark["bounds"][1]<70,"Dancehall mark")
        for t in text:
            if "bounds" in t:
                x,y,u,v=t["bounds"];a,b,c,d=mark["bounds"]
                require(u<=a or c<=x or v<=b or d<=y,"signature collision")
        files=original.save(im,out,control)
        require(mark.get("brand_revision")==branding.BRAND_REVISION,"brand revision")
        cache=sha(enc([VERSION,branding.BRAND_REVISION,mark["sha256"],r["seed"] if r else control,label,digest,files[0]["sha256"]]))
        records.append(dict(control=control,source=family,reference_sha256=digest,recipe=r,label=label,
            text=list(text),logo=mark,files=files,cache_key=cache,art=proof))
        with Image.open(io.BytesIO(data)) as ref,Image.open(out/files[0]["path"]) as new:
            pairs.append((ref.convert("RGB"),new.convert("RGB"),label))
        print("ARIA_PAIR",control,label,flush=True)
    def period(tag,role,target):
        options=[k for k in rows if k[:2]==(tag,role)]
        return min(options,key=lambda k:(abs(k[2]-target),k[2]))
    k=period("jazz","genre_year",1958)
    im,m,t=original.jazz_year(txt,k[2]);add("genre-year",k,f"Jazz em {k[2]}",im,t,m)
    k=period("metal","genre_decade",1990)
    im,t=original.metal_decade(txt,k[2]);add("genre-decade",k,f"Metal · anos {k[2]}",im,t)
    k=period("k-pop","genre_year",2024)
    im,m=original.plate("revision-plates.png",0)
    t=[txt(im,"K-pop","neutral",[(47,580,420,130),(47,625,385,112)],115,77,(typography.WHITE,)),
       txt(im,str(k[2]),"strong",[(45,752,405,220),(45,790,365,174)],162,105,(typography.WHITE,))]
    add("genre-hits-year",k,f"K-pop em {k[2]}",im,t,m)
    im,m=jazz.plate("jazz-plates-b.png",0)
    t=[txt(im,"JAZZ","headline",[(78,286,910,330),(108,330,840,282),(132,375,800,253)],340,170,(typography.WHITE,),"center"),
       txt(im,"panorama","headline",[(555,815,420,137),(445,866,520,100),(590,860,380,110)],100,44,(typography.BLACK,),"center")]
    add("jazz-atual",("jazz","genre_panorama",None),"Panorama de Jazz",im,t,m)
    im,m=jazz.plate("jazz-plates-b.png",1)
    t=[txt(im,"JAZZ","border",[(43,70,545,160),(46,95,500,125)],130,86,(typography.BLACK,)),
       txt(im,"DESCOBERTAS","border",[(45,340,910,140),(42,388,870,116),(42,405,840,110)],115,65,(typography.WHITE,))]
    add("jazz-fronteiras",("jazz","genre_discovery",None),"Descobertas de Jazz",im,t,m)
    for tag,label,control,palette in [
        ("vocal jazz","Vocal Jazz","station-jazz",("#00404E",[("#1295AB",.25,.17,.59,.93),("#077991",.87,.66,.45,.6)])),
        ("progressive metal","Progressive Metal","station-metal",("#311B2B",[("#B24C5E",.26,.19,.54,.86),("#5A2E52",.88,.78,.45,.6)]))]:
        im,t=station.station(label,palette)
        add(control,(tag,"genre_station",None),label,im,t)
    im,t=craft.dancehall(dict(display=fonts["headline"]))
    add("dancehall-craft",None,"Dancehall · ajuste de marca",im,t)
    with tempfile.TemporaryDirectory() as tmp:
        font=fonts["headline"]["path"]
        im=craft.rock(Path(tmp),font,headline="DESCOBERTAS")
        add("rock-novos-craft",("rock","genre_discovery",None),"Descobertas de Rock",im,proof="Cycles pedal")
        im=craft.kpop(Path(tmp),font,subtitle="PANORAMA")
        add("kpop-brilho-craft",("k-pop","genre_panorama",None),"Panorama de K-pop",im,proof="Cycles jewel case")
    require(len(records)==10 and len({f["sha256"] for e in records for f in e["files"]})==20,"inventory")
    gallery(out,pairs,fonts["neutral"])
    (out/"manifest.json").write_bytes(enc(dict(version=VERSION,brand_revision=branding.BRAND_REVISION,state="visual_review_only",entries=records)))
    print("ARIA_FAMILY_REPLAY_COMPLETE pairs=10 bound=9 design_fix=1",flush=True)

if __name__=="__main__":main()
