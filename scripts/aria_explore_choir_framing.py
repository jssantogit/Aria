#!/usr/bin/env python3
"""Preserve five reviewed V3 photographic tiles exactly. Correct only the
illustrated choir fallback: no top crop, no exposed side photo-edges."""
import argparse,base64,io,json,subprocess,zipfile
from pathlib import Path
from PIL import Image,ImageDraw
import aria_editorial_cover_v5 as v5
import aria_explore_cutout_pilot as v1
import aria_explore_cutout_v2 as v2
import aria_explore_cutout_v3 as v3

PIN=(52224860633,"d4c90d2c01419579cc0ba87e8bf90528520c86de",18022905213,"f105298b9c14b20debbe89c3a6bd0ad334360bf25478744c8d89143501955835")
TAG="urban contemporary gospel"
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=False)
    run,head,aid,digest=PIN
    def gh(path):return subprocess.check_output(["gh","api",path])
    r=json.loads(gh(f"repos/{v5.REPO}/actions/runs/{run}"));meta=json.loads(gh(f"repos/{v5.REPO}/actions/artifacts/{aid}"))
    assert r["head_sha"]==head and r["conclusion"]=="success"
    assert meta["workflow_run"]["id"]==run and meta["workflow_run"]["head_sha"]==head and meta["digest"]=="sha256:"+digest and not meta["expired"]
    raw=gh(f"repos/{v5.REPO}/actions/artifacts/{aid}/zip");assert len(raw)<20*1024**2 and v5.sha(raw)==digest
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        m=json.loads(z.read("manifest.json"));assert m["scope"]=="explore_cutout_v3_visual_pilot_not_published"
        bytag={e["tag"]:e for e in m["entries"]};assert len(bytag)==6
        for tag,e in bytag.items():
            for f in e["assets"]:
                b=z.read(f["path"]);assert len(b)==f["bytes"] and v5.sha(b)==f["sha256"]
                if tag!=TAG:(a.out/f["path"]).write_bytes(b)
            id=tag.replace(" ","-");(a.out/(id+"-mask.png")).write_bytes(z.read(id+"-mask.png"))
            if tag!=TAG:e["preserved_from_v3"]=aid
        (a.out/"CRÉDITOS.txt").write_bytes(z.read("CRÉDITOS.txt"))
        (a.out/"recortes-v3-original.png").write_bytes(z.read("recortes.png"))
        previews={}
        for name in ("explorar.png","subgeneros.png"):
            with Image.open(io.BytesIO(z.read(name))) as im:previews[name]=im.convert("RGB")
    e=bytag[TAG];src=e["source"];proof=src["mask"];path=v2.ROOT/"choir-art.png"
    assert v5.sha(path.read_bytes())==src["sha256"]
    with Image.open(path) as raw:im=raw.convert("RGB").resize(tuple(proof["input_size"]),Image.Resampling.LANCZOS)
    subject=im.crop(tuple(proof["bbox"]))
    with Image.open(a.out/"urban-contemporary-gospel-mask.png") as raw:matte=raw.convert("L")
    assert subject.size==matte.size
    base,shadow,title=v3.PALETTES[TAG]
    assets=[];layouts=[];review=[]
    for size,name,preview_name in [((1280,720),"explore-1280x720","explorar.png"),((1024,1024),"relation-1024x1024","subgeneros.png")]:
        w,h=size
        for amount in (.32,.24,.16,.08,0):
            col=v3.tone(subject,matte,base,shadow,amount)
            # Full width, heads never clipped by top, torso extends naturally
            # to lower edge. Both source sides are exactly tile boundaries.
            sh=round(col.height*w/col.width);s=col.resize((w,sh),Image.Resampling.LANCZOS)
            y=max(round(h*.045),h-sh)
            card=Image.new("RGB",size,base);card.paste(s,(0,y),s)
            assert y>=round(h*.045) and y+sh>=h
            layout=dict(subject_bounds=[0,y,w,y+sh],head_boxes=[],all_illustrated_heads_top_preserved=True,source_edge_outside=True,solid_background=base,highlight_mix=amount)
            label=v3.labeled(card,title,layout)
            if label:
                shown,c,bounds=label;layout.update(label_contrast=c,label_bounds=bounds,shadow=False,outline=False,scrim=False)
                assets.append(v1.save(card,a.out,"urban-contemporary-gospel-"+name));layouts.append(layout);review.append(shown);break
        else:raise AssertionError("illustrated fallback title contrast")
        # Replace just the sixth tile of the already-rendered V3 preview.
        # The five photographic tiles, label layout and all assets are exact.
        sheet=previews[preview_name];cw=(900-70-24)//2;ch=round(cw*9/16) if w>h else cw
        tile=shown.resize((cw,ch),Image.Resampling.LANCZOS);mask=Image.new("L",tile.size);ImageDraw.Draw(mask).rounded_rectangle((0,0,cw-1,ch-1),radius=round(cw*.07),fill=255)
        pos=(35+cw+24,35+2*(ch+24))
        sheet.paste(Image.new("RGB",tile.size,"#050505"),pos);sheet.paste(tile,pos,mask);sheet.save(a.out/preview_name,optimize=True)
    e["assets"]=assets;e["landscape"],e["square"]=layouts
    m["scope"]="explore_v3_illustration_framing_revision_not_published";m["preserved_photo_artifact"]=PIN
    (a.out/"manifest.json").write_text(json.dumps(m,ensure_ascii=False,indent=2))
    # Visual proof of corrected illustration only.
    p=Image.new("RGB",(1050,540),"#080808");p.paste(review[0].resize((640,360)),(25,25));p.paste(review[1].resize((340,340)),(690,25));p.save(a.out/"coral-revisado.png",optimize=True)
    b=io.BytesIO();p.convert("RGB").save(b,format="JPEG",quality=78,optimize=True);enc=base64.b64encode(b.getvalue()).decode()
    for i in range(0,len(enc),3500):print("ARIA_CHOIR_PREVIEW64",enc[i:i+3500],flush=True)
    print("ARIA_EXPLORE_CHOIR_COMPLETE preserved_exact_photos=5 revised_illustration=1 assets=12",flush=True)
if __name__=="__main__":main()
