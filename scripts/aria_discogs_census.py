#!/usr/bin/env python3
"""Count a public CC0 Discogs release export in one bounded-memory stream.
No audio, images, user/marketplace content, scraping or identity claims."""
import argparse,collections,gzip,hashlib,json,math,re,sys,unicodedata
from pathlib import Path
from xml.etree import ElementTree as ET

class DigestReader:
    def __init__(self,source):self.source=source;self.hash=hashlib.sha256();self.bytes=0
    def read(self,n=-1):
        data=self.source.read(n);self.hash.update(data);self.bytes+=len(data);return data
class HLL:
    """Approximate cardinality of metadata keys, not unique recordings."""
    def __init__(self,p=16):self.p=p;self.m=1<<p;self.registers=bytearray(self.m)
    def add(self,key):
        h=int.from_bytes(hashlib.blake2b(key,digest_size=8).digest(),"big")
        idx=h>>(64-self.p);w=(h<<self.p)&((1<<64)-1);rank=65-w.bit_length() if w else 65-self.p
        if rank>self.registers[idx]:self.registers[idx]=rank
    def estimate(self):
        m=self.m;raw=(0.7213/(1+1.079/m))*m*m/sum(2.0**-r for r in self.registers)
        zero=self.registers.count(0)
        return round(m*math.log(m/zero) if zero and raw<=2.5*m else raw)
def tag(e):return e.tag.rsplit("}",1)[-1]
def node(e,name):return next((x for x in e if tag(x)==name),None)
def text(e,name):
    n=node(e,name)
    return (n.text or "").strip() if n is not None else ""
def folded(s):
    return " ".join(re.sub(r"[^\w]+"," ",unicodedata.normalize("NFKC",s).casefold()).split())
def artists(e):
    block=node(e,"artists")
    if block is None:return ()
    ids=[]
    for a in block:
        if tag(a)!="artist":continue
        n=folded(text(a,"name"));i=text(a,"id")
        if n in {"various","various artists","unknown artist","no artist","unknown"} or not i.isdigit() or int(i)<=0:continue
        ids.append(i)
    return tuple(sorted(set(ids),key=int))
def duration_secs(s):
    if not s:return None
    parts=s.split(":")
    if not all(x.isdigit() for x in parts) or len(parts) not in (2,3):return None
    seconds=0
    for x in parts:seconds=seconds*60+int(x)
    return seconds if seconds>0 else None
def scan(stream):
    counts=collections.Counter();keys=HLL();duration_keys=HLL();rep_keys=HLL();style_counts=collections.Counter()
    context=ET.iterparse(stream,events=("start","end"))
    event,root=next(context)
    if event!="start" or tag(root)!="releases":raise ValueError("not a release dump")
    for event,e in context:
        if event!="end" or tag(e)!="release":continue
        counts["releases"]+=1
        if not e.get("id","").isdigit():raise ValueError("missing release ID")
        main=node(e,"master_id")
        representative=main is None or (main.text or "").strip() in {"","0"} or main.get("is_main_release")=="true"
        counts["representative_releases"]+=int(representative)
        release_artists=artists(e)
        genre=node(e,"genres")
        non_music=genre is not None and any((x.text or "").strip().casefold()=="non-music" for x in genre)
        styles=node(e,"styles")
        style_names=[(x.text or "").strip() for x in styles] if styles is not None else []
        tracks=node(e,"tracklist")
        if tracks is not None:
            def walk(t,fallback,depth=0):
                counts["all_track_elements"]+=1
                if depth:counts["subtrack_elements"]+=1
                else:counts["top_level_track_elements"]+=1
                own=artists(t) or fallback
                sub=node(t,"sub_tracks")
                if sub is None:sub=node(t,"subtracks")
                children=[x for x in sub if tag(x)=="track"] if sub is not None else []
                if children:
                    counts["index_or_medley_parents"]+=1
                    for child in children:walk(child,own,depth+1)
                    return
                title=text(t,"title");position=text(t,"position");kind=t.get("type_","") or text(t,"type_")
                if not title or not position or kind.casefold() in {"heading","index"}:
                    counts["unpositioned_or_blank_leaf"]+=1;return
                counts["positioned_titled_track_occurrences"]+=1
                if representative:counts["representative_track_occurrences"]+=1
                if non_music:counts["non_music_occurrences"]+=1;return
                counts["non_nonmusic_track_occurrences"]+=1
                if not own:counts["missing_usable_artist_credit"]+=1;return
                title_key=folded(title)
                if not title_key:counts["missing_normalized_title"]+=1;return
                counts["artist_title_occurrences"]+=1
                key=("|".join(own)+"\x1f"+title_key).encode("utf-8")
                keys.add(key)
                if representative:rep_keys.add(key)
                d=duration_secs(text(t,"duration"))
                if d is not None:
                    counts["with_duration"]+=1
                    duration_keys.add(key+b"\x1f"+str(d).encode())
                for s in style_names:style_counts[s]+=1
            for t in tracks:
                if tag(t)=="track":walk(t,release_artists)
        if counts["releases"]%1000000==0:print("DISCOGS_CENSUS_PROGRESS",counts["releases"],counts["positioned_titled_track_occurrences"],file=sys.stderr,flush=True)
        root.clear()
    return dict(counts),{"artist_title_key_estimate":keys.estimate(),"representative_artist_title_key_estimate":rep_keys.estimate(),"artist_title_exact_duration_key_estimate":duration_keys.estimate(),"hll_relative_standard_error":1.04/math.sqrt(keys.m),"top_styles_by_occurrences":style_counts.most_common(30)}
def expected_checksum(path,filename):
    matches=[]
    for line in path.read_text().splitlines():
        p=line.strip().split()
        if len(p)>=2 and p[-1].lstrip("*").split("/")[-1]==filename and re.fullmatch("[a-fA-F0-9]{64}",p[0]):matches.append(p[0].lower())
    if len(matches)!=1:raise ValueError("missing/ambiguous checksum entry")
    return matches[0]
def main():
    p=argparse.ArgumentParser();p.add_argument("--checksum",type=Path,required=True);p.add_argument("--filename",required=True);p.add_argument("--output",type=Path,required=True)
    a=p.parse_args();expected=expected_checksum(a.checksum,a.filename);src=DigestReader(sys.stdin.buffer)
    with gzip.GzipFile(fileobj=src,mode="rb") as gz:counts,estimates=scan(gz)
    if src.hash.hexdigest()!=expected:raise ValueError("download SHA256 mismatch")
    if counts.get("releases",0)<10000000:raise ValueError("incomplete census")
    doc={"scope":"discogs_cc0_release_track_metadata_census_not_unique_recording_count","filename":a.filename,"compressed_bytes":src.bytes,"sha256":expected,"counts":counts,"estimates":estimates,"limitations":["Occurrences may repeat across pressings, editions and compilations; HLL estimates normalized artist-title keys, not unique recordings","Track type/position metadata may not distinguish all non-audio entries; headings and unpositioned entries excluded; Non-Music genre excluded from key estimates","Exact-second duration keys are not identity proof; no MusicBrainz overlap measurement yet"]}
    a.output.write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_DISCOGS_CENSUS "+json.dumps(doc,ensure_ascii=False,sort_keys=True))
if __name__=="__main__":main()
