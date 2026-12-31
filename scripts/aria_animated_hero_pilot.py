#!/usr/bin/env python3
"""Aria motion artwork study. Static approved covers stay byte-exact;
only a separate, silent, portrait playlist-detail hero moves.
No video playback feature, no audio, no user data, no publishing."""
import argparse,base64,io,json,math,subprocess,tempfile,zipfile
from pathlib import Path
import numpy as np
from scipy.ndimage import map_coordinates
from PIL import Image,ImageDraw
import cairosvg
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity
import aria_editorial_closure_pilot as closure

PIN=(52221463611,"819c456c2c18e76c51816f15ba02f7991d1e47ee",18018924272,"0455a5acc52b36152333eec80b4290cfe0d4b387fe71b041d0aa0f2962069023")
SIZE=(576,768);N=48;FRAME_MS=83
CANDIDATES=[
 ("energia","mix-energy",0,"Energia","neutral","energy"),
 ("relaxar","mix-relax",1,"Relaxar","hand","relax"),
 ("descobrir","mix-discover",3,"Para\ndescobrir","neutral","discovery"),
]
def approved(out):
    run,h,aid,digest=PIN
    def gh(p):return subprocess.check_output(["gh","api",p])
    r=json.loads(gh(f"repos/{v5.REPO}/actions/runs/{run}"));a=json.loads(gh(f"repos/{v5.REPO}/actions/artifacts/{aid}"))
    assert r["head_sha"]==h and r["conclusion"]=="success"
    assert a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==h and a["digest"]=="sha256:"+digest and not a["expired"]
    raw=gh(f"repos/{v5.REPO}/actions/artifacts/{aid}/zip");assert len(raw)<20*1024**2 and v5.sha(raw)==digest
    fonts={};static={}
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        m=json.loads(z.read("manifest.json"));assert m["scope"]=="artist_single_strip_visual_revision_not_published"
        byid={e["id"]:e for e in m["entries"]}
        dest=out/"font-licenses";dest.mkdir()
        for key in ("neutral","hand"):
            f=m["fonts"][key];_,h,lh,_=v5.FONTS[key]
            for suffix,pin in [(".ttf",h),("-OFL.txt",lh)]:
                name=key+suffix;b=z.read("font-licenses/"+name);assert v5.gitsha(b)==pin;(dest/name).write_bytes(b)
            fonts[key]=dict(f,path=dest/(key+".ttf"))
        for id,pid,*_ in CANDIDATES:
            e=byid[pid];files=[]
            for f in e["files"]:
                assert f["path"].endswith(".webp") and "/" not in f["path"]
                raw=z.read(f["path"]);assert len(raw)==f["bytes"] and v5.sha(raw)==f["sha256"]
                name=id+"-catalog-"+str(f["size"][0])+".webp"
                (out/name).write_bytes(raw);files.append(dict(f,path=name,origin=f["path"]))
            static[id]=dict(source_artwork_id=pid,source_artifact=aid,files=files)
    return fonts,static
def title_layer(art,text,font,rects,hi,lo,align="left"):
    im=art.copy()
    info=diversity.type_art(im,text,font,rects,hi,lo,(v5.WHITE,),align)
    f=v5.font(font,info["size"]);d=ImageDraw.Draw(im)
    b=d.multiline_textbbox((0,0),text,font=f,spacing=round(info["size"]*.05),align=align)
    b=(math.floor(b[0]),math.floor(b[1]),math.ceil(b[2]),math.ceil(b[3]))
    mask=Image.new("L",(b[2]-b[0],b[3]-b[1]));ImageDraw.Draw(mask).multiline_text((-b[0],-b[1]),text,font=f,fill=255,spacing=round(info["size"]*.05),align=align)
    x,y,x1,y1=info["bounds"];assert mask.size==(x1-x,y1-y)
    logo=diversity.mark(im)
    raw=(v2.BRAND/logo["svg"]).read_bytes();width=logo["bounds"][2]-logo["bounds"][0]
    pict=Image.open(io.BytesIO(cairosvg.svg2png(bytestring=raw,output_width=width))).convert("RGBA");pict=pict.crop(pict.getbbox())
    pict=pict.resize((width,logo["bounds"][3]-logo["bounds"][1]),Image.Resampling.LANCZOS)
    assert v5.sha(raw)==logo["sha256"]
    overlay=Image.new("RGBA",art.size)
    white=Image.new("RGBA",mask.size,"white");white.putalpha(mask);overlay.alpha_composite(white,(x,y))
    overlay.alpha_composite(pict,(logo["bounds"][0],logo["bounds"][1]))
    # The two layers remain stationary in every frame.
    return overlay,[(mask,(x,y),v5.WHITE),(pict.getchannel("A"),tuple(logo["bounds"][:2]),v5.WHITE if logo["svg"]=="aria-lockup-light.svg" else v5.BLACK)],dict(title=info,logo=logo)
