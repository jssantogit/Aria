#!/usr/bin/env python3
"""Motion artwork V2: original, title-free detail-page art. Distinct motion
scenes inspired by reviewed Aria covers, not a deforming cover bitmap.
The screen mock is evaluation-only and contains no audio."""
import argparse,base64,colorsys,io,json,math,subprocess,tempfile,zipfile
from pathlib import Path
import numpy as np
from PIL import Image,ImageDraw,ImageOps,ImageFilter
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v5 as v5
import aria_editorial_closure_pilot as closure

PIN=(52221463611,"819c456c2c18e76c51816f15ba02f7991d1e47ee",18018924272,"0455a5acc52b36152333eec80b4290cfe0d4b387fe71b041d0aa0f2962069023")
W,H=480,800;SCREEN_H=1040;N=120;MS=67
CANDIDATES=[
 ("energia","mix-energy","Energia","#341025"),
 ("relaxar","mix-relax","Relaxar","#233E43"),
 ("descobrir","mix-discover","Descobertas para você","#14283A"),
 ("top100","global-chart","Top 100 global","#151B35"),
 ("kpop2025","genre-hits-year","K-pop: hits de 2025","#35112F"),
]
Y,X=np.mgrid[0:H,0:W].astype(np.float32);U=X/(W-1);V=Y/(H-1)
rng=np.random.default_rng(83);GRAIN=rng.normal(0,.95,(H,W,1)).astype(np.float32)
def rgb(h):return np.array(v2.rgb(h),dtype=np.float32)
def smooth(v):v=np.clip(v,0,1);return v*v*(3-2*v)
def mix(a,b,t):return a+(b-a)*t
def img(a):return Image.fromarray(np.clip(np.round(a),0,255).astype(np.uint8),"RGB")
def field(base,lights):
    a=np.broadcast_to(rgb(base),(H,W,3)).copy()
    for c,x,y,r,amt in lights:
        w=amt*np.exp(-((U-x)**2+(V-y)**2)/r)
        a=mix(a,rgb(c),w[:,:,None])
    return img(a+GRAIN)
def end_color(im,base):
    # The full-width hero naturally becomes the page color. No title,
    # logo, badge or text shadow is part of the animated media.
    a=np.asarray(im,dtype=np.float32);t=smooth((V-.62)/.31)[:,:,None]
    a=mix(a,rgb(base),t);a[Y>=round(H*.94)]=rgb(base)
    return img(a)
def approved(out):
    run,head,aid,digest=PIN
    def gh(p):return subprocess.check_output(["gh","api",p])
    r=json.loads(gh(f"repos/{v5.REPO}/actions/runs/{run}"));a=json.loads(gh(f"repos/{v5.REPO}/actions/artifacts/{aid}"))
    assert r["head_sha"]==head and r["conclusion"]=="success"
    assert a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==head and a["digest"]=="sha256:"+digest and not a["expired"]
    raw=gh(f"repos/{v5.REPO}/actions/artifacts/{aid}/zip");assert len(raw)<20*1024**2 and v5.sha(raw)==digest
    files={};images={}
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        m=json.loads(z.read("manifest.json"));assert m["scope"]=="artist_single_strip_visual_revision_not_published"
        byid={e["id"]:e for e in m["entries"]}
        for id,pid,*_ in CANDIDATES:
            old=byid[pid];fs=[]
            for f in old["files"]:
                raw=z.read(f["path"]);assert len(raw)==f["bytes"] and v5.sha(raw)==f["sha256"]
                name=id+"-catalog-"+str(f["size"][0])+".webp";(out/name).write_bytes(raw);fs.append(dict(f,path=name,origin=f["path"]))
                if f["size"]==[1024,1024]:
                    with Image.open(io.BytesIO(raw)) as p:images[id]=p.convert("RGB")
            files[id]=dict(source_id=pid,source_artifact=aid,files=fs,art_origin=old["art"])
    return files,images
# ENERGY: independent actual painted layers extracted from the approved
# master, not one bitmap flow warp. Overscan keeps stroke seams off-screen.
def energy_layers():
    art,_=closure.plate("plate-mixes.png",0,(760,1000),(.5,.25))
    arr=np.asarray(art,dtype=np.float32);r,g,b=[arr[:,:,i] for i in range(3)]
    present=smooth((r-94)/115)*smooth((r-b-28)/85)
    amber=smooth((g-62)/100)
    masks=[present*(1-amber),present*amber]
    layers=[]
    for m in masks:
        alpha=Image.fromarray(np.round(m*255).astype(np.uint8),"L")
        c=art.convert("RGBA");c.putalpha(alpha);layers.append(c)
    return layers
