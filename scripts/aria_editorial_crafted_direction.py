#!/usr/bin/env python3
"""Aria art direction study: physical scenes, screenprint and archival photography.
No generated plate, copied vendor cover, or changes to previously accepted artwork."""
import argparse,base64,io,json,math,subprocess,zipfile
from pathlib import Path
import numpy as np
from PIL import Image,ImageDraw,ImageOps,ImageEnhance,ImageFilter
import bpy
from mathutils import Vector
import aria_editorial_style_expansion as p
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity
import aria_editorial_closure_pilot as closure
import aria_editorial_closure_revision as revision

N=1024
def rgb(h):
    s=h.lstrip("#");return tuple((int(s[i:i+2],16)/255)**2.2 for i in (0,2,4))
def material(name,c,metal=0,rough=.45,noise=0,trans=0):
    m=bpy.data.materials.new(name);m.use_nodes=True;n=m.node_tree.nodes;l=m.node_tree.links
    bs=n.get("Principled BSDF");bs.inputs["Base Color"].default_value=(*rgb(c),1);bs.inputs["Metallic"].default_value=metal;bs.inputs["Roughness"].default_value=rough;bs.inputs["Transmission Weight"].default_value=trans
    if noise:
        tex=n.new("ShaderNodeTexNoise");tex.inputs["Scale"].default_value=155;tex.inputs["Detail"].default_value=2
        bump=n.new("ShaderNodeBump");bump.inputs["Strength"].default_value=noise;bump.inputs["Distance"].default_value=.035;l.new(tex.outputs["Fac"],bump.inputs["Height"]);l.new(bump.outputs["Normal"],bs.inputs["Normal"])
    return m
def setmat(o,m):
    o.data.materials.append(m);return o
def cube(name,loc,scale,m,bevel=.08):
    bpy.ops.mesh.primitive_cube_add(size=1,location=loc);o=bpy.context.object;o.name=name;o.dimensions=scale;bpy.ops.object.transform_apply(location=False,rotation=False,scale=True)
    if bevel:
        b=o.modifiers.new("Machined radii","BEVEL");b.width=bevel;b.segments=5
        o.modifiers.new("Weighted normals","WEIGHTED_NORMAL")
    return setmat(o,m)
def cyl(name,loc,r,depth,m,bevel=.035,n=96):
    bpy.ops.mesh.primitive_cylinder_add(vertices=n,radius=r,depth=depth,location=loc);o=bpy.context.object;o.name=name
    if bevel:
        b=o.modifiers.new("Edge radius","BEVEL");b.width=bevel;b.segments=4;o.modifiers.new("Weighted normals","WEIGHTED_NORMAL")
    return setmat(o,m)
def ring(name,loc,R,r,m):
    bpy.ops.mesh.primitive_torus_add(major_segments=96,minor_segments=20,location=loc,major_radius=R,minor_radius=r);o=bpy.context.object;o.name=name
    for f in o.data.polygons:f.use_smooth=True
    return setmat(o,m)
def line(name,points,r,m):
    data=bpy.data.curves.new(name,'CURVE');data.dimensions='3D';data.resolution_u=32;data.bevel_depth=r;data.bevel_resolution=5
    s=data.splines.new('BEZIER');s.bezier_points.add(len(points)-1)
    for b,pt in zip(s.bezier_points,points):b.co=pt;b.handle_left_type='AUTO';b.handle_right_type='AUTO'
    o=bpy.data.objects.new(name,data);bpy.context.collection.objects.link(o);return setmat(o,m)
def text3d(label,loc,width,height,m,font,depth=.13,bevel=.025,rotate=0):
    c=bpy.data.curves.new(label,"FONT");c.body=label;c.font=bpy.data.fonts.load(str(font));c.align_x='CENTER';c.align_y='CENTER';c.extrude=depth;c.bevel_depth=bevel;c.bevel_resolution=4
    o=bpy.data.objects.new(label,c);bpy.context.collection.objects.link(o);o.location=loc;bpy.context.view_layer.update()
    # Nonuniform typographic width is intentional design, not layer replication.
    o.scale.x=width/o.dimensions.x;o.scale.y=height/o.dimensions.y;o.rotation_euler.z=math.radians(rotate);return setmat(o,m)
