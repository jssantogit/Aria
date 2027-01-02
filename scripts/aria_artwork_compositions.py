"""Render distinct directions for the same identity. Keep masters immutable."""
import base64, io, json, math
from itertools import combinations
from pathlib import Path
import numpy as np
from PIL import Image,ImageDraw
from aria_authorial_artwork_render import inputs, index, original, jazz, typography
from aria_artwork_diversity import select_shelf, series, color_key
from aria_index_paged_catalog import enc,sha
from aria_source_index import require
import aria_editorial_cover_v2 as branding

LAYOUTS={
    ("jazz","genre_year"):("genre-year","piano-jazz","jazz-amanhecer","jazz-cafe"),
    ("metal","genre_decade"):("genre-decade",),
    ("jazz","genre_panorama"):("jazz-atual","jazz-cafe","jazz-instrumental","jazz-amanhecer"),
    ("jazz","genre_discovery"):("jazz-fronteiras","jazz-tranquilo","jazz-improviso","piano-jazz"),
}
# Canonical layout IDs travel across recipes: reusing a drawing does not
# create a new composition merely because the role or type has changed.
def options(row):
    tag=base64.urlsafe_b64decode(row["genre_segment"]+"==").decode()
    return () if row["asset"] else LAYOUTS.get((tag,row["role"]),())

def edge_map(im):
    # Occupancy by direction in a 16 x 16 grid, before lettering and brand.
    # Rank normalization removes contrast scale. Ignore weak paper texture.
    a=np.asarray(im.convert("RGB").resize((256,256)),dtype=float)
    parts=[]
    for axis in (0,1):
        g=np.abs(np.diff(a,axis=axis,append=np.take(a,[-1],axis=axis))).max(axis=2)
        cutoff=max(2.,np.percentile(g,91))
        parts.append((g>=cutoff).reshape(16,16,16,16).sum(axis=(1,3)).ravel())
    vec=np.concatenate(parts);return vec/max(1,np.linalg.norm(vec))

def separation(a,b):
    return float(np.linalg.norm(a-b))