RED,AMBER=energy_layers()
def placed_layer(im,layer,angle,scale,dx,dy):
    s=layer.resize((round(layer.width*scale),round(layer.height*scale)),Image.Resampling.BICUBIC).rotate(angle,resample=Image.Resampling.BICUBIC,expand=False)
    x=round((W-s.width)/2+dx);y=round(-80+dy)
    im.paste(s,(x,y),s)
def energy(phi,page):
    im=field(page,[("#7F1835",.88+.10*math.sin(phi),.17,.36,.75),("#C62D38",.15,.34+.12*math.cos(phi),.18,.36)])
    placed_layer(im,RED,3.2*math.sin(phi),1.03+.038*math.cos(phi),28*math.sin(phi),-5+18*math.cos(phi))
    placed_layer(im,AMBER,-3.8*math.sin(phi+.9),1.02+.035*math.sin(phi+.7),-24*math.sin(phi+.9),-22+24*math.sin(phi))
    return end_color(im,page)
# RELAX: procedural water surface with perspective-correct traveling waves,
# local normals and separately moving reflected light. Same sea-glass palette
# as the approved cover; no static-photo displacement.
def relax(phi,page):
    horizon=.29
    depth=np.clip(V-horizon,.011,1)
    distance=1/(.15+depth)
    xx=(U-.5)*distance*4.8;zz=distance*2.55
    # Three independent wave trains, periodic in time.
    q1=1.25*xx+3.9*zz-phi
    q2=2.8*xx-2.15*zz+2*phi+.9
    q3=.55*xx+7.3*zz-3*phi+1.6
    waves=.21*np.sin(q1)+.085*np.sin(q2)+.038*np.sin(q3)
    nx=.21*1.25*np.cos(q1)+.085*2.8*np.cos(q2)+.038*.55*np.cos(q3)
    nz=.21*3.9*np.cos(q1)-.085*2.15*np.cos(q2)+.038*7.3*np.cos(q3)
    norm=np.sqrt(1+nx*nx+nz*nz)
    # Broad, diffuse reflected sky and a soft traveling glint; no strobe.
    light=np.clip((1-.38*nx-.23*nz)/norm,0,1)
    streak=np.clip(np.sin(q1+.35)+.45*np.sin(q2-.15),0,1)**3
    far=smooth((V-horizon)/.56)
    water=mix(rgb("#92ABA2"),rgb("#2E5056"),far[:,:,None])
    water=mix(water,rgb("#D4DBCA"),(.26*light+.24*streak*(1-far))[:,:,None])
    water=mix(water,rgb("#1A3943"),(np.clip(-waves,.0,.35)*1.45*far)[:,:,None])
    sky= np.broadcast_to(rgb("#C2C9B8"),(H,W,3)).copy()
    sky=mix(sky,rgb("#698F8E"),np.clip(V/.48,0,1)[:,:,None]*.64)
    glow=np.exp(-((U-(.72+.08*math.sin(phi)))**2+(V-.12)**2)/.10)*.23
    sky=mix(sky,rgb("#ECE0C5"),glow[:,:,None])
    # Mist softens distant wave geometry rather than a hard horizon line.
    t=smooth((V-horizon+.025)/.085)
    out=img(mix(sky,water,t[:,:,None])+GRAIN*.45).filter(ImageFilter.GaussianBlur(.55))
    return end_color(out,page)
# DISCOVERY: individually positioned paper-cut arch layers. More distant
# apertures move less, the near ring moves further; the opening reveals light.
def arch_mask(cx,top,width,thick):
    r=width/2;cy=top+r
    m=Image.new("L",(W,H));d=ImageDraw.Draw(m)
    d.pieslice((cx-r,top,cx+r,top+2*r),180,360,fill=255)
    d.rectangle((cx-r,cy,cx+r,H),fill=255)
    ir=max(r-thick,4);it=cy-ir
    d.pieslice((cx-ir,it,cx+ir,it+2*ir),180,360,fill=0)
    d.rectangle((cx-ir,cy,cx+ir,H),fill=0)
    return m