def aim(o,point):o.rotation_euler=(Vector(point)-o.location).to_track_quat("-Z","Y").to_euler()
def area(name,pos,power,size,color,point=(0,0,0),size_y=None):
    d=bpy.data.lights.new(name,'AREA');d.energy=power;d.color=tuple(int(color[i:i+2],16)/255 for i in (0,2,4));d.shape='RECTANGLE';d.size=size;d.size_y=size_y or size
    o=bpy.data.objects.new(name,d);bpy.context.collection.objects.link(o);o.location=pos;aim(o,point)
def setup(bg,cam,ortho,point=(0,0,0)):
    bpy.ops.wm.read_factory_settings(use_empty=True);s=bpy.context.scene;s.render.engine='CYCLES';s.cycles.device='CPU';s.cycles.samples=48;s.cycles.use_adaptive_sampling=True;s.cycles.adaptive_threshold=.045;s.cycles.use_denoising=True;s.cycles.max_bounces=6
    s.render.resolution_x=N;s.render.resolution_y=N;s.render.resolution_percentage=100;s.render.image_settings.file_format='PNG';s.render.threads_mode='FIXED';s.render.threads=4
    s.view_settings.view_transform='AgX';s.view_settings.look='AgX - Medium High Contrast'
    w=bpy.data.worlds.new("Studio");w.use_nodes=True;w.node_tree.nodes.get("Background").inputs[0].default_value=(.14,.14,.14,1);w.node_tree.nodes.get("Background").inputs[1].default_value=.24;s.world=w
    cube("Seamless stage",(0,0,-.75),(200,200,.25),material("Stage",bg,0,.84,.04),0)
    d=bpy.data.cameras.new("Art-directed camera");o=bpy.data.objects.new("Art-directed camera",d);bpy.context.collection.objects.link(o);o.location=cam;aim(o,point);d.type='ORTHO';d.ortho_scale=ortho;s.camera=o
    return s
def render(s,path):
    s.render.filepath=str(path);bpy.ops.render.render(write_still=True)
    with Image.open(path) as im:assert im.size==(N,N);return im.convert("RGB")
def rap(out,font,decade="90"):
    s=setup("231824",(2.2,-2.2,15),9.9,(0,.12,0))
    face=material("Copper alloy","CB874B",.76,.36,.08);ivory=material("Bone enamel","F1D5A8",.22,.29,.035)
    # Three hierarchic lines, real bevels, substantial extrusion. Larger
    # numerals and decade labels communicate the era at thumbnail scale.
    text3d("RAP",(0,2.15,.21),7.35,2.35,face,font,.23,.016,-4)
    text3d("ANOS",(-2.13,.26,.09),3.15,.64,ivory,font,.10,.009,-4)
    text3d(decade,(.10,-2.12,.30),7.00,2.88,face,font,.30,.014,-4)
    area("Long softbox",(-4,5,9),1450,5,"FFE5CC",size_y=2);area("Cool edge",(5,-3,5),1050,3,"A4B7FF",size_y=6);area("Top fill",(-2,-4,7),650,4,"FFF1C8")
    return render(s,out/"rap-render.png")
