#!/usr/bin/env python3
"""Final bounded visual-family review. These are artwork concepts, not
proof of editorial membership, ranking, personalization or playback."""
import argparse,io,json,subprocess,zipfile,hashlib
from pathlib import Path
from PIL import Image,ImageDraw,ImageOps
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v3 as v3
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity

ROOT=Path("docs/branding/editorial-closure-pilot")
PIN=(52218129946,"e0b8e5b8c0f19b0a81e18a1b923e0b8b0bf99649",18018992882,"4a26cfe05132b3a4d9d9ee0220776316f2d91c747fa09d847c3de0a79807cb08")
v5.FONTS={
 "neutral":("ofl/inter/Inter[opsz,wght].ttf","047c92f6e2212473dc436020afed689527076d44","21f6aff961064c2e429f570995e446bcdd555422",dict(opsz=28,wght=550)),
 "strong":("ofl/dmsans/DMSans[opsz,wght].ttf","c672f98060af9b2c85fca704ebd5ad9a8717c1df","4430b85ac62998e2edb914360f9ebdfe43f4deaa",dict(opsz=30,wght=700)),
 "serif":("ofl/dmserifdisplay/DMSerifDisplay-Regular.ttf","bc5ed0cea657f264ea9c2a11a54da62ed619c5da","be384f0ec9b54c6fed236106d3f6dfa029780b1b",{}),
 "hand":("ofl/allura/Allura-Regular.ttf","dd197a26fb5d836bedb73aead3c6fc6f4c9ca864","e5f81cefd10af098bb6739e165d30a4a85455629",{}),
 "condensed":("ofl/barlowcondensed/BarlowCondensed-Bold.ttf","9e480f467d703009e3abfce290b2ec2b7d24e188","2f22ba6ca4dbc12145ae40b14c3368f387cba0e2",{}),
}
def pinned_portraits(out):
    run,head,aid,digest=PIN
    def gh(p):return subprocess.check_output(["gh","api",p])
    r=json.loads(gh(f"repos/{v5.REPO}/actions/runs/{run}"))
    a=json.loads(gh(f"repos/{v5.REPO}/actions/artifacts/{aid}"))
    assert r["head_sha"]==head and r["conclusion"]=="success"
    assert a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==head and a["digest"]=="sha256:"+digest and not a["expired"]
    raw=gh(f"repos/{v5.REPO}/actions/artifacts/{aid}/zip");assert len(raw)<20*1024**2 and v5.sha(raw)==digest
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        assert len(z.namelist())==len(set(z.namelist())) and sum(x.file_size for x in z.infolist())<50*1024**2
        m=json.loads(z.read("categorias/manifest.json"));assert m["scope"]=="not_published_taxonomy_portrait_pilot"
        entries={}
        for e in m["entries"]:
            if e["tag"] not in ("vocal jazz","k-pop","progressive metal"):continue
            f=next(x for x in e["files"] if x["size"]==[1024,1024]); b=z.read("categorias/"+f["path"])
            assert len(b)==f["bytes"] and v5.sha(b)==f["sha256"]
            with Image.open(io.BytesIO(b)) as im:entries[e["tag"]]=(im.convert("RGB"),dict(source=e["source"],artist=e["artist"],artifact=aid,portrait_sha256=f["sha256"]))
        assert set(entries)=={"vocal jazz","k-pop","progressive metal"}
        (out/"CRÉDITOS.txt").write_bytes(z.read("categorias/CRÉDITOS.txt"))
        return entries
def plate(name,i,size=(1024,1024),center=(.5,.5)):
    p=ROOT/name
    with Image.open(p) as im:
        w,h=im.size;assert w==h and w%2==0 and w>=1200
        q=w//2;x=(i%2)*q;y=(i//2)*q
        return ImageOps.fit(im.convert("RGB").crop((x+1,y+1,x+q-1,y+q-1)),size,Image.Resampling.LANCZOS,centering=center),dict(file=str(p),sha256=v5.sha(p.read_bytes()),quadrant=i,crop_size=list(size))
