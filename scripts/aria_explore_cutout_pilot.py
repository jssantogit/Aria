#!/usr/bin/env python3
"""Bounded Explore visual pilot: real licensed artist cutouts on solid
genre colors. Metadata covers contain no title/brand. No catalog changes."""
import argparse,hashlib,io,json,subprocess,tempfile,time,urllib.parse,urllib.request,zipfile
from pathlib import Path
import numpy as np
import onnxruntime as ort
from PIL import Image,ImageDraw,ImageOps,ImageFilter
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity

PIN=(52218129946,"e0b8e5b8c0f19b0a81e18a1b923e0b8b0bf99649",18018992882,"4a26cfe05132b3a4d9d9ee0220776316f2d91c747fa09d847c3de0a79807cb08")
MODEL_URL="https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2net.onnx"
MODEL_MD5="60024c5c889badc19c04ad937298a77b"
MODEL_SIZE=175997641
# Saturated but contrast-safe solid color per canonical taxonomy tag. All
# foreground highlights remain at or darker than the underlying color.
COLORS={
 "jazz":("#007C92","#072B38",.63,"Jazz"),
 "metal":("#A52B3D","#39151D",.58,"Metal"),
 "k-pop":("#B52C70","#401530",.58,"K-pop"),
 "vocal jazz":("#246FA9","#142C50",.62,"Vocal Jazz"),
 "progressive metal":("#965239","#321B24",.62,"Progressive Metal"),
 "urban contemporary gospel":("#086F78","#143638",.62,"Urban Contemporary Gospel"),
}
def pinned_sources():
    run,head,aid,digest=PIN
    def gh(p):return subprocess.check_output(["gh","api",p])
    r=json.loads(gh(f"repos/{v5.REPO}/actions/runs/{run}"));a=json.loads(gh(f"repos/{v5.REPO}/actions/artifacts/{aid}"))
    assert r["head_sha"]==head and r["conclusion"]=="success"
    assert a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==head and a["digest"]=="sha256:"+digest and not a["expired"]
    raw=gh(f"repos/{v5.REPO}/actions/artifacts/{aid}/zip");assert len(raw)<20*1024**2 and v5.sha(raw)==digest
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        m=json.loads(z.read("categorias/manifest.json"));assert m["scope"]=="not_published_taxonomy_portrait_pilot"
        entries={e["tag"]:e for e in m["entries"]};assert set(entries)==set(COLORS)-{"urban contemporary gospel"}
        return entries
def model(path):
    h=hashlib.md5();s=hashlib.sha256();n=0
    request=urllib.request.Request(MODEL_URL,headers={"User-Agent":"Aria-Explore-Cutout-Pilot/1.0"})
    with urllib.request.urlopen(request,timeout=90) as r,path.open("wb") as f:
        host=urllib.parse.urlparse(r.geturl()).hostname
        assert host and (host=="github.com" or host.endswith(".githubusercontent.com"))
        while block:=r.read(1024**2):
            n+=len(block);assert n<=MODEL_SIZE;h.update(block);s.update(block);f.write(block)
    assert n==MODEL_SIZE and h.hexdigest()==MODEL_MD5,"upstream model size/checksum"
    opts=ort.SessionOptions();opts.intra_op_num_threads=4;opts.inter_op_num_threads=1
    return ort.InferenceSession(str(path),sess_options=opts,providers=["CPUExecutionProvider"]),dict(url=MODEL_URL,bytes=n,upstream_md5=MODEL_MD5,observed_sha256=s.hexdigest(),architecture="U2-Net",source="https://github.com/xuebinqin/U-2-Net",source_license="Apache-2.0 source repository",weight_distribution="upstream rembg release; not redistributed in artifact",inference="local CI CPU")
def cutout(ort_session,im):
    p=np.asarray(im.convert("RGB").resize((320,320),Image.Resampling.LANCZOS),dtype=np.float32)
    p=p/max(float(p.max()),1e-6);p=(p-np.array([.485,.456,.406],dtype=np.float32))/np.array([.229,.224,.225],dtype=np.float32)
    p=np.transpose(p,(2,0,1))[None,:,:,:]
    pred=np.asarray(ort_session.run(None,{ort_session.get_inputs()[0].name:p})[0][0,0],dtype=np.float32)
    assert pred.shape==(320,320) and np.isfinite(pred).all()
    ma,mi=float(pred.max()),float(pred.min())
    assert ma>.5 and ma-mi>.25,"no confident foreground"
    prob=(pred-mi)/(ma-mi)
    # Soft boundaries rather than a harsh polygon or invented outline.
    matte=Image.fromarray(np.round(np.clip((prob-.12)/.78,0,1)*255).astype(np.uint8),"L").resize(im.size,Image.Resampling.LANCZOS)
    coverage=float(np.asarray(matte,dtype=np.float32).mean()/255)
    assert .04<=coverage<=.94,("reject doubtful matte",coverage)
    bbox=matte.point(lambda x:255 if x>=35 else 0).getbbox();assert bbox
    margin=max(3,round(max(im.size)*.006));x0,y0,x1,y1=bbox
    bbox=(max(0,x0-margin),max(0,y0-margin),min(im.width,x1+margin),min(im.height,y1+margin))
    return im.crop(bbox),matte.crop(bbox),dict(coverage=round(coverage,4),bbox=list(bbox),input_size=list(im.size),max_probability=round(ma,4))