def paper_surface(c,light=.0):
    a=np.broadcast_to(rgb(c),(H,W,3)).copy();a+=GRAIN*1.9; a+=((.46-U)*9+(.25-V)*7+light)[:,:,None]
    return img(a)
ARCHES=[
 ("#F2CD9D",.76,.32,.28,.058),
 ("#DD9368",.75,.245,.46,.074),
 ("#9DAE91",.72,.14,.68,.092),
 ("#587F8C",.68,.043,.93,.125),
 ("#38546B",.63,-.09,1.29,.19),
 ("#112D46",.58,-.24,1.73,.26),
]
def discover(phi,page):
    im=field("#EFD9B6",[("#FCEAC9",.78+.035*math.sin(phi),.42,.24,.7),("#C49D7A",.55,.62,.30,.30)])
    for i,(c,cf,tf,wf,th) in enumerate(ARCHES):
        depth=(i+1)/len(ARCHES)
        # Different layers move in distinct phase/amplitude; arch shapes are
        # rendered from geometry on every frame.
        cx=W*(cf+.028*depth*math.sin(phi+.33*i))
        top=H*(tf+.018*depth*math.cos(phi+.45*i))
        width=W*wf*(1+.047*depth*math.sin(phi-.45*i))
        thick=W*th*(1+.025*math.cos(phi+i))
        mask=arch_mask(cx,top,width,thick)
        im.paste(paper_surface(c,3.5*math.sin(phi+i)),(0,0),mask)
    return end_color(im,page)
# TOP 100: the approved red/cobalt stair-step and cream disc become
# independently animated geometric objects. Original art language, not the
# green/yellow mosaic from the user's reference recording.
def chart(phi,page):
    im=field("#161B30",[("#164DA9",.75+.10*math.sin(phi),.20,.42,.80),("#223E85",.18,.40,.26,.5)])
    d=ImageDraw.Draw(im)
    cx=W*(.54+.13*math.sin(phi));cy=H*(.17+.045*math.cos(phi));rr=W*(.24+.018*math.sin(phi+.7))
    d.ellipse((cx-rr,cy-rr,cx+rr,cy+rr),fill="#EFE2BD")
    for j in range(6):
        x=j*(W/6)-14; width=W/6+17
        y=H*(.10+.077*j+.045*math.sin(phi-j*.60))
        length=H*(.19+.045*math.cos(phi+j*.55))
        d.rectangle((x,y,x+width,y+length),fill=("#E82D35" if j%2==0 else "#BD2738"))
        # One darker chromatic layer slips independently behind the stair.
        b=y+length*.78
        d.rectangle((x+width*.54,b,x+width,b+H*.07),fill="#901F32")
    a=np.asarray(im,dtype=np.float32)+GRAIN*1.6
    out=img(a)
    return end_color(out,page)
# K-POP: original iridescent acetate ribbon translated into a true
# three-dimensional mesh. The ribbon twists and rotates independently of
# the background lighting and original star-like accent.
T=np.linspace(-.6,2*np.pi-.6,145)
S=np.linspace(-1,1,11)
def rotation(ax,ay,az):
    cx,sx=math.cos(ax),math.sin(ax);cy,sy=math.cos(ay),math.sin(ay);cz,sz=math.cos(az),math.sin(az)
    return np.array([[cz,-sz,0],[sz,cz,0],[0,0,1]])@np.array([[cy,0,sy],[0,1,0],[-sy,0,cy]])@np.array([[1,0,0],[0,cx,-sx],[0,sx,cx]])
