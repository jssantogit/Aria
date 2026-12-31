#!/usr/bin/env python3
"""Explore cutout V2: tighter art direction, 1024px segmentation, controlled
alpha, richer monochrome. A tile must not expose abrupt source-photo edges."""
import argparse,hashlib,io,json,tempfile,time
from pathlib import Path
import numpy as np
from scipy import ndimage
from PIL import Image,ImageDraw,ImageOps
import aria_explore_cutout_pilot as prior
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity

ROOT=Path("docs/branding/explore-cutout-v2")
COLORS={
 "jazz":("#008099","#061922","Jazz"),
 "metal":("#C62D40","#240B13","Metal"),
 "k-pop":("#C6377C","#2F1025","K-pop"),
 "vocal jazz":("#217BB1","#0D1A36","Vocal Jazz"),
 "progressive metal":("#AE5839","#25111A","Progressive Metal"),
 "urban contemporary gospel":("#00786F","#122921","Urban Contemporary Gospel"),
}
# Height is intentionally bigger than the tile for many subjects. Preserve
# all heads, crop lower torsos into the boundary instead of floating.
WIDE={
 "jazz":(1.50,.86,.61,.025),
 "metal":(1.22,1.03,.53,-.095),
 "k-pop":(1.29,.99,.59,.015),
 "vocal jazz":(1.40,.95,.65,.02),
 "progressive metal":(1.42,.95,.65,.02),
 "urban contemporary gospel":(1.15,1.08,.55,.01),
}
SQUARE={
 "jazz":(1.16,1.01,.55,.025),
 "metal":(1.02,1.04,.50,-.04),
 "k-pop":(1.10,1.02,.52,.005),
 "vocal jazz":(1.12,1.07,.57,.015),
 "progressive metal":(1.18,1.03,.57,.015),
 "urban contemporary gospel":(1.06,1.13,.55,.015),
}
def load_model(path):
    # Higher-resolution general-use DIS/IS-Net model, not person-only
    # segmentation: saxophone, microphone and other instrument details matter.
    prior.MODEL_URL="https://github.com/danielgatis/rembg/releases/download/v0.0.0/isnet-general-use.onnx"
    prior.MODEL_MD5="fc16ebd8b0c10d971d3513d564d01e29";prior.MODEL_SIZE=178648008
    model,proof=prior.model(path)
    proof.update(architecture="IS-Net DIS general use",source="https://github.com/xuebinqin/DIS",source_license="Apache-2.0 source repository",resolution=1024,normalization="RGB max-normalized; mean .5, std 1 as upstream rembg DisSession")
    return model,proof
def trim(im,alpha):
    ar=np.asarray(alpha)
    coverage=float(ar.mean()/255)
    assert .04<=coverage<=.94,("reject doubtful matte",coverage)
    opaque=ar>=35;labels,n=ndimage.label(opaque)
    counts=np.bincount(labels.ravel());counts[0]=0
    # Only suppress tiny disconnected flecks. Never rank/choose a single
    # largest component, because a band portrait can contain several people.
    cutoff=max(16,round(opaque.sum()*.002))
    keep=counts>=cutoff;keep[0]=False
    clean=keep[labels]
    # Retain low-opacity edge pixels connected to a retained foreground.
    edge=ndimage.binary_dilation(clean,iterations=2)
    matte=Image.fromarray(np.where(edge,ar,0).astype(np.uint8),"L")
    bbox=matte.point(lambda x:255 if x>=35 else 0).getbbox();assert bbox
    x0,y0,x1,y1=bbox;pad=max(2,round(max(im.size)*.0035))
    bbox=(max(0,x0-pad),max(0,y0-pad),min(im.width,x1+pad),min(im.height,y1+pad))
    return im.crop(bbox),matte.crop(bbox),dict(coverage=round(coverage,4),components_kept=int(keep.sum()),bbox=list(bbox),input_size=list(im.size))