def crop(im,size,center=(.5,.5)):return ImageOps.fit(im,size,Image.Resampling.LANCZOS,centering=center)
def square(color):return Image.new("RGB",(1024,1024),color)
def save(im,out,id):
    ret=[]
    for scale in (1,.5):
        size=(round(im.width*scale),round(im.height*scale))
        p=im.resize(size,Image.Resampling.LANCZOS);b=io.BytesIO();p.save(b,format="WEBP",quality=90,method=6,exact=True)
        raw=b.getvalue();assert len(raw)<750000
        with Image.open(io.BytesIO(raw)) as q:assert q.size==size and q.format=="WEBP"
        name=f"{id}-{size[0]}x{size[1]}.webp";(out/name).write_bytes(raw);ret.append(dict(path=name,size=list(size),bytes=len(raw),sha256=v5.sha(raw)))
    return ret
def jazz_year(txt,year):
    im,m=plate("plate-charts.png",3)
    t=[txt(im,"Jazz em","serif",[(48,182,460,150),(48,220,391,110)],99,65,(v5.BLACK,)),
       txt(im,str(year),"strong",[(45,340,466,198),(45,360,400,165)],170,105,(v5.BLACK,))]
    return im,m,t

def metal_decade(txt,decade):
    im=square("#9E2638");d=ImageDraw.Draw(im)
    d.polygon([(0,560),(1024,380),(1024,1024),(0,1024)],fill="#301E2B")
    d.line((0,557,1024,376),fill="#F18C6D",width=13)
    t=[txt(im,"Metal","neutral",[(47,134,680,180)],144,97,(v5.WHITE,)),
       txt(im,"Anos "+(str(decade)[-2:] if 1950<=decade<2000 else str(decade)),"strong",[(50,690,921,280)],175,110,(v5.WHITE,))]
    return im,t

