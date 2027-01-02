#!/usr/bin/env python3
"""Original additional editorial design families; review only.
Distinct from already approved visual matrix and runtime catalogue."""
import argparse,base64,io,json,math,subprocess,zipfile
from pathlib import Path
from PIL import Image,ImageDraw,ImageOps
import numpy as np
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity
import aria_editorial_closure_revision as revision
import aria_editorial_closure_pilot as closure
import cairosvg

ROOT=Path("docs/branding/editorial-style-expansion-pilot")
N=1024
# Vectorized equivalent of the existing per-opaque-pixel WCAG check.
def fast_measure(im,mask,x,y,ink):
    if x<0 or y<0 or x+mask.width>im.width or y+mask.height>im.height:return 0
    rgb=np.asarray(im.crop((x,y,x+mask.width,y+mask.height)),dtype=np.float64)[np.asarray(mask)>=180]/255.
    if not len(rgb):return 0
    linear=np.where(rgb<=.04045,rgb/12.92,((rgb+.055)/1.055)**2.4)
    lum=linear@np.array([.2126,.7152,.0722])
    l=v2.luma(ink)
    return float(np.min((np.maximum(lum,l)+.05)/(np.minimum(lum,l)+.05)))
v5.measured=fast_measure
v5.FONTS.update({
 "display":("ofl/archivoblack/ArchivoBlack-Regular.ttf","82d07de3b84ed4428f6a302b70f4b555148dfeb0","8894736938f94c6c7a81f27501f26151c412fcbc",{}),
 "wide":("ofl/unbounded/Unbounded[wght].ttf","e3c064ddfa3acdd3af2e0f06cd2f2288cc4fcae3","1c7db28325aa3a1e8bd8978ef1d760daf3bb357b",dict(wght=700))
})
def plate(i,j):
    p=ROOT/f"plate-{i}.png"
    with Image.open(p) as im:
        w,h=im.size;assert w==h and w%2==0 and w>=1200
        q=w//2;x=j%2*q;y=j//2*q
        return im.convert("RGB").crop((x+2,y+2,x+q-2,y+q-2)).resize((N,N),Image.Resampling.LANCZOS),dict(master=str(p),quadrant=j,sha256=v5.sha(p.read_bytes()),original_generated_art=True)
def mark(im,placement=None):
    if placement=='soca':
        w=round(im.width*.15);raw=v2.brand_bytes('aria-lockup-black.svg');p=Image.open(io.BytesIO(cairosvg.svg2png(bytestring=raw,output_width=w))).convert('RGBA');p=p.crop(p.getbbox());p=p.resize((w,round(w*p.height/p.width)),Image.Resampling.LANCZOS)
        # Deliberate bottom-left signature on the actual cream art, not floating inside pattern.
        for y in (im.height-44-p.height,im.height-32-p.height,im.height-20-p.height):
            for x in (44,70,95,120,150):
                c=v5.measured(im,p.getchannel('A'),x,y,v5.BLACK)
                if c>=4.5:
                    im.paste(p,(x,y),p);return dict(svg='aria-lockup-black.svg',sha256=v5.sha(raw),bounds=[x,y,x+w,y+p.height],contrast=round(c,3),width_fraction=.15,placement='bottom_left_deliberate',shadow=False,**v2.brand_proof('aria-lockup-black.svg',raw))
        raise AssertionError('soca cream signature')
    try:return diversity.mark(im)
    except AssertionError:
        # Search the upper band only, no overlay or backing.
        w=round(im.width*.15)
        for name,ink in [("aria-lockup-light.svg",v5.WHITE),("aria-lockup-black.svg",v5.BLACK)]:
            raw=v2.brand_bytes(name)
            p=Image.open(io.BytesIO(cairosvg.svg2png(bytestring=raw,output_width=w))).convert("RGBA")
            p=p.crop(p.getbbox());p=p.resize((w,round(w*p.height/p.width)),Image.Resampling.LANCZOS)
            for y in (44,60,80,100,120,150,180,210, im.height-130, im.height-95):
                for x in list(range(825,43,-38))+[44]:
                    c=v5.measured(im,p.getchannel("A"),x,y,ink)
                    if c>=4.5:
                        im.paste(p,(x,y),p)
                        return dict(svg=name,sha256=v5.sha(raw),bounds=[x,y,x+w,y+p.height],contrast=round(c,3),width_fraction=.15,placement="top_band" if y<250 else "bottom_deliberate",shadow=False,**v2.brand_proof(name,raw))
        raise AssertionError("no contrast-safe brand in top band")
