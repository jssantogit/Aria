#!/usr/bin/env python3
"""Explore V3: source-aware art direction with head-safe placement and
high-contrast photographic toning. Pilot only; manual annotations apply
only to the exact reviewed photos, never to an arbitrary artist image."""
import argparse,base64,hashlib,io,json,math,tempfile,time
from pathlib import Path
import numpy as np
from PIL import Image,ImageDraw,ImageOps,ImageFilter
import aria_explore_cutout_pilot as earlier
import aria_explore_cutout_v2 as v2cut
import aria_editorial_cover_v2 as colors
import aria_editorial_cover_v5 as measure
import aria_editorial_diversity_pilot as photo_io

# Two visually inspected photo replacements. The Sarah file page gives
# current revision and dimensions; source hash is checked against Wikimedia
# imageinfo when available, otherwise recorded as observed (not fabricated).
REPLACEMENT={
 "vocal jazz":("Sarah Vaughan",dict(filename="Sarah Vaughan performing, 1986.jpg",timestamp="2023-10-24T16:37",dimensions=[3862,2590],credit="Aurelio Jose Barrera, Los Angeles Times Photographic Collection, UCLA Library",license="CC BY 4.0",license_url="https://creativecommons.org/licenses/by/4.0/")),
 "progressive metal":("John Petrucci (Dream Theater)",dict(filename="Dream Theater (27153401432).jpg",sha1="fdf377efd104c90097e9f1e01d5523cc2e77cf77",size=2354707,dimensions=[2000,1397],credit="MorganaPhotolive, Wacken Open Air 2015",license="CC0 1.0",license_url="https://creativecommons.org/publicdomain/zero/1.0/")),
}
# Exact normalized reviewed head bounds; TWICE uses the nine published
# image annotations in Wikimedia Commons (x, y, width, height / 1038x811).
# Boxes guide framing, not facial recognition or inferred identities.
TWICE_HEADS=[(108,12,188,167),(430,24,169,173),(660,18,172,176),(154,162,173,185),(478,191,165,200),(771,153,196,214),(119,356,215,249),(532,367,187,200),(784,351,194,211)]
HEADS={
 "jazz":[(.482,.143,.679,.357)],
 "metal":[(.244,.34,.335,.50),(.394,.34,.514,.53),(.543,.36,.618,.52),(.659,.265,.748,.44)],
 "k-pop":[(x/1038,y/811,(x+w)/1038,(y+h)/811) for x,y,w,h in TWICE_HEADS],
 "vocal jazz":[(.31,.045,.575,.445)],
 "progressive metal":[(.30,.025,.595,.47)],
 "urban contemporary gospel":[],
}
# The brighter base remains white-label contrast safe. Foregrounds use
# deep chromatic shadows, luminous highlights and a steeper tonal curve.
PALETTES={
 "jazz":("#008099","#001820","Jazz"),
 "metal":("#C62D40","#220610","Metal"),
 "k-pop":("#C6377C","#26071C","K-pop"),
 "vocal jazz":("#217BB1","#071528","Vocal Jazz"),
 "progressive metal":("#AE5839","#21100A","Progressive Metal"),
 "urban contemporary gospel":("#00786F","#092620","Urban Contemporary Gospel"),
}
WIDE={
 "jazz":(1.40,.80,.64,.06),
 "metal":(1.12,.96,.53,.015),
 "k-pop":(1.16,.93,.60,.025),
 "vocal jazz":(1.40,.88,.68,.055),
 "progressive metal":(1.15,.96,.65,.055),
 "urban contemporary gospel":(1.10,1.02,.55,.04),
}
SQUARE={
 "jazz":(1.14,.96,.55,.055),
 "metal":(1.06,1.02,.50,.035),
 "k-pop":(1.05,.97,.53,.025),
 "vocal jazz":(1.14,.95,.56,.04),
 "progressive metal":(1.06,1.02,.56,.04),
 "urban contemporary gospel":(1.03,1.08,.53,.02),
}
def load_model(path):
    earlier.MODEL_URL="https://github.com/danielgatis/rembg/releases/download/v0.0.0/BiRefNet-general-bb_swin_v1_tiny-epoch_232.onnx"
    earlier.MODEL_MD5="4fab47adc4ff364be1713e97b7e66334";earlier.MODEL_SIZE=224005088
    model,p=earlier.model(path)
    p.update(architecture="BiRefNet general lite",source="https://github.com/ZhengPeng7/BiRefNet",source_license="MIT source repository",resolution=1024,normalization="upstream rembg BiRefNet ImageNet mean/std and sigmoid")
    return model,p