def tone(subject,matte,bg,dark):
    gray=np.asarray(ImageOps.grayscale(subject),dtype=np.float32)
    alpha=np.asarray(matte)
    foreground=gray[alpha>=180];assert foreground.size>100
    lo,hi=np.percentile(foreground,[2,98]);assert hi-lo>10
    norm=Image.fromarray(np.round(np.clip((gray-lo)/(hi-lo),0,1)*255).astype(np.uint8),"L")
    b=v2.rgb(bg);d=v2.rgb(dark)
    mid=v2.mix(d,b,.65);light=v2.mix(d,b,.96)
    # Foreground pixels are shades of the single solid base hue; edges
    # alpha-blend onto that same uninterrupted color.
    im=ImageOps.colorize(norm,black=d,mid=mid,white=light).convert("RGBA")
    im.putalpha(matte)
    return im
def compose(subject,bg,center,size,group):
    w,h=size;im=Image.new("RGB",size,bg)
    # Keep all subjects' heads inside the tile. Bottom can meet the edge,
    # but don't enlarge/crop a band into a single face.
    maxh=round(h*.96);maxw=round(w*(.91 if group else .80))
    scale=min(maxw/subject.width,maxh/subject.height)
    s=subject.resize((max(1,round(subject.width*scale)),max(1,round(subject.height*scale))),Image.Resampling.LANCZOS)
    x=round(w*center-s.width/2);x=min(w-s.width,max(0,x))
    y=h-s.height
    im.paste(s,(x,y),s)
    return im,dict(subject_bounds=[x,y,x+s.width,y+s.height],background=bg)
def illustrated_fallback(size,bg,dark):
    # Deliberate original nonfigurative/anonymous chorus silhouette, not an
    # alleged artist portrait or spinner. Integrated on solid tonal field.
    im=Image.new("RGB",size,bg);w,h=size;d=ImageDraw.Draw(im)
    for k,(cx,cy,r) in enumerate([(.44,.33,.105),(.62,.24,.125),(.78,.36,.095)]):
        x,y,rad=w*cx,h*cy,h*r
        shade=v2.mix(v2.rgb(dark),v2.rgb(bg),.14+.11*k)
        d.ellipse((x-rad,y-rad,x+rad,y+rad),fill=shade)
        d.ellipse((x-rad*1.7,y+rad*.65,x+rad*1.7,h*1.14),fill=shade)
    # Three speech/song curves as restrained illustrated sound, consistent
    # with the silhouettes and distinct from any loading indicator.
    for j in range(3):
        d.arc((round(w*.71),round(h*(.08+j*.07)),round(w*(.85+j*.04)),round(h*(.31+j*.11))),205,310,fill=v2.mix(v2.rgb(dark),v2.rgb(bg),.48),width=max(3,round(h*.012)))
    return im
def save(im,out,name):
    b=io.BytesIO();im.save(b,format="WEBP",quality=92,method=6,exact=True)
    raw=b.getvalue();assert 0<len(raw)<750000
    with Image.open(io.BytesIO(raw)) as q:assert q.size==im.size and q.format=="WEBP"
    name+=".webp";(out/name).write_bytes(raw);return dict(path=name,sha256=v5.sha(raw),bytes=len(raw),size=list(im.size))
def labeled(im,title):
    # Preview only. The stored artwork remains title-free. The real UI
    # renders this label once, not burnt into the tile.
    p=im.copy();d=ImageDraw.Draw(p);w,h=p.size
    for size in range(round(w*.092),round(w*.051),-2):
        f=v2.font(title,size,True);words=title.split();lines=[];line=""
        for word in words:
            phrase=(line+" "+word).strip()
            if d.textlength(phrase,font=f)<=w*.91:line=phrase
            else:
                if line:lines.append(line)
                line=word
        if line:lines.append(line)
        if len(lines)>2 or any(d.textlength(x,font=f)>w*.91 for x in lines):continue
        text="\n".join(lines);box=d.multiline_textbbox((0,0),text,font=f,spacing=round(size*.02))
        import math
        box=(math.floor(box[0]),math.floor(box[1]),math.ceil(box[2]),math.ceil(box[3]))
        tw,th=box[2]-box[0],box[3]-box[1]
        if th>h*.46:continue
        m=Image.new("L",(tw,th));ImageDraw.Draw(m).multiline_text((-box[0],-box[1]),text,font=f,fill=255,spacing=round(size*.02))
        x=round(w*.055);y=h-round(h*.095)-th
        c=v5.measured(p,m,x,y,v5.WHITE)
        if c<4.5:continue
        p.paste(Image.new("RGB",m.size,"white"),(x,y),m);return p,round(c,3)
    raise AssertionError(("preview title contrast",title))