def compose_3d(fonts):
    # Real extrusion of glyph contours from successive parallel faces;
    # directional gradient independently shades side and front surfaces.
    im=Image.new("RGB",(N,N),"#170F28")
    label="RAP\n90"
    f=v5.font(fonts["display"],310)
    b=ImageDraw.Draw(im).multiline_textbbox((0,0),label,font=f,spacing=8,align="left")
    m=Image.new("L",(math.ceil(b[2]-b[0]),math.ceil(b[3]-b[1])))
    ImageDraw.Draw(m).multiline_text((-b[0],-b[1]),label,font=f,fill=255,spacing=8,align="left")
    m=ImageOps.contain(m,(700,710),Image.Resampling.LANCZOS)
    # affine slant creates a coherent oblique extrusion; front remains legible.
    m=m.transform((m.width,m.height+105),Image.Transform.AFFINE,(1,0,0,-.14,1,0),Image.Resampling.BICUBIC)
    x,y=214,146
    for d in range(110,0,-1):
        c=(round(45+45*(1-d/110)),round(27+22*(1-d/110)),round(84+47*(1-d/110)))
        im.paste(Image.new("RGB",m.size,c),(x-d,y+round(.66*d)),m)
    arr=np.zeros((m.height,m.width,3),np.uint8)
    for row in range(m.height):
        t=row/max(1,m.height-1);arr[row,:,:]=(round(248-42*t),round(211-33*t),round(175+9*t))
    contrast=min(v2.contrast(tuple(int(i) for i in arr[r,0]),(23,15,40)) for r in range(m.height))
    assert contrast>=4.5
    im.paste(Image.fromarray(arr),(x,y),m)
    return im,dict(recipe="oblique typographic sculpture",text=label,font=fonts["display"]["source"],extrusion_px=110,contrast=round(contrast,3),shadow=False)
def pure_type(fonts):
    im=Image.new("RGB",(N,N),"#E9E1D1");d=ImageDraw.Draw(im)
    t=diversity.type_art(im,"PIANO",fonts["condensed"],[(64,250,896,430)],290,170,inks=((25,31,32),),align="center")
    # Thin rhythmic vertical stems in the lower third, not an imitation piano key image.
    for i,width in enumerate([7,12,5,18,8,13,6,20,9,14,5,10,18]):
        x=88+i*66;d.rectangle((x,760,x+width,922),fill="#435951")
    return im,t
def optical(fonts):
    im=Image.new("RGB",(N,N),"#163D30");d=ImageDraw.Draw(im)
    # Repeating pinwheel curves with local phase and size variation; new pattern,
    # not a copied spherical-grid or halftone motif.
    for j in range(-2,12):
        for i in range(-2,12):
            x=i*104+42;y=j*104+40
            ang=(i*.45+j*.38);q=math.sin(ang)
            for k in range(4):
                a=ang+k*math.pi/2;r=19+7*q
                xx=x+r*math.cos(a);yy=y+r*math.sin(a)
                if not (xx>790 and yy<145):d.ellipse((xx-10,yy-10,xx+10,yy+10),fill="#EFC65D" if j%2 else "#71C68D")
    # pattern alone, title supplied externally as with approved no-text art.
    return im,dict(recipe="generative pinwheel repeat",text=None)