def ribbon(phi):
    tt=T[:,None]
    # A slowly orbiting torqued band, with a second twist over its arc.
    center=np.stack((1.03*np.cos(T),.82*np.sin(T),.38*np.sin(2*T+.30*math.sin(phi))),axis=-1)
    twist=1.8*T+.65*math.sin(phi)+.32*np.sin(2*T-phi)
    across=np.stack((np.cos(T)*np.cos(twist),np.sin(T)*np.cos(twist),np.sin(twist)),axis=-1)
    width=.25+.055*np.sin(2*T+phi)
    pts=center[:,None,:]+across[:,None,:]*width[:,None,None]*S[None,:,None]
    R=rotation(.26+.14*math.sin(phi),.32*math.cos(phi),-.09+.13*math.sin(phi+.55))
    pts=pts@R.T
    pts[:,:,0]+=.12*math.sin(phi);pts[:,:,1]+=.055*math.cos(phi)
    f=680;z=3.8-pts[:,:,2]
    screen=np.stack((W*.52+f*pts[:,:,0]/z,H*.30+f*pts[:,:,1]/z),axis=-1)
    polys=[]
    light=np.array([-.45,-.50,.74]);light/=np.linalg.norm(light)
    half=light+np.array([0,0,1]);half/=np.linalg.norm(half)
    for i in range(len(T)-1):
        for j in range(len(S)-1):
            q=np.array([pts[i,j],pts[i+1,j],pts[i+1,j+1],pts[i,j+1]])
            normal=np.cross(q[1]-q[0],q[3]-q[0]);n=np.linalg.norm(normal)
            if n<1e-9:continue
            normal/=n
            if normal[2]<0:normal=-normal
            diffuse=max(0,float(normal@light));spec=max(0,float(normal@half))**16
            hu=(.82+.23*math.sin(2*T[i]+normal[0]*2.8+.20*math.sin(phi))+.10*normal[1])%1
            sat=.63+.18*(1-diffuse);val=.40+.52*diffuse
            c=np.array(colorsys.hsv_to_rgb(hu,sat,val))*255
            c=mix(c,np.array([255,234,241]),min(.77,.71*spec+.073))
            corners=[screen[i,j],screen[i+1,j],screen[i+1,j+1],screen[i,j+1]]
            polys.append((float(q[:,2].mean()),[(float(a),float(b)) for a,b in corners],tuple(map(int,np.clip(np.round(c),0,255)))))
    return sorted(polys,key=lambda p:p[0])
def star(d,cx,cy,r,angle):
    pts=[]
    for i in range(8):
        ang=angle+i*math.pi/4
        size=r if i%2==0 else r*.28
        pts.append((cx+size*math.cos(ang),cy+size*math.sin(ang)))
    d.polygon(pts,fill="#F5DDF2",outline="#AE76CC",width=1)
def kpop(phi,page):
    im=field(page,[("#E53F99",.22+.10*math.sin(phi),.21,.22,.85),("#8C5FCF",.86,.33+.035*math.cos(phi),.24,.63),("#BC225E",.65,.58,.29,.41)])
    d=ImageDraw.Draw(im)
    for _,poly,color in ribbon(phi):d.polygon(poly,fill=color)
    # Two independent glint accents orbit slowly; no existing pendant or
    # Apple artwork is reconstructed.
    star(d,W*(.78+.05*math.sin(phi)),H*(.13+.026*math.cos(phi)),W*(.070+.008*math.sin(phi)),phi*.5)
    star(d,W*(.21+.035*math.sin(phi+.9)),H*(.48+.045*math.sin(phi)),W*.034,-phi*.5)
    return end_color(im,page)
SCENES=dict(energia=energy,relaxar=relax,descobrir=discover,top100=chart,kpop2025=kpop)
MOTION={
 "energia":"original brush pixels extracted into separate red and amber alpha layers; independent affine motion and moving color light",
 "relaxar":"perspective wave trains, surface normals, moving light reflection and soft atmosphere",
 "descobrir":"six separately rendered paper arch geometries with depth-dependent parallax",
 "top100":"independent ascending blocks and moving cream disc, original red/blue artwork palette",
 "kpop2025":"parametric 3D twisting iridescent ribbon mesh, independent light field and orbiting abstract stars",
}
def make_frame(id,page,i):return SCENES[id](2*math.pi*(i%N)/N,page)
def ui_overlay(title,page):
    # A separate static presentation layer for demonstration, never encoded
    # in the hero asset. Generic placeholders, no invented song membership.
    out=Image.new("RGBA",(W,SCREEN_H));d=ImageDraw.Draw(out)
    # Continue exact fixed lower hero color down the mock list.
    d.rectangle((0,H,W,SCREEN_H),fill=tuple(map(int,rgb(page)))+(255,))
    font=v2.font(title,27,True)
    while d.textlength(title,font=font)>W-44 and font.size>16:font=v2.font(title,font.size-1,True)
    d.text((W/2,627),title,font=font,fill="white",anchor="mm")
    d.text((W/2,663),"Aria",font=v2.font("Aria",18,False),fill="#C2C1C6",anchor="mm")
    d.rounded_rectangle((142,702,338,755),radius=27,fill="#F4F4F6")
    d.polygon([(165,719),(165,739),(181,729)],fill="#18181C")
    d.text((193,717),"Reproduzir",font=v2.font("Reproduzir",16,True),fill="#18181C")
    for x in (95,385):
        d.ellipse((x-23,707,x+23,753),fill=(255,255,255,35))
    d.line((85,730,105,730),fill="white",width=2);d.line((95,720,95,740),fill="white",width=2)
    for x in (377,385,393):d.ellipse((x-2,728,x+2,732),fill="white")
    d.ellipse((20,24,67,71),fill=(0,0,0,95));d.line((49,36,37,48,49,60),fill="white",width=4,joint="curve")
    d.ellipse((413,24,460,71),fill=(0,0,0,95))
    for x in (429,437,445):d.ellipse((x-2,45,x+2,49),fill="white")
    d.text((24,814),"Prévia de layout",font=v2.font("Prévia de layout",17,True),fill="#D5D2D7")
    for i in range(3):
        y=852+i*58
        d.rounded_rectangle((25,y,69,y+44),radius=6,fill=(255,255,255,44))
        d.rounded_rectangle((82,y+6,263,y+14),radius=4,fill=(255,255,255,80))
        d.rounded_rectangle((82,y+23,188,y+29),radius=3,fill=(255,255,255,44))
        d.line((82,y+47,W-26,y+47),fill=(255,255,255,22),width=1)
    return out