def main():
    ap=argparse.ArgumentParser();ap.add_argument("--out",type=Path,required=True);a=ap.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    fonts=v5.load_fonts(a.out);photos=pinned_portraits(a.out);entries=[];groups={}
    def txt(im,text,key,rects,hi,lo,inks=(v5.WHITE,v5.BLACK),align="left"):
        return diversity.type_art(im,text,fonts[key],rects,hi,lo,inks,align)
    def add(id,family,title,im,proof,text=(),brand=True,group="artistas",recipe=None):
        logo=diversity.mark(im) if brand else None
        files=save(im,a.out,id)
        entries.append(dict(id=id,family=family,title=title,recipe=recipe,layout_group=group,art=proof,text=list(text),logo=logo,files=files,shadow=False,scope="visual_concept_only"))
        groups.setdefault(group,[]).append((title,"Aria" if brand else "Categoria",im.copy()))
        print("ARIA_CLOSURE_CONCEPT",id,family,json.dumps({"texts":len(text),"logo":None if not logo else logo["contrast"],"size":list(im.size)}),flush=True)
    ella,ep=photos["vocal jazz"];twice,tp=photos["k-pop"];prog,pp=photos["progressive metal"]
    # Consistent station family; photograph belongs to the seed artist.
    im=v3.field(1024,1024,"#163347",[("#326782",.18,.12,.55,.75)])
    circle=crop(ella,(592,592));mask=Image.new("L",circle.size);ImageDraw.Draw(mask).ellipse((0,0,591,591),fill=255)
    im.paste(circle,(216,175),mask)
    t=[txt(im,"Ella Fitzgerald","neutral",[(48,804,928,165)],104,69,(v5.WHITE,),"center")]
    add("station-artist","artist_station","Estação de Ella Fitzgerald",im,ep,t,recipe="artist")
    # Panorama: asymmetric editorial portrait, distinctive typography in paper field.
    im=square("#DED4BD");im.paste(crop(ella,(592,1024),(.45,.5)),(432,0))
    t=[txt(im,"Panorama","serif",[(45,560,365,163),(45,603,365,130)],84,45,(v5.BLACK,)),
       txt(im,"Ella\nFitzgerald","neutral",[(45,725,372,245)],71,49,(v5.BLACK,))]
    add("artist-panorama","artist_panorama","Ella Fitzgerald: panorama",im,ep,t,recipe="artist_panorama")
    # Collaborations: a clearly marked series with a group portrait.
    im=square("#E9B7C9");im.paste(crop(twice,(1024,690),(.5,.30)),(0,334))
    t=[txt(im,"Colaborações","neutral",[(48,141,925,165)],112,77,(v5.BLACK,))]
    add("artist-collab","artist_collaborations","TWICE: colaborações",im,tp,t,recipe="artist_collaborations")
    # Discovery focused on the source artist, not a purported lineup of related artists.
    im=square("#182C37");im.paste(crop(prog,(660,830),(.5,.38)),(364,0))
    t=[txt(im,"Descobertas","strong",[(47,862,928,115)],108,72,(v5.WHITE,))]
    add("artist-discovery","artist_discovery","Caligula's Horse: descobertas",im,pp,t,recipe="artist_discovery")
    # Period artist layouts: use the artist portrait but not as a claim that the
    # photograph itself was made in the year printed.
    im=square("#B2C7D4");im.paste(crop(ella,(1024,540),(.5,.35)),(0,484))
    t=[txt(im,"Ella Fitzgerald","neutral",[(50,103,916,100)],86,55,(v5.BLACK,)),
       txt(im,"1959","strong",[(48,215,920,237)],245,175,(v5.BLACK,))]
    add("artist-year","artist_year","Ella Fitzgerald em 1959",im,ep,t,recipe="artist_year")
    im=square("#402F56");im.paste(crop(twice,(630,724),(.5,.22)),(394,0))
    t=[txt(im,"Anos","neutral",[(47,660,325,92)],78,55,(v5.WHITE,)),
       txt(im,"2010","strong",[(46,778,930,198)],192,145,(v5.WHITE,))]
    add("artist-decade","artist_decade","TWICE: anos 2010",im,tp,t,recipe="artist_decade")
    # Genre-year, genre-decade and global-year remain distinguishable families.
    im,m,t=jazz_year(txt,1959)
    add("genre-year","genre_year","Jazz em 1959",im,m,t,group="epocas",recipe="genre_year")
    im,t=metal_decade(txt,1980)
    add("genre-decade","genre_decade","Metal dos anos 80",im,dict(original="genre palette split field with diagonal rule"),t,group="epocas",recipe="genre_decade")
    im=square("#F0C8DB");d=ImageDraw.Draw(im)
    for i,c in enumerate(["#AD4D91","#7961B5","#E67B92","#F6B66A"]):
        x=575+i*113;d.ellipse((x,190+i*113,x+320,510+i*113),fill=c)
    t=[txt(im,"K-pop","neutral",[(48,152,520,137)],118,70,(v5.BLACK,)),
       txt(im,"2025","strong",[(46,685,590,255)],192,119,(v5.BLACK,))]
    add("genre-hits-year","genre_year_hits","K-pop: hits de 2025",im,dict(original="genre palette orbital print; illustrative hit-series only"),t,group="epocas",recipe=None)
    im=square("#D8E5D1");d=ImageDraw.Draw(im)
    for i,c in enumerate(["#607860","#96AC8C","#DF8C64"]):
        d.rectangle((70+i*117,110+i*80,1024,225+i*80),fill=c)
    t=[txt(im,"Música em","neutral",[(46,555,930,110)],97,75,(v5.BLACK,)),
       txt(im,"2009","strong",[(44,720,936,250)],233,170,(v5.BLACK,))]
    add("global-year","global_year","Música em 2009",im,dict(original="year series graphic print"),t,group="epocas",recipe="global_year")
    # Current editorial families: art concepts, never claim real chart data.
    im,m=plate("plate-charts.png",0)
    t=[txt(im,"TOP","neutral",[(50,495,305,138),(50,590,305,125)],117,74,(v5.WHITE,)),
       txt(im,"100","strong",[(46,746,740,232)],235,150,(v5.WHITE,))]
    add("global-chart","global_chart","Top 100 global",im,m,t,group="atualidade")
    im,m=plate("plate-charts.png",1)
    t=[txt(im,"Novidades","neutral",[(54,355,605,172),(54,415,600,140)],114,70,(v5.WHITE,))]
    add("new-releases","new_releases","Novidades",im,m,t,group="atualidade")
    im,m=plate("plate-charts.png",2)
    t=[txt(im,"Em alta","serif",[(51,160,640,200),(51,120,615,160)],135,85,(v5.WHITE,))]
    add("trending","trending","Em alta",im,m,t,group="atualidade")
    im,m=plate("plate-mixes.png",0)
    t=[txt(im,"Energia","neutral",[(47,749,930,193)],148,98,(v5.WHITE,))]
    add("mix-energy","mood_energy","Energia",im,m,t,group="mixes")
    im,m=plate("plate-mixes.png",1)
    t=[txt(im,"Relaxar","hand",[(45,705,930,240)],173,112,(v5.WHITE,),"center")]
    add("mix-relax","mood_relax","Relaxar",im,m,t,group="mixes")
    im,m=plate("plate-mixes.png",2)
    add("mix-favorites","personal_favorites","Suas favoritas",im,m,[],group="mixes")
    im,m=plate("plate-mixes.png",3)
    t=[txt(im,"Para\ndescobrir","neutral",[(48,610,455,350),(48,690,455,277)],106,80,(v5.WHITE,))]
    add("mix-discover","personal_discovery","Descobertas para você",im,m,t,group="mixes")
    # Same artwork identity, independent aspect-ratio composition. Never stretch
    # a square or just crop lettering; title/mark placed after each crop.
    im,m=plate("plate-mixes.png",3,(768,1024),(.10,.5))
    t=[txt(im,"Para\ndescobrir","neutral",[(35,680,415,300),(35,750,405,226)],95,65,(v5.WHITE,))]
    add("home-discover-portrait","home_hero_portrait","Para descobrir · destaque vertical",im,m,t,group="home")
    im,m=plate("plate-mixes.png",3,(1280,720),(.5,.42))
    t=[txt(im,"Para\ndescobrir","neutral",[(48,348,485,310),(48,394,470,275)],105,73,(v5.WHITE,))]
    add("home-discover-wide","home_hero_wide","Para descobrir · destaque horizontal",im,m,t,group="home")
    # Long title stress: keep ordinary weights, safe lines, no cutoff.
    im=v3.field(1024,1024,"#3C2944",[("#8F6579",.12,.15,.52,.75),("#59436B",.9,.70,.65,.42)])
    t=[txt(im,"Urban\nContemporary\nGospel","neutral",[(47,540,930,430)],107,66,(v5.WHITE,))]
    add("long-station","station_long_title","Estação de Urban Contemporary Gospel",im,dict(original="gradient field"),t,group="limites",recipe="genre")
    # For no artist photo, use a distinct illustrated category fallback.
    # Never manufacture a likeness or put a playlist title/logo into category.
    im=square("#233B47");d=ImageDraw.Draw(im)
    for i,col in enumerate(["#345665","#4A7180","#77989C","#DAC6A3"]):
        inset=80+i*79
        d.arc((inset,inset,1024-inset,1024-inset),30+i*42,285+i*42,fill=col,width=43-i*5)
    add("category-no-photo","category_no_photo","Urban Contemporary Gospel",im,dict(original="nonfigurative color field; no identity claim"),[],False,"limites")
    required={"artist_station","artist_panorama","artist_collaborations","artist_discovery","artist_year","artist_decade","genre_year","genre_decade","genre_year_hits","global_year","global_chart","new_releases","trending","mood_energy","mood_relax","personal_favorites","personal_discovery","home_hero_portrait","home_hero_wide","station_long_title","category_no_photo"}
    assert {e["family"] for e in entries}==required and len(entries)==len(required)
    assert all(e["logo"] is None if e["family"]=="category_no_photo" else e["logo"] and e["logo"]["contrast"]>=4.5 for e in entries)
    assert all(t["contrast"]>=4.5 and not t["shadow"] for e in entries for t in e["text"])
    for k,records in groups.items():v3.contact(a.out/(k+".png"),records)
    v3.contact(a.out/"miniaturas.png",[r for group in groups.values() for r in group],True)
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="visual_family_closure_not_runtime_not_published",entries=entries,fonts={k:{x:v for x,v in f.items() if x!="path"} for k,f in fonts.items()},approved_portraits=PIN),ensure_ascii=False,indent=2))
    print("ARIA_CLOSURE_COMPLETE",len(entries),"families",len(groups),"sheets",sum(len(e["files"]) for e in entries),"assets",flush=True)
if __name__=="__main__":main()