def photo_lettering(fonts):
    # Exactly approved licensed source and matte from V3, not synthetic likeness.
    repo=v5.REPO;aid=18022905213;run=52224860633;digest="f105298b9c14b20debbe89c3a6bd0ad334360bf25478744c8d89143501955835"
    def gh(p):return subprocess.check_output(["gh","api",p])
    a=json.loads(gh(f"repos/{repo}/actions/artifacts/{aid}"));r=json.loads(gh(f"repos/{repo}/actions/runs/{run}"))
    assert r["conclusion"]=="success" and a["workflow_run"]["id"]==run and a["digest"]=="sha256:"+digest
    raw=gh(f"repos/{repo}/actions/artifacts/{aid}/zip");assert v5.sha(raw)==digest
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        m=json.loads(z.read("manifest.json"));e=next(e for e in m["entries"] if e["tag"]=="progressive metal")
        s=e["source"];proof=s["mask"];credit=s["credit"]
        mask=Image.open(io.BytesIO(z.read("progressive-metal-mask.png"))).convert("L")
    r=dict(filename="Dream Theater (27153401432).jpg",sha1="fdf377efd104c90097e9f1e01d5523cc2e77cf77",size=2354707,dimensions=[2000,1397],credit="MorganaPhotolive, Wacken Open Air 2015",license="CC0 1.0",license_url="https://creativecommons.org/publicdomain/zero/1.0/")
    original,actual=diversity.fetch_photo(r)
    assert actual["sha256"]==credit["sha256"]
    original.thumbnail((1800,1800),Image.Resampling.LANCZOS);assert list(original.size)==proof["input_size"]
    subject=ImageOps.grayscale(original.crop(tuple(proof["bbox"]))).convert("RGB")
    assert subject.size==mask.size
    im=Image.new("RGB",(N,N),"#A0B5AD")
    # Intentional editorial overlap, visible lettering across left; preserve face.
    t=diversity.type_art(im,"PROG",fonts["display"],[(48,175,920,290)],262,155,inks=((14,35,37),))
    scale=min(1180/subject.width,900/subject.height)
    size=(round(subject.width*scale),round(subject.height*scale))
    subject=subject.resize(size,Image.Resampling.LANCZOS);mask=mask.resize(size,Image.Resampling.LANCZOS)
    x=N-size[0]+26;y=N-size[1]
    ow,oh=proof['input_size'];bx,by,_,_=proof['bbox'];head=[x+(.30*ow-bx)*scale,y+(.025*oh-by)*scale,x+(.595*ow-bx)*scale,y+(.47*oh-by)*scale];assert 0<=head[0]<head[2]<=N and 0<=head[1]<head[3]<=N,head
    im.paste(subject,(x,y),mask)
    return im,t,dict(source=actual,approved_artifact=aid,mask_bbox=proof["bbox"],subject_bounds=[x,y,x+size[0],y+size[1]],head_bounds=[round(q) for q in head],intentional_lettering_overlap=True)
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",required=True,type=Path);a=p.parse_args();out=a.out;out.mkdir(parents=True,exist_ok=False)
    fonts=v5.load_fonts(out)
    # Twenty art masters themed to distinct functions, not fake membership.
    specs=[
      (0,0,"soul-dourado","Soul dourado","R&B / objeto metálico",None),
      (0,1,"rock-novos-sons","Novos sons do rock","Rock / objeto metálico",None),
      (0,2,"kpop-brilho","K-pop: brilho","K-pop / resina 3D",None),
      (0,3,"eletronica-futuro","Eletrônica: futuro","Eletrônica / arquitetura 3D",None),
      (1,0,"noite-fora","Noite fora","R&B / fotografia de detalhe",None),
      (1,1,"rap-corrida","Rap para correr","Hip-hop / ilustração em movimento",None),
      (1,2,"palco-rock","Rock de garagem","Rock / equipamento",None),
      (1,3,"estrada-rock","Rock na estrada","Rock / paisagem",None),
      (2,0,"rap-raizes","Raízes do rap","Hip-hop / fotocolagem tipográfica",("RAÍZES\nDO RAP","display",[(205,560,740,290),(240,570,720,245),(185,620,760,260),(240,605,690,305),(280,585,675,300),(210,560,740,235)],158,70)),
      (2,1,"metal-epico","Metal épico","Metal / gravura editorial",("Metal\népico","serif",[(86,650,865,294),(130,690,840,275),(200,690,760,250)],172,86)),
      (2,2,"kpop-retro","K-pop: era digital","K-pop / glitch tipográfico",("K-POP\nDIGITAL","wide",[(350,200,620,500),(300,260,670,380),(370,180,560,390),(260,225,680,360),(420,200,540,440)],143,68)),
      (2,3,"guitarras","Guitarras acústicas","Instrumental / desenho linear",("Guitarras","serif",[(55,800,900,158)],122,84)),
      (3,0,"dub-cultura","Cultura dub","Reggae / sound system 3D",None),
      (3,1,"mpb-tropical","MPB tropical","MPB / colagem botânica",("MPB\ntropical","serif",[(52,620,470,240),(52,610,400,205),(75,620,440,220)],132,72)),
      (3,2,"classica-moderna","Clássica moderna","Clássica / escultura minimalista",None),
      (3,3,"rnb-noturno","R&B noturno","R&B / vidro 3D",None),
      (4,0,"blues-radio","Blues de rádio","Blues / objeto retrô",None),
      (4,1,"soul-contemporaneo","Soul contemporâneo","Soul / retrato conceitual",None),
      (4,2,"soca-carnaval","Soca de carnaval","Soca / grafismo cultural",None),
      (4,3,"classica-manha","Clássica ao amanhecer","Clássica / paisagem pictórica",None),
    ]
    entries=[];records=[]
    def add(id,title,kind,im,source,t=None):
        logo=mark(im,'soca' if id=='soca-carnaval' else None)
        files=closure.save(im,out,id)
        entries.append(dict(id=id,title=title,family=kind,art=source,text=t,mark=logo,files=files,approved=False))
        with Image.open(out/files[0]["path"]) as p:records.append((title,"Aria",p.convert("RGB")))
        print("ARIA_STYLE_VARIANT",id,"title="+str(t is not None),"brand_contrast="+str(logo["contrast"]),flush=True)
    for i,j,id,title,kind,typ in specs:
        im,source=plate(i,j);t=None
        if typ:
            label,key,rects,start,minimum=typ;t=diversity.type_art(im,label,fonts[key],rects,start,minimum)
        add(id,title,kind,im,source,t)
    im,t=compose_3d(fonts);add("rap-anos-90","Rap anos 90","Tipografia tridimensional",im,dict(procedural=True),t)
    im,t=pure_type(fonts);add("piano-tipografico","Piano solo","Tipografia pura",im,dict(procedural=True),t)
    im,art=optical(fonts);add("dancehall-optico","Dancehall: ritmo","Padrão generativo",im,art)
    im,t,src=photo_lettering(fonts);add("prog-retrato","Progressive metal","Foto real sobre tipografia",im,src,t)
    assert len(entries)==24 and len({e["id"] for e in entries})==24 and sum(len(e["files"]) for e in entries)==48
    # Review actual encoded outputs, not only source master imagery.
    for i in range(0,len(records),6):
        revision.contact(out/f"grupo-{i//6+1:02d}.png",records[i:i+6])
    revision.contact(out/"catalogo.png",records,small=True)
    (out/"manifest.json").write_text(json.dumps(dict(scope="supplemental_visual_only_not_published",previous_approved_assets_changed=False,entries=entries,fonts={k:{x:y for x,y in v.items() if x!="path"} for k,v in fonts.items()}),ensure_ascii=False,indent=2))
    (out/"CREDITOS.txt").write_text("John Petrucci (Dream Theater): MorganaPhotolive, Wacken Open Air 2015, CC0 1.0, https://creativecommons.org/publicdomain/zero/1.0/ — original photo crop, licensed matte, grayscale, composition. Other 20 source artworks originally generated; 3 procedural visual recipes. No Apple artwork used. Font licenses included.\n")
    for j in range(4):
        with Image.open(out/f"grupo-{j+1:02d}.png") as im:
            im.thumbnail((780,780));b=io.BytesIO();im.convert("RGB").save(b,format="JPEG",quality=74,optimize=True)
        enc=base64.b64encode(b.getvalue()).decode()
        for i in range(0,len(enc),3500):print(f"ARIA_STYLE_PREVIEW64_{j+1}",enc[i:i+3500],flush=True)
    print("ARIA_STYLE_COMPLETE concepts=24 assets=48 approved_assets_changed=false",flush=True)
if __name__=="__main__":main()