def protect_mask(im,alpha,tag):
    if not HEADS[tag]:return alpha,dict(num_heads=0,manual_core_retouch=False)
    w,h=im.size;arr=np.asarray(alpha).copy();before=[];guards=Image.new("L",im.size);d=ImageDraw.Draw(guards)
    for x0,y0,x1,y1 in HEADS[tag]:
        # Preserve central original-image facial pixels; no new face or
        # inferred silhouette. Interior ellipse only, never a rectangular fill.
        cx=(x0+x1)/2;cy=(y0+y1)/2;rx=(x1-x0)*.23;ry=(y1-y0)*.22
        interior=(round((cx-rx)*w),round((cy-ry)*h),round((cx+rx)*w),round((cy+ry)*h))
        p=Image.new("L",im.size);ImageDraw.Draw(p).ellipse(interior,fill=255)
        m=np.asarray(p)>0;before.append(round(float((arr[m]>=240).mean()),4));d.ellipse(interior,fill=255)
    if tag=="jazz":
        # Specific, manually reviewed INSET scalp contour on the exact
        # Coleman Hawkins Gottlieb 03991 photograph (912 by 960).
        # This prevents the notch seen in the previous mask; it does not
        # invent hair beyond the photographic contour.
        assert im.size==(912,960),"Coleman source dimensions changed"
        d.polygon([(464,191),(468,174),(485,162),(509,152),(533,149),(555,151),(576,161),(590,180),(598,199),(600,221),(598,249),(580,277),(557,302),(525,319),(489,301),(473,276),(460,247)],fill=255)
    # Original pixels only, with a very small anti-aliased interior-boundary
    # transition rather than broad blur along the subject's perimeter.
    guard=np.asarray(guards.filter(ImageFilter.GaussianBlur(.55)))
    arr=np.maximum(arr,guard)
    if tag=="metal":
        # Exact reviewed shot has an unrelated drum kit to the far right.
        # Exclude that background region below the raised arm, not members.
        p=Image.new("L",im.size,255);pd=ImageDraw.Draw(p)
        pd.polygon([(round(w*.795),round(h*.56)),(w,round(h*.56)),(w,h),(round(w*.795),h)],fill=0)
        arr=np.minimum(arr,np.asarray(p.filter(ImageFilter.GaussianBlur(.55))))
    core=np.asarray(guards)>=250
    coverage=float((arr[core]>=240).mean());assert coverage>=.995,("protected face/scalp lost",tag,coverage)
    return Image.fromarray(arr,"L"),dict(num_heads=len(HEADS[tag]),core_alpha_prior=before,core_alpha_final=round(coverage,5),manual_core_retouch=tag=="jazz",original_pixel_preservation=True)
def cutout(model,im,tag):
    p=np.asarray(im.resize((1024,1024),Image.Resampling.LANCZOS),dtype=np.float32)
    p=p/max(float(p.max()),1e-6);p=(p-np.array([.485,.456,.406],np.float32))/np.array([.229,.224,.225],np.float32);p=np.transpose(p,(2,0,1))[None,:,:,:]
    raw=model.run(None,{model.get_inputs()[0].name:p})[0][0,0]
    assert raw.shape==(1024,1024) and np.isfinite(raw).all()
    prob=1/(1+np.exp(-np.clip(raw,-30,30)))
    ma,mi=float(prob.max()),float(prob.min());assert ma>.65 and ma-mi>.25
    prob=(prob-mi)/(ma-mi);a=np.clip((prob-.16)/.70,0,1);a=a*a*(3-2*a)
    alpha=Image.fromarray(np.round(a*255).astype(np.uint8),"L").resize(im.size,Image.Resampling.LANCZOS)
    alpha,g=protect_mask(im,alpha,tag)
    subject,matte,proof=v2cut.trim(im,alpha);proof.update(g,max_probability=round(ma,4))
    return subject,matte,proof