def cutout(model,im):
    p=np.asarray(im.convert("RGB").resize((1024,1024),Image.Resampling.LANCZOS),dtype=np.float32)
    p=p/max(float(p.max()),1e-6)-.5;p=np.transpose(p,(2,0,1))[None,:,:,:]
    pred=np.asarray(model.run(None,{model.get_inputs()[0].name:p})[0][0,0],dtype=np.float32)
    assert pred.shape==(1024,1024) and np.isfinite(pred).all()
    ma,mi=float(pred.max()),float(pred.min());assert ma>.5 and ma-mi>.25,"no confident foreground"
    prob=(pred-mi)/(ma-mi)
    # A narrow, continuous alpha transition prevents wide ghosted fringes.
    # No artificial outline, no blurred perimeter, no shadow.
    a=np.clip((prob-.20)/.63,0,1);a=a*a*(3-2*a)
    alpha=Image.fromarray(np.round(a*255).astype(np.uint8),"L").resize(im.size,Image.Resampling.LANCZOS)
    subject,matte,proof=trim(im,alpha);proof["max_probability"]=round(ma,4)
    return subject,matte,proof
def tone(im,matte,bg,dark):
    gray=np.asarray(ImageOps.grayscale(im),dtype=np.float32)
    alpha=np.asarray(matte);valid=gray[alpha>=180];assert valid.size>100
    lo,hi=np.percentile(valid,[1,99]);assert hi-lo>10
    levels=np.clip((gray-lo)/(hi-lo),0,1)
    # Deeper midtones and lower highlights create visible separation from
    # the base color and preserve the photographed expression.
    norm=Image.fromarray(np.round(levels**1.08*255).astype(np.uint8),"L")
    b=v2.rgb(bg);d=v2.rgb(dark);mid=v2.mix(d,b,.31);light=v2.mix(d,b,.86)
    p=ImageOps.colorize(norm,black=d,mid=mid,white=light).convert("RGBA");p.putalpha(matte);return p
def compose(subject,bg,tag,size):
    w,h=size;ratio,cap,center,top=(WIDE if w>h else SQUARE)[tag]
    scale=min(w*cap/subject.width,h*ratio/subject.height)
    def resized(s):return subject.resize((max(1,round(subject.width*s)),max(1,round(subject.height*s))),Image.Resampling.LANCZOS)
    s=resized(scale)
    def geometry(p):
        # A short, wide group always sits on the lower boundary; a tall
        # subject starts near the top and naturally extends below the tile.
        y=min(round(h*top),h-p.height) if p.height<h else round(h*top)
        if y+p.height<h:y=h-p.height
        x=round(w*center-p.width/2)
        if p.width<=w:x=max(0,min(w-p.width,x))
        else:x=max(w-p.width,min(0,x))
        return x,y
    def edges(p,y):
        a=np.asarray(p.getchannel("A"));lo=max(0,-y);hi=min(p.height,h-y)
        if hi<=lo:return False,False
        # Matte bordering the source image can have a straight truncation.
        # If that edge is actually in the visible frame, place it outside.
        cut=max(8,round(h*.018))
        return int((a[lo:hi,0]>180).sum())>=cut,int((a[lo:hi,-1]>180).sum())>=cut
    x,y=geometry(s);left,right=edges(s,y)
    if left and right and s.width<w:
        s=resized(w/subject.width);x,y=geometry(s);left,right=edges(s,y)
    if left and x>0:x=0
    if right and x+s.width<w:x=w-s.width
    if left and right:
        assert s.width>=w
        x=max(w-s.width,min(0,x))
    assert y+s.height>=h,"no exposed bottom cutoff"
    assert not(left and x>0) and not(right and x+s.width<w),"no exposed hard photo boundary"
    im=Image.new("RGB",size,bg);im.paste(s,(x,y),s)
    return im,dict(subject_bounds=[x,y,x+s.width,y+s.height],hard_left_edge_outside=not left or x<=0,hard_right_edge_outside=not right or x+s.width>=w,bottom_flush_or_clipped=True,solid_background=bg)