def preview(path,records,wide):
    w=900;pad=35;gap=24;cardw=(w-2*pad-gap)//2;cardh=round(cardw*9/16) if wide else cardw
    sheet=Image.new("RGB",(w,pad*2+((len(records)+1)//2)*(cardh+gap)-gap),"#050505")
    for i,(title,im) in enumerate(records):
        p=im.resize((cardw,cardh),Image.Resampling.LANCZOS);mask=Image.new("L",p.size)
        ImageDraw.Draw(mask).rounded_rectangle((0,0,cardw-1,cardh-1),radius=round(cardw*.07),fill=255)
        sheet.paste(p,(pad+(i%2)*(cardw+gap),pad+(i//2)*(cardh+gap)),mask)
    sheet.save(path,optimize=True)
def main():
    ap=argparse.ArgumentParser();ap.add_argument("--out",type=Path,required=True);a=ap.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    sources=pinned_sources();entries=[];wide=[];squared=[];debug=[]
    with tempfile.TemporaryDirectory() as td:
        ort_session,model_proof=model(Path(td)/"u2net.onnx")
        for tag,(bg,dark,center,title) in COLORS.items():
            id=tag.replace(" ","-")
            if tag in sources:
                e=sources[tag];im,credit=diversity.fetch_photo(e["source"]);assert credit["sha256"]==e["source"]["sha256"]
                im.thumbnail((1600,1600),Image.Resampling.LANCZOS)
                subject,matte,proof=cutout(ort_session,im)
                tint=tone(subject,matte,bg,dark);group=tag in ("metal","k-pop")
                w,wp=compose(tint,bg,center,(1280,720),group)
                q,qp=compose(tint,bg,.55,(1024,1024),group)
                credit["changes"]="AI foreground mask, crop/resize and tonal mapped foreground onto a solid color; no fabricated likeness; no title or logo"
                # Store reviewed crop alpha separately as a reusable mask,
                # not a false proof of correct subject isolation.
                matte.save(a.out/(id+"-mask.png"),optimize=True)
                source=dict(credit=credit,artist=e["artist"],mask=proof,mask_sha256=v5.sha((a.out/(id+"-mask.png")).read_bytes()),mask_file=id+"-mask.png",membership="representative visual concept; exact signed genre association required before deployment")
                debug.append((title,im,matte,subject,w))
                time.sleep(3)
            else:
                w=illustrated_fallback((1280,720),bg,dark);q=illustrated_fallback((1024,1024),bg,dark)
                wp=qp=dict(background=bg,original="anonymous chorus silhouette, no artist or photo claim")
                source=dict(original_illustration=True,artist=None)
            # Contrast checked against actual label samples, not a shadow.
            wl,wc=labeled(w,title);ql,qc=labeled(q,title)
            wide.append((title,wl));squared.append((title,ql))
            e=dict(tag=tag,title=title,kind="genre" if tag in ("jazz","metal","k-pop") else "subgenre",source=source,landscape=wp,square=qp,assets=[save(w,a.out,id+"-explore-1280x720"),save(q,a.out,id+"-relation-1024x1024")],preview_label_contrast=[wc,qc],embedded_title=False,embedded_logo=False,source_background_removed=tag in sources,shadow=False,scrim=False)
            entries.append(e)
            print("ARIA_EXPLORE_CUTOUT",tag,json.dumps(dict(mask=source.get("mask",{}).get("coverage"),label_contrast=[wc,qc],source_background_removed=e["source_background_removed"])),flush=True)
    preview(a.out/"explorar.png",wide,True);preview(a.out/"subgeneros.png",squared,False)
    # Diagnostics: original image, exact retained alpha, and rendered cutout on
    # flat field, so visual review catches clipped faces or lost instruments.
    w=1100;rh=244;diag=Image.new("RGB",(w,40+rh*len(debug)),"#0C0C0C");d=ImageDraw.Draw(diag)
    for i,(title,orig,matte,subject,card) in enumerate(debug):
        y=20+i*rh;d.text((24,y),title,font=v2.font(title,20,True),fill="white")
        for x,asset in [(24,orig),(315,matte.convert("RGB")),(605,card)]:
            p=ImageOps.contain(asset,(260 if x<605 else 470,194),Image.Resampling.LANCZOS);diag.paste(p,(x,y+32))
    diag.save(a.out/"recortes.png",optimize=True)
    assert len(entries)==6 and sum(e["source_background_removed"] for e in entries)==5
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="explore_solid_subject_cutout_visual_pilot_not_published",model=model_proof,entries=entries,source_artifact=PIN,search_square_approved_art_unchanged=True),ensure_ascii=False,indent=2))
    (a.out/"CRÉDITOS.txt").write_text("\n".join(f"{e['tag']}: {e['source']['credit']['credit']} | {e['source']['credit']['license']} | {e['source']['credit']['source']} | {e['source']['credit']['license_url']} | {e['source']['credit']['changes']}" for e in entries if e["source_background_removed"]),encoding="utf-8")
    print("ARIA_EXPLORE_CUTOUT_COMPLETE photo_subjects=5 fallback=1 assets=12",flush=True)
if __name__=="__main__":main()