def mock(hero,overlay,page):
    m=Image.new("RGB",(W,SCREEN_H),page);m.paste(hero,(0,0))
    return Image.alpha_composite(m.convert("RGBA"),overlay).convert("RGB")
def catalog_mock(art,title):
    p=Image.new("RGB",(W,SCREEN_H),"#080809");d=ImageDraw.Draw(p);q=art.resize((282,282),Image.Resampling.LANCZOS);mask=Image.new("L",q.size);ImageDraw.Draw(mask).rounded_rectangle((0,0,281,281),radius=16,fill=255);p.paste(q,((W-282)//2,300),mask)
    d.text((W/2,620),title,font=v2.font(title,20,True),fill="white",anchor="mm")
    return p
def frame_proof(im):
    b=io.BytesIO();im.convert("RGB").save(b,format="JPEG",quality=75,optimize=True);enc=base64.b64encode(b.getvalue()).decode()
    for i in range(0,len(enc),3500):print("ARIA_MOTION_V2_FRAMES64",enc[i:i+3500],flush=True)
def main():
    ap=argparse.ArgumentParser();ap.add_argument("--out",type=Path,required=True);a=ap.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    squares,static_images=approved(a.out);entries=[];contact=[]
    with tempfile.TemporaryDirectory() as td:
        seq=Path(td);number=0
        for id,pid,title,page in CANDIDATES:
            overlay=ui_overlay(title,page);still=make_frame(id,page,0)
            assert np.array_equal(np.asarray(still),np.asarray(make_frame(id,page,N))),"loop closure"
            assert np.all(np.asarray(still)[-1]==np.array(v2.rgb(page))),"hero bottom not page color"
            hero_frames=[];mean_deltas=[];ref=np.asarray(still,dtype=np.float32)
            staticpage=catalog_mock(static_images[id],title);firstpage=mock(still,overlay,page)
            # Opening a playlist is demonstrated as static catalog art then
            # detail hero with UI overlay; not actual app implementation.
            for i in range(13):
                t=0 if i<7 else (i-6)/7
                p=Image.blend(staticpage,firstpage,t) if t else staticpage;p.save(seq/(f"{number:05d}.png"));number+=1
            for i in range(N):
                hero=make_frame(id,page,i);hero_frames.append(hero);a0=np.asarray(hero)
                assert np.all(a0[-1]==np.array(v2.rgb(page))),"seam at bottom of hero"
                mean_deltas.append(float(np.abs(a0.astype(np.float32)-ref).mean()))
                mock(hero,overlay,page).save(seq/(f"{number:05d}.png"));number+=1
            assert max(mean_deltas)>1.5,(id,"scene motion too weak",max(mean_deltas))
            file=a.out/(id+"-hero-animated.webp")
            # WebP can legitimately coalesce adjacent near-identical frames.
            # Validate the actual RIFF timeline, rather than assume a container
            # frame for every source sample. Escalate encoder fidelity if motion
            # is materially undersampled. No dummy pixels or variable speed.
            def timeline(data):
                assert data[:4]==b"RIFF" and data[8:12]==b"WEBP"
                pos=12;dur=[]
                while pos+8<=len(data):
                    kind=data[pos:pos+4];length=int.from_bytes(data[pos+4:pos+8],"little");assert pos+8+length<=len(data)
                    if kind==b"ANMF":dur.append(int.from_bytes(data[pos+20:pos+23],"little"))
                    pos+=8+length+(length%2)
                return dur
            for quality,lossless in [(75,False),(92,False),(100,True)]:
                hero_frames[0].save(file,format="WEBP",save_all=True,append_images=hero_frames[1:],duration=MS,loop=0,quality=quality,lossless=lossless,method=4,minimize_size=False,kmin=3,kmax=5)
                raw=file.read_bytes();dur=timeline(raw)
                print("ARIA_MOTION_V2_TIMELINE",id,len(dur),sum(dur),max(dur,default=0),len(raw),quality,lossless,flush=True)
                if len(dur)>=90 and sum(dur)==N*MS and max(dur)<=MS*3 and 0<len(raw)<10*1024**2:break
            else:raise AssertionError((id,"insufficient actual WebP time resolution",len(dur),sum(dur),max(dur,default=0),len(raw)))
            fallback=a.out/(id+"-hero-static.webp");hero_frames[0].save(fallback,format="WEBP",quality=88,method=5)
            with Image.open(file) as x:
                assert x.is_animated and x.n_frames==len(dur) and x.size==(W,H),(id,x.n_frames,len(dur),x.size)
                sampled=[];ends=np.cumsum(dur)
                for i in (0,30,60,90,119):
                    x.seek(int(np.searchsorted(ends,i*MS,side="right")));sampled.append(x.convert("RGB").copy())
                assert any(np.abs(np.asarray(sampled[0],dtype=np.int16)-np.asarray(q,dtype=np.int16)).mean()>.8 for q in sampled[1:])
            contact.append((id,[mock(p,overlay,page) for p in sampled]))
            entries.append(dict(id=id,static_catalog=squares[id],hero=dict(file=file.name,sha256=v5.sha(raw),bytes=len(raw),size=[W,H],frames=len(dur),source_samples=N,duration_ms=sum(dur),loop=True,contains_title=False,contains_logo=False,contains_audio=False,page_background=page,static_fallback=dict(file=fallback.name,sha256=v5.sha(fallback.read_bytes()),bytes=fallback.stat().st_size),motion_method=MOTION[id],max_mean_motion_delta=round(max(mean_deltas),3)),scope="visual_concept_only"))
            print("ARIA_MOTION_V2_HERO",id,json.dumps(dict(frames=len(dur),source_samples=N,bytes=len(raw),motion=round(max(mean_deltas),3),page_background=page)),flush=True)
        movie=a.out/"preview-detalhes-silencioso.mp4"
        subprocess.run(["ffmpeg","-hide_banner","-loglevel","error","-y","-framerate","1000/67","-i",str(seq/"%05d.png"),"-an","-c:v","libx264","-crf","23","-pix_fmt","yuv420p","-movflags","+faststart",str(movie)],check=True)
        meta=json.loads(subprocess.check_output(["ffprobe","-v","error","-show_streams","-show_format","-of","json",str(movie)]))
        assert len(meta["streams"])==1 and meta["streams"][0]["codec_type"]=="video" and abs(float(meta["format"]["duration"])-number*MS/1000)<.16
    # Five time points from actual decoded WebP, with the static UI mock.
    tw,th=132,286;sheet=Image.new("RGB",(5*tw+6*8,5*(th+24)+12),"#090909");d=ImageDraw.Draw(sheet)
    for i,(id,frames) in enumerate(contact):
        y=8+i*(th+24);d.text((8,y),id,font=v2.font(id,14,True),fill="white")
        for j,p in enumerate(frames):sheet.paste(p.resize((tw,th),Image.Resampling.LANCZOS),(8+j*(tw+8),y+20))
    sheet.save(a.out/"quadros-detalhe.png",optimize=True);frame_proof(sheet)
    (a.out/"manifest.json").write_text(json.dumps(dict(scope="motion_artwork_v2_pilot_not_runtime_not_published",catalog_static=True,detail_only=True,overlay_external=True,hero_background_extends_page=True,preview_video_silent_review_only=True,entries=entries),ensure_ascii=False,indent=2))
    print("ARIA_MOTION_V2_COMPLETE heroes=5 static_catalog_preserved=5 title_free=true audio=false",flush=True)
if __name__=="__main__":main()