def fallback(model):
    path=ROOT/"choir-art.png"
    with Image.open(path) as raw:
        rgba=raw.convert("RGBA");alpha=rgba.getchannel("A");im=rgba.convert("RGB")
    im.thumbnail((1600,1600),Image.Resampling.LANCZOS);alpha=alpha.resize(im.size,Image.Resampling.LANCZOS)
    # Use native alpha if it is meaningful. If the illustration has a
    # flattened backdrop, segment the original drawing instead of leaving a
    # rectangular patch against the solid background.
    transparent=float((np.asarray(alpha)<20).mean())
    if .025<transparent<.90:
        subject,matte,proof=trim(im,alpha);kind="native_illustration_alpha"
    else:
        subject,matte,proof=cutout(model,im);kind="illustration_segmentation"
    return subject,matte,dict(original_illustration=str(path),sha256=v5.sha(path.read_bytes()),artist=None,representation="anonymous original choir art, no claimed artist",method=kind,matte=proof)
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    sources=prior.pinned_sources();entries=[];wide=[];square=[];debug=[]
    with tempfile.TemporaryDirectory() as td:
        model,model_proof=load_model(Path(td)/"isnet-general-use.onnx")
        for tag,(bg,dark,title) in COLORS.items():
            id=tag.replace(" ","-")
            if tag in sources:
                e=sources[tag];im,credit=diversity.fetch_photo(e["source"]);assert credit["sha256"]==e["source"]["sha256"]
                im.thumbnail((1600,1600),Image.Resampling.LANCZOS)
                subject,matte,proof=cutout(model,im)
                credit["changes"]="high-resolution foreground alpha segmentation, tonal mapping on a uniform backdrop, natural crop; no outline or shadow"
                source=dict(artist=e["artist"],credit=credit,mask=proof,membership="representative art concept, signed taxonomy membership not asserted")
                time.sleep(3)
            else:
                subject,matte,source=fallback(model);im=subject
            colored=tone(subject,matte,bg,dark)
            w,wp=compose(colored,bg,tag,(1280,720));q,qp=compose(colored,bg,tag,(1024,1024))
            wl,wc=prior.labeled(w,title);ql,qc=prior.labeled(q,title)
            wide.append((title,wl));square.append((title,ql))
            matte.save(a.out/(id+"-mask.png"),optimize=True)
            debug.append((title,im,matte,w))
            entries.append(dict(tag=tag,title=title,source=source,landscape=wp,square=qp,assets=[prior.save(w,a.out,id+"-explore-1280x720"),prior.save(q,a.out,id+"-relation-1024x1024")],label_contrast=[wc,qc],mask_sha256=v5.sha((a.out/(id+"-mask.png")).read_bytes()),embedded_title=False,embedded_logo=False,outline=False,shadow=False,scrim=False))
            print("ARIA_EXPLORE_V2",tag,json.dumps(dict(wide=wp["subject_bounds"],square=qp["subject_bounds"],label_contrast=[wc,qc],photo=tag in sources)),flush=True)
    prior.preview(a.out/"explorar.png",wide,True);prior.preview(a.out/"subgeneros.png",square,False)
    # Mask inspections are diagnostic only, not the user-facing tile.
    sheet=Image.new("RGB",(1100,40+len(debug)*244),"#0C0C0C");d=ImageDraw.Draw(sheet)
    for i,(title,orig,matte,card) in enumerate(debug):
        y=20+i*244;d.text((24,y),title,font=v2.font(title,20,True),fill="white")
        for x,asset in [(24,orig),(315,matte.convert("RGB")),(605,card)]:
            p=ImageOps.contain(asset,(260 if x<605 else 470,194),Image.Resampling.LANCZOS);sheet.paste(p,(x,y+32))
    sheet.save(a.out/"recortes.png",optimize=True)
    assert len(entries)==6 and all(e["landscape"]["bottom_flush_or_clipped"] and e["square"]["bottom_flush_or_clipped"] for e in entries)
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="explore_solid_subject_cutout_v2_visual_pilot_not_published",model=model_proof,entries=entries,search_portraits_unchanged=True),ensure_ascii=False,indent=2))
    (a.out/"CRÉDITOS.txt").write_text("\n".join(f"{e['tag']}: {e['source']['credit']['credit']} | {e['source']['credit']['license']} | {e['source']['credit']['source']} | {e['source']['credit']['license_url']} | {e['source']['credit']['changes']}" for e in entries if "credit" in e["source"]),encoding="utf-8")
    print("ARIA_EXPLORE_V2_COMPLETE photo_subjects=5 illustrated_fallback=1 assets=12",flush=True)
if __name__=="__main__":main()