def rock(out,font,headline="NOVOS SONS"):
    s=setup("1B2324",(4,-5,13),10.2,(0,0,.1))
    shell=material("Hammered olive charcoal powder coat","53605F",.27,.49,.20);plate=material("Warm contrast enamel","CA5132",.18,.37,.13);metal=material("Machined nickel","A9AAA3",.9,.23,.1);dark=material("Rubber","202025",.0,.58,.12);cream=material("Silkscreen lettering","F7E5BF",0,.6)
    cube("Pedal enclosure",(0,0,.30),(4.85,5.9,1.25),shell,.22)
    cube("Silkscreen panel",(0,0,.961),(4.45,5.45,.055),plate,.13)
    for x in (-1.35,0,1.35):
        cyl("Knurled knob",(x,1.78,1.13),.51,.34,dark,.045,64)
        cyl("Brushed cap",(x,1.78,1.32),.35,.065,metal,.022)
        cube("Indicator",(x,1.99,1.365),(.065,.24,.023),cream,.015)
        for k in range(18):
            a=k*math.tau/18;cube("Knurl",(x+.493*math.cos(a),1.78+.493*math.sin(a),1.14),(.038,.038,.24),metal,.006)
    text3d(headline,(0,.64,1.0),3.53,.36,cream,font,.002,.002)
    text3d("ROCK",(0,-.12,1.0),3.86,1.00,cream,font,.002,.002)
    cyl("Switch collar",(0,-1.85,1.05),.47,.14,metal);cyl("Footswitch",(0,-1.85,1.19),.31,.22,metal)
    for x in (-1.83,1.83):
        for y in (-2.32,2.32):
            cyl("Fastener",(x,y,.995),.115,.055,metal,.008);cube("Screw slot",(x,y,1.03),(.155,.027,.008),dark,.003)
    jack=cyl("Jack",(-2.55,.25,.4),.26,.62,metal);jack.rotation_euler.y=math.pi/2
    line("Instrument cable",[(-2.8,.25,.42),(-3.5,.2,-.48),(-4.2,-.7,-.48),(-3.25,-3.2,-.48),(-.9,-3.8,-.48),(3,-3.6,-.48),(5,-2.6,-.48)],.115,dark)
    area("Stripbox",(-5,5,10),2200,6,"FCE5B5",size_y=2);area("Hard rim",(5,3,6),1300,3,"9FCCFF",size_y=4);area("Front fill",(0,-4,7),500,4,"FFFFFF")
    return render(s,out/"rock-render.png")
def kpop(out,font,subtitle="BRILHO"):
    s=setup("452147",(2.4,-4.5,12),9.6,(0,0,.1))
    pink=material("Hot magenta anodized alloy","D94685",.72,.24,.08);sky=material("Blue pearlescent plastic","7869CF",.39,.24);silver=material("Optical disk","C9D9E7",.91,.18,.05);cream=material("Printed label","FEE8CB",.03,.4);black=material("Label ink","241C44",0,.49)
    # Recognizable collectible CD in a deliberately asymmetric presentation.
    cube("Jewel case",(-1.10,.18,-.39),(5.45,6.18,.42),sky,.18)
    cube("Album insert",(-1.1,.18,-.14),(5.12,5.82,.085),pink,.076)
    # Actual concentric optical disk components are geometry.
    cyl("Disk substrate",(1.1,-.1,.3),2.6,.125,silver,.025,128)
    for i in range(34):
        rr=1.45+i*.032;ring("Optical track",(1.10,-.1,.371),rr,.008,sky if i%4==0 else silver)
    cyl("Label print",(1.10,-.1,.393),1.36,.035,pink,.015,96)
    ring("Hub",(1.10,-.1,.432),.20,.045,cream);cyl("Spindle recess",(1.10,-.1,.422),.13,.018,black,.005)
    text3d("K-POP",(1.1,.52,.421),2.12,.37,cream,font,.002,.002,-10)
    text3d(subtitle,(1.1,-.74,.421),1.65,.24,cream,font,.002,.002,-10)
    # Repeated printed lines, not generic floating charms.
    for i in range(4):
        cube("Printed case stripes",(-2.76,1.5-i*.33,-.08),(.78,.065,.013),cream,.004)
    area("Broad pink reflection",(-4,5,8),1700,5,"FFD2F2",size_y=2.5);area("Blue rim",(5,1,6),1400,3,"91C8FF",size_y=6);area("Warm fill",(0,-5,7),650,4,"FFF2BD")
    return render(s,out/"kpop-render.png")