def smooth(a):
    a=np.clip(a,0,1);return a*a*(3-2*a)
def warp(asset,kind,frame,proof):
    raw=np.asarray(asset,dtype=np.float32);h,w=raw.shape[:2]
    phi=2*np.pi*(frame%N)/N
    if frame%N==0:return asset.copy()
    y,x=np.mgrid[0:h,0:w].astype(np.float32);u=x/(w-1);v=y/(h-1)
    # Keep the title and logo untouched: not just a stationary overlay, but
    # a stable negative-space region behind it. Window fades are smooth.
    protect=np.ones((h,w),np.float32)
    for record in (proof["title"],proof["logo"]):
        l,t,r,b=record["bounds"]
        dist=np.maximum(np.maximum(l-x,x-r),np.maximum(t-y,y-b))
        protect*=smooth((dist-8)/48)
    if kind=="energy":
        env=(1-smooth((v-.62)/.31))*protect
        # Diagonal brush strokes drift in phase, with a secondary counterflow.
        dx=env*(16*(np.sin(phi+5*v-1.4*u)-np.sin(5*v-1.4*u))+4*(np.sin(2*phi-4*v)-np.sin(-4*v)))
        dy=env*(7*(np.sin(phi+3*u+v)-np.sin(3*u+v)))
        light=1+env*.031*(np.sin(phi+5*v)-np.sin(5*v))
    elif kind=="relax":
        env=(smooth((v-.14)/.15)*(1-smooth((v-.74)/.20)))*protect
        # Slow water refraction and a faint traveling specular variation.
        dx=env*6*(np.sin(phi+8*v)-np.sin(8*v))
        dy=env*5*(np.sin(phi+6*u+7*v)-np.sin(6*u+7*v))
        light=1+env*.032*(np.sin(phi+8*v+2*u)-np.sin(8*v+2*u))
    else:
        # Layered arch apertures have more parallax deeper/right of the
        # portal while the dark foreground and type remain stable.
        env=smooth((u-.25)/.60)*smooth((v-.02)/.10)*protect
        dx=env*15*(np.sin(phi+.8*v)-np.sin(.8*v))
        dy=env*8*(np.cos(phi+.5*u)-np.cos(.5*u))
        light=1+env*.018*(np.sin(phi+.7*u)-np.sin(.7*u))
    z=np.empty_like(raw)
    for c in range(3):z[:,:,c]=map_coordinates(raw[:,:,c],[y+dy,x+dx],order=1,mode="reflect")
    z=np.clip(np.round(z*light[:,:,None]),0,255).astype(np.uint8)
    return Image.fromarray(z,"RGB")
def contrast(im,checks):
    values=[]
    for mask,(x,y),ink in checks:
        alpha=np.asarray(mask);rgb=np.asarray(im.crop((x,y,x+mask.width,y+mask.height)),dtype=np.float32)/255
        rgb=rgb[alpha>=180]
        assert len(rgb)>0
        lin=np.where(rgb<=.04045,rgb/12.92,((rgb+.055)/1.055)**2.4)
        lum=lin@np.array([.2126,.7152,.0722],np.float32)
        z=(1.05/(lum+.05)) if ink==v5.WHITE else ((lum+.05)/.05)
        values.append(float(z.min()))
    return min(values)