def tone(im,matte,base,shadow,highlight_mix):
    alpha=np.asarray(matte);gray=np.asarray(ImageOps.grayscale(im),dtype=np.float32)
    fg=gray[alpha>=180];assert fg.size>100
    lo,hi=np.percentile(fg,[1,99]);assert hi-lo>10
    levels=np.clip((gray-lo)/(hi-lo),0,1)
    norm=Image.fromarray(np.round(levels**.83*255).astype(np.uint8),"L")
    b=colors.rgb(base);d=colors.rgb(shadow)
    # Brighter accents separate facial features from flat hue; shadows remain
    # rich. The title is checked on actual pixels, never backed by a scrim.
    mid=colors.mix(d,b,.40);light=colors.mix(b,(255,255,255),highlight_mix)
    im=ImageOps.colorize(norm,black=d,mid=mid,white=light).convert("RGBA");im.putalpha(matte)
    return im
def head_boxes(tag,proof):
    x0,y0,_,_=proof["bbox"];iw,ih=proof["input_size"]
    return [(a*iw-x0,b*ih-y0,c*iw-x0,d*ih-y0) for a,b,c,d in HEADS[tag]]
def compositions(subject,base,tag,size,heads):
    w,h=size;ratio,cap,center,top=(WIDE if w>h else SQUARE)[tag]
    nominal=min(w*cap/subject.width,h*ratio/subject.height)
    scales=[nominal*f for f in (1,.97,1.05,.94,1.10,.91,1.17,.88,1.25,.85,.82,.79,.76,.70,1.35)]
    scales.append(w/subject.width)
    mx=max(8,round(w*.018));my=max(8,round(h*.023))
    seen=set()
    for scale in scales:
        sw=max(1,round(subject.width*scale));sh=max(1,round(subject.height*scale));sx=sw/subject.width;sy=sh/subject.height
        s=subject.resize((sw,sh),Image.Resampling.LANCZOS)
        boxes=[(a*sx,b*sy,c*sx,d*sy) for a,b,c,d in heads]
        xl0,xr0=(0,w-sw) if sw<=w else (w-sw,0)
        yl=h-sh;yr=round(h*.10) if sh>=h else h-sh
        if boxes:
            xl0=max(xl0,math.ceil(mx-min(b[0] for b in boxes)));xr0=min(xr0,math.floor(w-mx-max(b[2] for b in boxes)))
            yl=max(yl,math.ceil(my-min(b[1] for b in boxes)));yr=min(yr,math.floor(h-my-max(b[3] for b in boxes)))
        if xl0>xr0 or yl>yr:continue
        ideal_y=min(yr,max(yl,round(h*top) if sh>=h else h-sh))
        alpha=np.asarray(s.getchannel("A"))
        for y in dict.fromkeys((ideal_y,yl,yr,(yl+yr)//2)):
            lo=max(0,-y);hi=min(sh,h-y)
            if hi<=lo:continue
            cut=max(8,round(h*.018))
            left=int((alpha[lo:hi,0]>180).sum())>=cut;right=int((alpha[lo:hi,-1]>180).sum())>=cut
            xl=max(xl0,w-sw) if right else xl0
            xr=min(xr0,0) if left else xr0
            if xl>xr:continue
            ideal_x=min(xr,max(xl,round(w*center-sw/2)))
            for x in dict.fromkeys((ideal_x,xr,xl,(xl+xr)//2)):
                key=(x,y,sw,sh)
                if key in seen:continue
                seen.add(key)
                placed=[(round(a+x),round(b+y),round(c+x),round(d+y)) for a,b,c,d in boxes]
                assert all(a>=mx-1 and b>=my-1 and c<=w-mx+1 and d<=h-my+1 for a,b,c,d in placed)
                assert y+sh>=h and not(left and x>0) and not(right and x+sw<w)
                im=Image.new("RGB",size,base);im.paste(s,(x,y),s)
                yield im,dict(subject_bounds=[x,y,x+sw,y+sh],head_boxes=placed,all_annotated_heads_inside_tile=True,source_edge_outside=True,solid_background=base)
def labeled(im,title,proof):
    w,h=im.size;p=im.copy();d=ImageDraw.Draw(p);boxes=proof["head_boxes"]
    cores=[(a+(c-a)*.22,b+(d-b)*.21,c-(c-a)*.22,d-(d-b)*.22) for a,b,c,d in boxes]
    for size in range(round(w*.088),round(w*.053),-2):
        f=colors.font(title,size,True);words=title.split();lines=[];line=""
        for word in words:
            phrase=(line+" "+word).strip()
            if d.textlength(phrase,font=f)<=w*.91:line=phrase
            else:
                if line:lines.append(line)
                line=word
        if line:lines.append(line)
        if len(lines)>2 or any(d.textlength(x,font=f)>w*.91 for x in lines):continue
        text="\n".join(lines);box=d.multiline_textbbox((0,0),text,font=f,spacing=round(size*.02))
        box=(math.floor(box[0]),math.floor(box[1]),math.ceil(box[2]),math.ceil(box[3]));tw,th=box[2]-box[0],box[3]-box[1]
        if th>h*.43:continue
        mask=Image.new("L",(tw,th));ImageDraw.Draw(mask).multiline_text((-box[0],-box[1]),text,font=f,fill=255,spacing=round(size*.02))
        x=round(w*.055);y=h-round(h*.095)-th
        if any(x<c and x+tw>a and y<d and y+th>b for a,b,c,d in cores):continue
        c=measure.measured(p,mask,x,y,measure.WHITE)
        if c<4.5:continue
        p.paste(Image.new("RGB",mask.size,"white"),(x,y),mask);return p,round(c,3),[x,y,x+tw,y+th]
    return None
def render(subject,matte,proof,tag,size,base,shadow,title):
    # Prefer brighter highlights. If the actual UI label would be illegible,
    # select another global photographic curve; no local dark overlay.
    heads=head_boxes(tag,proof)
    for amount in (.32,.24,.16,.08,0):
        col=tone(subject,matte,base,shadow,amount)
        tried=0
        for card,layout in compositions(col,base,tag,size,heads):
            tried+=1
            label=labeled(card,title,layout)
            if label:
                preview,c,bounds=label;return card,preview,dict(layout,highlight_mix=amount,label_contrast=c,label_bounds=bounds,shadow=False,outline=False,scrim=False,placement_attempts=tried)
        print("ARIA_EXPLORE_NO_SAFE_PLACEMENT",tag,size,amount,tried,flush=True)
    raise AssertionError(("no real contrast, face-safe title",tag,size))
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    sources=earlier.pinned_sources();entries=[];wide=[];square=[];debug=[]
    with tempfile.TemporaryDirectory() as temp:
        model,model_proof=load_model(Path(temp)/"birefnet-lite.onnx")
        # Keep original choir artwork and mask treatment separate from photo
        # identity; no photo/artist is claimed for the illustrated fallback.
        for tag,(base,shadow,title) in PALETTES.items():
            id=tag.replace(" ","-")
            if tag in sources:
                e=sources[tag];artist=e["artist"];record=e["source"]
                if tag in REPLACEMENT:artist,record=REPLACEMENT[tag]
                im,credit=photo_io.fetch_photo(record)
                if tag not in REPLACEMENT:assert credit["sha256"]==record["sha256"]
                im.thumbnail((1800,1800),Image.Resampling.LANCZOS)
                subject,matte,proof=cutout(model,im,tag)
                credit["changes"]="high-resolution BiRefNet alpha, source-specific original-pixel head protection, crop and chromatic tone on solid background; no artificial outline or shadow"
                source=dict(artist=artist,credit=credit,mask=proof,replaced_photo=tag in REPLACEMENT,membership="representative visual concept; signed taxonomy association not asserted")
                time.sleep(3)
            else:
                # The earlier fallback is generated illustration, not an
                # identifiable real artist. Use the V2 approved source plate
                # and original alpha if available; do not invent a likeness.
                path=v2cut.ROOT/"choir-art.png"
                with Image.open(path) as raw:
                    rgba=raw.convert("RGBA");alpha=rgba.getchannel("A");im=rgba.convert("RGB")
                im.thumbnail((1800,1800),Image.Resampling.LANCZOS);alpha=alpha.resize(im.size,Image.Resampling.LANCZOS)
                transparency=float((np.asarray(alpha)<20).mean())
                if .025<transparency<.90:subject,matte,proof=v2cut.trim(im,alpha)
                else:subject,matte,proof=cutout(model,im,tag)
                source=dict(original_illustration=str(path),sha256=measure.sha(path.read_bytes()),artist=None,mask=proof)
            w,wl,wp=render(subject,matte,proof,tag,(1280,720),base,shadow,title)
            q,ql,qp=render(subject,matte,proof,tag,(1024,1024),base,shadow,title)
            wide.append((title,wl));square.append((title,ql))
            matte.save(a.out/(id+"-mask.png"),optimize=True);debug.append((title,im,matte,w))
            entries.append(dict(tag=tag,title=title,source=source,landscape=wp,square=qp,assets=[earlier.save(w,a.out,id+"-explore-1280x720"),earlier.save(q,a.out,id+"-relation-1024x1024")],embedded_title=False,embedded_logo=False))
            print("ARIA_EXPLORE_V3",tag,json.dumps(dict(heads=len(HEADS[tag]),wide=wp["subject_bounds"],square=qp["subject_bounds"],highlight=[wp["highlight_mix"],qp["highlight_mix"]],label_contrast=[wp["label_contrast"],qp["label_contrast"]],replaced=tag in REPLACEMENT)),flush=True)
    earlier.preview(a.out/"explorar.png",wide,True);earlier.preview(a.out/"subgeneros.png",square,False)
    sheet=Image.new("RGB",(1100,40+len(debug)*244),"#0C0C0C");d=ImageDraw.Draw(sheet)
    for i,(title,orig,matte,card) in enumerate(debug):
        y=20+i*244;d.text((24,y),title,font=colors.font(title,20,True),fill="white")
        for x,asset in [(24,orig),(315,matte.convert("RGB")),(605,card)]:
            img=ImageOps.contain(asset,(260 if x<605 else 470,194),Image.Resampling.LANCZOS);sheet.paste(img,(x,y+32))
    sheet.save(a.out/"recortes.png",optimize=True)
    assert len(entries)==6 and all(e["landscape"]["all_annotated_heads_inside_tile"] and e["square"]["all_annotated_heads_inside_tile"] for e in entries)
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="explore_cutout_v3_visual_pilot_not_published",model=model_proof,entries=entries,search_portraits_unchanged=True),ensure_ascii=False,indent=2))
    (a.out/"CRÉDITOS.txt").write_text("\n".join(f"{e['tag']}: {e['source']['credit']['credit']} | {e['source']['credit']['license']} | {e['source']['credit']['source']} | {e['source']['credit']['license_url']} | {e['source']['credit']['changes']}" for e in entries if "credit" in e["source"]),encoding="utf-8")
    # Small visual proof in private CI log for actual human review by the
    # maintainer/assistant before reporting a result, not an asset for app.
    with Image.open(a.out/"explorar.png") as im:
        b=io.BytesIO();im.convert("RGB").save(b,format="JPEG",quality=76,optimize=True)
    enc=base64.b64encode(b.getvalue()).decode()
    for i in range(0,len(enc),3500):print("ARIA_EXPLORE_PREVIEW64",enc[i:i+3500],flush=True)
    print("ARIA_EXPLORE_V3_COMPLETE photo_subjects=5 illustrated_fallback=1 assets=12 annotated_heads=16",flush=True)
if __name__=="__main__":main()