def amp():
    # Cropped British-style stage amplifier with woven grille and knurled
    # controls. Render at double resolution for the small tick marks.
    im=Image.new("RGB",(2048,2048),"#121519");d=ImageDraw.Draw(im)
    for y in range(0,2048,15):
        for x in range(-10,2048,24):
            x+=12*((y//15)%2)
            d.rounded_rectangle((x,y,x+15,y+8),radius=3,fill="#393838")
            d.line((x+2,y,x+12,y),fill="#59534a",width=2)
    for y in (335,1230):
        d.rectangle((0,y,2048,y+38),fill="#0a0c0d")
        d.line((0,y+8,2048,y+8),fill="#a99166",width=5)
    d.rectangle((0,373,2048,1229),fill="#bd985d")
    for y in range(373,1230,5):
        d.line((0,y,2048,y),fill="#caa872",width=2)
    for cx,angle in zip((30,692,1354,2016),(45,95,152,218)):
        cy=800
        for n in range(31):
            a=math.radians(135+9*n)
            def point(r):return (cx+r*math.cos(a),cy+r*math.sin(a))
            d.line([point(257),point(312 if n%3==0 else 283)],fill="#312514",width=8)
        for radius,col in ((238,"#695235"),(224,"#101318"),(209,"#353537"),(187,"#11151b"),(132,"#786042"),(121,"#f0cd86")):
            d.ellipse((cx-radius,cy-radius,cx+radius,cy+radius),fill=col)
        for n in range(60):
            a=math.radians(n*6);d.line([point(192),point(207)],fill="#11151b",width=7)
        a=math.radians(135+angle);d.line([point(131),point(218)],fill="#faf1d7",width=17)
    return im.resize((1024,1024),Image.Resampling.LANCZOS)

def fretboard():
    # Full-bleed screen print, widening fingerboard and logarithmic fret spacing.
    im=Image.new("RGB",(2048,2048),"#F5D875");d=ImageDraw.Draw(im)
    d.ellipse((820,530,2360,2070),fill="#CF4326")
    def xy(u,t):
        return (int(2440-2220*t+u*(230+345*t)),int(320+1900*t+u*(260+310*t)))
    def strip(a,b,c,d0,ink):
        d.polygon([xy(a,c),xy(a,d0),xy(b,d0),xy(b,c)],fill=ink)
    strip(-1.06,1.06,-.4,1.4,"#B63822")
    strip(-1,1,-.4,1.4,"#171B26")
    prev=-.22
    for n in range(13):
        t=prev+.063*(1.125**n)
        if n in (3,5,7,9,12):
            for u in ((-.35,.35) if n==12 else (0,)):
                x,y=xy(u,(t+prev)/2);r=14+n
                d.ellipse((x-r,y-r,x+r,y+r),fill="#ECE2C1")
        strip(-1,1,t,t+.007,"#928878")
        prev=t
    for j in range(6):
        u=-.8+.32*j
        d.line([xy(u,-.4),xy(u,1.4)],fill="#F7ECCF",width=4+j*2)
    return im.resize((1024,1024),Image.Resampling.LANCZOS)

def draw(row,design,fonts):
    require(design in options(row),"foreign design")
    p=row["period"];proof=[];background=[]
    def txt(im,label,font,*args,**kwargs):
        if not background:background.append(im.copy())
        t=jazz.type_art(im,label,fonts[font],*args,**kwargs);proof.append(t);return t
    if design=="genre-year":
        im,_,_=original.jazz_year(txt,p)
    elif design=="genre-decade":
        im,_=original.metal_decade(txt,p)
    elif design=="metal-fretboard":
        im=fretboard()
        txt(im,"METAL","border",[(42,60,495,162)],166,96,(typography.BLACK,))
        txt(im,"Anos "+(str(p)[-2:] if 1950<=p<2000 else str(p)),"strong",[(46,246,440,110),(46,242,382,96)],101,44,(typography.BLACK,))
    elif design in ("metal-amplifier","genre-progressive-metal"):
        era="Anos "+(str(p)[-2:] if 1950<=p<2000 else str(p))
        if design=="metal-amplifier":
            im=amp()
            txt(im,"METAL","headline",[(50,649,928,194)],204,110,(typography.WHITE,),"center")
            txt(im,era,"strong",[(50,852,928,120)],107,65,(typography.WHITE,),"center")
        else:
            im,_=typography.plate("plates-a.png",1)
            txt(im,"Metal\n"+era,"neutral",[(46,630,595,342),(44,691,570,288),(45,761,520,218)],105,62)
    else:
        group,q={"piano-jazz":("a",3),"jazz-amanhecer":("a",2),"jazz-atual":("b",0),
             "jazz-fronteiras":("b",1),"jazz-cafe":("b",2),"jazz-instrumental":("b",3),
             "jazz-tranquilo":("a",0),"jazz-improviso":("a",1)}[design]
        im,_=jazz.plate(f"jazz-plates-{group}.png",q);background.append(im.copy())
        if design=="piano-jazz":
            proof.append(jazz.vertical(im,(f"JAZZ EM {p}" if p else "DESCOBERTAS DE JAZZ"),fonts["piano"]))
        elif design=="jazz-amanhecer":
            txt(im,(f"Jazz em\n{p}" if p else "Panorama\nde Jazz"),"morning",[(45,45,660,308),(45,80,620,230),(68,112,580,214)],148,70,(typography.BLACK,))
        elif design=="jazz-atual":
            txt(im,"JAZZ","headline",[(78,286,910,330),(108,330,840,282),(132,375,800,253)],340,170,(typography.WHITE,),"center")
            txt(im,"panorama","headline",[(555,815,420,137),(445,866,520,100),(590,860,380,110)],100,44,(typography.BLACK,),"center")
        elif design=="jazz-cafe":
            txt(im,(f"JAZZ EM {p}" if p else "PANORAMA DE JAZZ"),"cafe",[(126,708,772,145),(110,756,804,122),(110,810,804,114)],87,46,(typography.BLACK,),"center")
        elif design=="jazz-fronteiras":
            txt(im,"JAZZ","border",[(43,70,545,160),(46,95,500,125)],130,86,(typography.BLACK,))
            txt(im,"DESCOBERTAS","border",[(45,340,910,140),(42,388,870,116),(42,405,840,110)],115,65,(typography.WHITE,))
        elif design=="jazz-tranquilo":
            txt(im,"Jazz\nDescobertas","hand",[(563,206,420,338),(566,305,420,290),(580,374,403,245)],148,62,(typography.BLACK,))
    mark=jazz.mark(im)
    require(mark.get("brand_revision")==branding.BRAND_REVISION,"brand revision")
    for a,b in combinations(proof+[mark],2):
        x,y,u,v=a["bounds"];i,j,k,l=b["bounds"]
        require(u<=i or k<=x or v<=j or l<=y,"collision "+design)
    require(min(t["contrast"] for t in proof+[mark])>=4.5,"contrast")
    return im,edge_map(background[0]),proof,mark

def main():
    out=Path("composition-review");out.mkdir()
    recipes,refs,fonts=inputs(out)
    idx=index(recipes)
    groups=[("jazz","genre_year",1958,"Jazz em 1958"),("metal","genre_decade",1990,"Metal · Anos 90"),
            ("jazz","genre_panorama",None,"Panorama de Jazz"),("jazz","genre_discovery",None,"Descobertas de Jazz")]
    records=[];scores=[];samples=[]
    for tag,role,period,title in groups:
        row=idx[tag,role,period];edges=[];images=[]
        work=[(row,d) for d in options(row)]
        if series(row):
            work=[(r,"genre-decade") for (g,k,y),r in sorted(idx.items(),key=lambda item:abs((item[0][2] or 0)-1990))
                  if g==tag and k==role][:4]
            work.sort(key=lambda pair:pair[0]["period"])
            title="Metal · Décadas"
        for row,design in work:
            print("RENDER",design,flush=True)
            im,edge,t,m=draw(row,design,fonts)
            files=original.save(im,out,row["identity"]["id"]+"-"+design)
            with Image.open(out/files[0]["path"]) as decoded:images.append(decoded.convert("RGB"))
            records.append(dict(id=row["identity"]["id"],color_key=color_key(row),design=design,files=files,text=t,logo=m))
            edges.append(edge)
        require(len(edges)==4,"four options")
        if series(row):
            require(all(separation(edges[0],e)==0 for e in edges),"series background drift")
            require(len({e["color_key"] for e in records[-4:]})==1,"different color keys")
            # Sample the actual decoded WebPs away from lettering and diagonal.
            for xy in ((300,70),(650,620)):
                require(all(max(abs(u-v) for u,v in zip(images[0].getpixel(xy),img.getpixel(xy)))<=3
                            for img in images),"decoded palette drift")
        for a,b in ([] if series(row) else combinations(edges,2)):
            score=separation(a,b);scores.append(round(score,4))
            require(score>.32,"near-duplicate composition "+title)
        samples.append((title,images))
    # A recolor and a duplicate are negative controls. Lettering is excluded.
    test=original.square("#101010");ImageDraw.Draw(test).ellipse((84,163,800,902),fill="#efefef")
    require(separation(edge_map(test),edge_map(test.point(lambda v:255-v)))<.32,"recolor counted")
    rows=sorted(recipes.values(),key=lambda r:(r["genre_segment"],r["role"],r["period"] or 0))
    candidates={r["identity"]["id"]:options(r) for r in rows if options(r)}
    checked=0;report={}
    for tag,role,_,_ in groups:
        seq=[r for r in rows if r["genre_segment"]==base64.urlsafe_b64encode(tag.encode()).decode().rstrip("=") and r["role"]==role]
        for order in (seq,seq[::-1]):
            plan=select_shelf(order,candidates)
            require(plan==select_shelf(order,candidates),"unstable")
            for i,item in enumerate(plan):
                if series(order[i]):
                    require(item["composition"]==series(order[i]) and not item.get("conflict"),"series drift")
                else:
                    require(item["composition"] and item["composition"] not in [a["composition"] for a in plan[max(0,i-2):i]],"neighbor repeat")
                if order[i]["asset"]:require(item["composition"]==order[i]["asset"]["concept"],"master changed")
            layouts=[v["composition"] for v in plan]
            if len(plan)>=6 and not series(order[0]):
                require(len(set(layouts))>=min(4,len(plan)//2),"insufficient variety in sequence")
                for cycle in (3,4):
                    if len(plan)>=cycle*2:
                        require(any(a!=b for a,b in zip(layouts,layouts[cycle:])),"fixed rotation")
            checked+=len(plan)
        report[tag+"/"+role]=len(seq)
    # Include other verified variants in a separate integrated replay.
    from aria_artwork_diversity import REPLAY,archive
    from collections import Counter
    with archive(REPLAY,64*1024**2) as z:
        for entry in json.loads(z.read("manifest.json"))["entries"]:
            r=entry["recipe"]
            if r is not None:
                cid=r["identity"]["id"]
                require(recipes[cid]==r,"foreign pilot")
                candidates.setdefault(cid,(series(r) or entry["control"],))
    full=select_shelf(rows,candidates)
    counts=dict(Counter(v["state"] for v in full))
    require(counts.get("needs_alternate",0)==0 and counts["master"]==6,"unresolved composition conflict")
    require(not any(x.get("conflict") for x in full),"pinned conflict")
    (out/"selection.json").write_bytes(enc(dict(counts=counts,choices=[x for x in full if x["composition"]])))
    print("INTEGRATED",counts)
    for size in (240,120):
        w=size+20;h=size+58
        sheet=Image.new("RGB",(4*w,4*h),"#121315");d=ImageDraw.Draw(sheet)
        for i,(title,pics) in enumerate(samples):
            d.text((10,h*i+7),title,font=typography.font(fonts["neutral"],19),fill="white")
            for j,im in enumerate(pics):sheet.paste(im.resize((size,size),Image.Resampling.LANCZOS),(10+j*w,i*h+40))
        sheet.save(out/f"variantes-{size}.png")
        if size==240:
            buf=io.BytesIO();sheet.save(buf,"JPEG",quality=90)
            s=base64.b64encode(buf.getvalue()).decode()
            for i in range(0,len(s),3200):print("ARIA_PAIR64",s[i:i+3200],flush=True)
    require(len({f["sha256"] for e in records for f in e["files"]})==32,"duplicate WebP")
    for e in records:
        for f in e["files"]:
            require(sha((out/f["path"]).read_bytes())==f["sha256"],"overwritten variant")
    (out/"manifest.json").write_bytes(enc(dict(entries=records,distances=scores,series=report,state="review",brand_revision=branding.BRAND_REVISION)))
    print("ARIA_FAMILY",report,"checks",checked,"min_distance",min(scores))

if __name__=="__main__":main()