def jpeg64(im):
    b=io.BytesIO();im.convert("RGB").save(b,format="JPEG",quality=76,optimize=True)
    data=base64.b64encode(b.getvalue()).decode()
    for i in range(0,len(data),3500):print("ARIA_MOTION_FRAMES64",data[i:i+3500],flush=True)
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    fonts,static=approved(a.out);entries=[];contact=[];preview_dirs=[]
    with tempfile.TemporaryDirectory() as temp:
        for id,pid,index,text,key,kind in CANDIDATES:
            # Square art is already approved; hero crop is separate. Original
            # paper plate is the same exact file, not regenerated by a model.
            art,source=closure.plate("plate-mixes.png",index,SIZE,(.10,.5) if kind=="discovery" else (.5,.5))
            if kind=="energy":rects=[(29,555,510,180),(29,595,510,139)];hi,lo,align=99,62,"left"
            elif kind=="relax":rects=[(30,542,516,190),(30,589,516,145)];hi,lo,align=117,78,"center"
            else:rects=[(27,510,311,225),(27,563,310,170)];hi,lo,align=71,48,"left"
            overlay,checks,proof=title_layer(art,text,fonts[key],rects,hi,lo,align)
            frames=[];mincontrast=100;deltas=[];a0=np.asarray(art,dtype=np.float32);first=None
            pd=Path(temp)/id;pd.mkdir();preview_dirs.append(pd)
            for i in range(N):
                motion=warp(art,kind,i,proof);mincontrast=min(mincontrast,contrast(motion,checks))
                deltas.append(float(np.abs(np.asarray(motion,dtype=np.float32)-a0).mean()))
                frame=Image.alpha_composite(motion.convert("RGBA"),overlay).convert("RGB")
                frames.append(frame)
                frame.resize((288,384),Image.Resampling.LANCZOS).save(pd/(f"{i:04d}.png"))
            assert np.array_equal(np.asarray(warp(art,kind,N,proof)),np.asarray(art)),"loop closure"
            assert max(deltas)>.45 and mincontrast>=4.5,(id,"motion/legibility",max(deltas),mincontrast)
            b=io.BytesIO();frames[0].save(b,format="WEBP",quality=88,method=6);still=b.getvalue()
            stillpath=id+"-hero-static.webp";(a.out/stillpath).write_bytes(still)
            path=a.out/(id+"-hero-animated.webp")
            frames[0].save(path,format="WEBP",save_all=True,append_images=frames[1:],duration=FRAME_MS,loop=0,quality=76,method=5,minimize_size=True)
            raw=path.read_bytes();assert len(raw)<6*1024**2
            with Image.open(path) as q:
                assert q.is_animated and q.n_frames==N and q.size==SIZE
                decoded=[]
                for i in (0,12,24,36,47):
                    q.seek(i);decoded.append(q.convert("RGB").copy())
                assert any(np.abs(np.asarray(decoded[0],dtype=np.int16)-np.asarray(f,dtype=np.int16)).mean()>.35 for f in decoded[1:])
            # PNG extracts prove actual rendered/decoded motion, not source
            # parameters. These are the frames in the review sheet.
            contact.append((id,decoded))
            entries.append(dict(id=id,catalog=static[id],hero=dict(path=path.name,sha256=v5.sha(raw),bytes=len(raw),format="animated_webp",size=list(SIZE),frame_count=N,frame_ms=FRAME_MS,duration_ms=N*FRAME_MS,loop=True,audio=False,static_fallback=dict(path=stillpath,sha256=v5.sha(still),bytes=len(still)),layout=proof,minimum_title_logo_contrast=round(mincontrast,3),max_mean_motion_delta=round(max(deltas),3),art_master=source),scope="visual_concept_not_published"))
            print("ARIA_MOTION_HERO",id,json.dumps(dict(frames=N,bytes=len(raw),duration_ms=N*FRAME_MS,min_contrast=round(mincontrast,3),motion=round(max(deltas),3))),flush=True)
        # Silent video is only a human review preview. The application asset
        # is animated WebP; no MP4/audio is part of the playback path.
        args=["ffmpeg","-hide_banner","-loglevel","error","-y"]
        for d in preview_dirs:args+=["-framerate","1000/83","-i",str(d/"%04d.png")]
        args+=["-filter_complex","[0:v][1:v][2:v]hstack=inputs=3[v]","-map","[v]","-an","-c:v","libx264","-pix_fmt","yuv420p","-movflags","+faststart",str(a.out/"preview-silencioso.mp4")]
        subprocess.run(args,check=True)
        fp=json.loads(subprocess.check_output(["ffprobe","-v","error","-show_streams","-show_format","-of","json",str(a.out/"preview-silencioso.mp4")]))
        assert len(fp["streams"])==1 and fp["streams"][0]["codec_type"]=="video" and abs(float(fp["format"]["duration"])-N*FRAME_MS/1000)<.15
    sheet=Image.new("RGB",(5*144+6*12,3*218+24),"#0A0A0A");d=ImageDraw.Draw(sheet)
    for i,(name,frames) in enumerate(contact):
        y=12+i*218;d.text((12,y),name,font=v2.font(name,15,True),fill="white")
        for j,frame in enumerate(frames):sheet.paste(frame.resize((144,192),Image.Resampling.LANCZOS),(12+j*156,y+22))
    sheet.save(a.out/"quadros.png",optimize=True);jpeg64(sheet)
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="animated_hero_pilot_not_runtime_not_published",policy="static catalog; animated silent hero only when playlist detail visible; static fallback API26-27, reduced-motion/data/battery preference, no clip",entries=entries,video_preview="review_only_silent"),ensure_ascii=False,indent=2))
    assert len(entries)==3
    print("ARIA_MOTION_COMPLETE heroes=3 static_catalog_preserved=3 video_preview_silent=true",flush=True)
if __name__=="__main__":main()