def inkprint(im,seed):
    r=np.random.default_rng(seed);a=np.array(im,dtype=np.float32);grain=r.normal(0,2.0,(N,N,1));fibres=r.normal(0,1.2,(N,1,1));a=np.clip(a+grain+fibres,0,255);return Image.fromarray(a.astype(np.uint8))
def screen_mpb(fonts):
    im=Image.new("RGB",(N,N),"#E9D6A4");d=ImageDraw.Draw(im)
    # Deliberately limited screenprinting inks, custom geometry and type
    # interacting with leaf forms, not a generic decorative photographic base.
    ink="#183E54";ochre="#D99532";red="#B94336";green="#355B4D"
    d.ellipse((490,-210,1220,520),fill=ochre);d.polygon([(0,1030),(0,680),(355,460),(650,500),(1024,810),(1024,1024)],fill=ink)
    d.ellipse((560,22,985,412),fill=red);d.polygon([(650,1024),(620,190),(675,115),(710,1024)],fill=green)
    for i,(x,y,l) in enumerate([(690,190,255),(685,350,310),(681,500,285),(676,660,300)]):
        d.polygon([(x,y),(x+l,y-130),(x+l-65,y+35),(x+25,y+45)],fill=green if i%2 else red)
        d.polygon([(x,y+55),(x-235,y-30),(x-160,y+85)],fill=ochre if i%2 else red)
    # large headline on cream/blue negative spaces and narrow supporting label.
    t=diversity.type_art(im,"MPB",fonts["display"],[(50,140,510,300)],210,105,inks=((24,62,84),))
    u=diversity.type_art(im,"TROPICAL",fonts["condensed"],[(52,830,510,150),(52,850,510,135)],142,72,inks=((233,214,164),))
    return inkprint(im,13),[t,u]
def dancehall(fonts):
    im=Image.new("RGB",(N,N),"#185046");d=ImageDraw.Draw(im)
    # Broad displaced stripes and rhythmic shapes: oversized print with
    # type as primary image, versus uniform wallpaper.
    for i in range(-4,11):
        x=i*145
        # Terminate the ink stripes before the signature, leaving native green paper.
        if x<680:d.polygon([(x,0),(x+72,0),(x+370,N),(x+298,N)],fill="#D79A30")
    d.polygon([(0,250),(1024,145),(1024,820),(0,995)],fill="#102D29")
    d.polygon([(0,870),(1024,710),(1024,790),(0,950)],fill="#B74638")
    t=diversity.type_art(im,"DANCE\nHALL",fonts["display"],[(65,200,894,480)],265,142,inks=((244,222,162),),align="center")
    return inkprint(im,19),[t]
def photo(out,fonts):
    repo=v5.REPO;aid=18022905213;run=52224860633;digest="f105298b9c14b20debbe89c3a6bd0ad334360bf25478744c8d89143501955835"
    def gh(x):return subprocess.check_output(["gh","api",x])
    a=json.loads(gh(f"repos/{repo}/actions/artifacts/{aid}"));assert a["workflow_run"]["id"]==run and a["digest"]=="sha256:"+digest
    raw=gh(f"repos/{repo}/actions/artifacts/{aid}/zip");assert v5.sha(raw)==digest
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        m=json.loads(z.read("manifest.json"));e=next(e for e in m["entries"] if e["tag"]=="vocal jazz");source=e["source"];mask=Image.open(io.BytesIO(z.read("vocal-jazz-mask.png"))).convert("L")
    record=dict(filename="Sarah Vaughan performing, 1986.jpg",timestamp="2023-10-24T16:37",dimensions=[3862,2590],credit="Aurelio Jose Barrera, Los Angeles Times Photographic Collection, UCLA Library",license="CC BY 4.0",license_url="https://creativecommons.org/licenses/by/4.0/")
    original,credit=diversity.fetch_photo(record);assert credit["sha256"]==source["credit"]["sha256"]
    pr=source["mask"];original.thumbnail((1800,1800),Image.Resampling.LANCZOS);assert list(original.size)==pr["input_size"]
    subject=original.crop(tuple(pr["bbox"]));assert subject.size==mask.size
    im=Image.new("RGB",(N,N),"#D5BA8E");d=ImageDraw.Draw(im);d.rectangle((0,0,N,190),fill="#182A30");d.ellipse((185,210,1020,1045),fill="#A44436")
    t=diversity.type_art(im,"VOZ & JAZZ",fonts["serif"],[(54,54,770,105)],113,75,inks=((242,223,190),))
    # Actual archival photograph, neutral high-contrast ink print.
    gray=ImageEnhance.Contrast(ImageOps.grayscale(subject)).enhance(1.18);subject=ImageOps.colorize(gray,"#182A30","#E7D3AA")
    scale=min(1100/subject.width,840/subject.height);sz=tuple(round(v*scale) for v in subject.size)
    x=N-sz[0]+45;y=N-sz[1];im.paste(subject.resize(sz,Image.Resampling.LANCZOS),(x,y),mask.resize(sz,Image.Resampling.LANCZOS))
    return inkprint(im,27),[t],credit
def main():
    ap=argparse.ArgumentParser();ap.add_argument("--out",type=Path,required=True);args=ap.parse_args();out=args.out;out.mkdir(parents=True,exist_ok=False)
    fonts=v5.load_fonts(out);font=fonts["display"]["path"];entries=[];records=[]
    def add(id,title,method,im,meta):
        mark=p.mark(im);f=closure.save(im,out,id);entries.append(dict(id=id,title=title,method=method,mark=mark,details=meta,files=f,approved=False))
        with Image.open(out/f[0]["path"]) as q:records.append((title,"Aria",q.convert("RGB")))
        print("ARIA_CRAFT_VARIANT",id,"brand_contrast="+str(mark["contrast"]),flush=True)
    # Do not waste render time if print art fails. No generative-image inputs.
    im,t=screen_mpb(fonts);add("mpb-tropical-craft","MPB tropical","designed print",im,t)
    im,t=dancehall(fonts);add("dancehall-craft","Dancehall","designed print",im,t)
    im,t,c=photo(out,fonts);add("voz-jazz-craft","Voz & jazz","licensed archival photo",im,dict(text=t,credit=c))
    (out/"CREDITOS.txt").write_text(f"Sarah Vaughan: {c['credit']} | {c['license']} | {c['source']} | {c['license_url']}; monochrome colorized crop from approved matte. All other images constructed through original geometry and designed print, no generative plates.\n")
    add("rap-anos90-craft","Rap anos 90","Cycles extruded typography",rap(out,font),dict(geometry="font curves bevel and extrusion, physical metallic and enamel materials"))
    add("rock-novos-craft","Novos sons do rock","Cycles object studio",rock(out,font),dict(geometry="pedal enclosure, controls, fasteners, cable, silkscreen"))
    add("kpop-brilho-craft","K-pop: brilho","Cycles object studio",kpop(out,font),dict(geometry="collectible disk, jewel case, actual optical grooves and printed typography"))
    assert len(entries)==6
    revision.contact(out/"catalogo.png",records)
    (out/"manifest.json").write_text(json.dumps(dict(scope="visual_pilot_not_published",original_generated_plates=0,entries=entries),ensure_ascii=False,indent=2))
    with Image.open(out/"catalogo.png") as q:
        q.thumbnail((900,900));b=io.BytesIO();q.convert("RGB").save(b,format="JPEG",quality=82,optimize=True)
    enc=base64.b64encode(b.getvalue()).decode()
    for i in range(0,len(enc),3500):print("ARIA_CRAFT_PREVIEW64",enc[i:i+3500],flush=True)
    print("ARIA_CRAFT_COMPLETE concepts=6 physically_rendered=3 designed_prints=2 archival_photo=1 generated_plates=0",flush=True)
if __name__=="__main__":main()
