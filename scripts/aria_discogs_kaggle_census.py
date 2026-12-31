#!/usr/bin/env python3
"""Streaming census for independently published CC0 flattened Discogs CSV.
Flattening loses track-level artist alignment when multiple artist IDs occur;
only use conservative one-artist, aligned title/position rows for key estimates."""
import argparse,collections,csv,hashlib,io,itertools,json,sys
from pathlib import Path
from stream_unzip import stream_unzip
from aria_discogs_census import HLL,folded,duration_secs

def values(raw):
    if not raw:return []
    if raw.startswith("["):
        try:
            v=json.loads(raw)
            if isinstance(v,list) and all(isinstance(x,str) for x in v):return v
        except ValueError:pass
    return [raw]
class ChunkStream(io.RawIOBase):
    def __init__(self,chunks):self.chunks=iter(chunks);self.pending=memoryview(b"");self.bytes=0;self.sha=hashlib.sha256()
    def readable(self):return True
    def readinto(self,b):
        if not self.pending:
            try:self.pending=memoryview(next(self.chunks))
            except StopIteration:return 0
        n=min(len(b),len(self.pending))
        b[:n]=self.pending[:n];self.sha.update(self.pending[:n]);self.bytes+=n;self.pending=self.pending[n:]
        return n
def census(file):
    csv.field_size_limit(32*1024*1024)
    reader=csv.DictReader(file)
    header=reader.fieldnames or []
    required={"tracklist_track_title","tracklist_track_position","artists_artist_id"}
    if not set(header)&{"release_id","releases_release_id"}:raise ValueError("missing release identity column")
    if not required.issubset(header):raise ValueError("missing track metadata columns: "+str(sorted(required-set(header)))+"; columns="+",".join(header)[:4000])
    print("DISCOGS_MIRROR_COLUMNS",json.dumps(sorted(header)),flush=True)
    counts=collections.Counter();keys=HLL();duration_keys=HLL()
    for row in reader:
        if None in row:raise ValueError("malformed CSV row")
        counts["releases"]+=1
        titles=values(row.get("tracklist_track_title",""))
        positions=values(row.get("tracklist_track_position",""))
        durations=values(row.get("tracklist_track_duration",""))
        sub=values(row.get("sub_tracks_track_title",""))
        counts["main_track_title_entries"]+=len(titles)
        counts["position_entries"]+=len(positions)
        counts["subtrack_title_entries"]+=len(sub)
        if len(titles)!=len(positions):
            counts["releases_with_unaligned_titles_positions"]+=1
            continue
        tracks=[(t,p,i) for i,(t,p) in enumerate(zip(titles,positions)) if t.strip() and p.strip()]
        counts["aligned_positioned_title_entries"]+=len(tracks)
        ids={i for i in values(row.get("artists_artist_id","")) if i.isdigit()}
        if len(ids)!=1:
            counts["aligned_entries_multi_or_unknown_artist"]+=len(tracks);continue
        artist=next(iter(ids))
        if artist in {"0","194","355","118760"}:
            counts["aligned_entries_placeholder_artist"]+=len(tracks);continue
        if "non-music" in {g.casefold() for g in values(row.get("genres_genre",""))}:
            counts["nonmusic_aligned_entries"]+=len(tracks);continue
        for t,p,i in tracks:
            title=folded(t)
            if not title:continue
            counts["conservative_single_artist_aligned_entries"]+=1
            key=(artist+"\x1f"+title).encode();keys.add(key)
            if len(durations)==len(titles):
                d=duration_secs(durations[i])
                if d is not None:
                    counts["conservative_aligned_duration_entries"]+=1
                    duration_keys.add(key+b"\x1f"+str(d).encode())
        if counts["releases"]%1000000==0:print("DISCOGS_MIRROR_PROGRESS",counts["releases"],counts["main_track_title_entries"],file=sys.stderr,flush=True)
    return dict(counts),{"single_artist_title_key_estimate":keys.estimate(),"single_artist_title_exact_duration_key_estimate":duration_keys.estimate()}
def main():
    p=argparse.ArgumentParser();p.add_argument("--output",type=Path,required=True);p.add_argument("--expected-size",type=int,required=True);a=p.parse_args()
    digest=hashlib.sha256();archive_bytes=0
    def chunks():
        nonlocal archive_bytes
        while data:=sys.stdin.buffer.read(1024*1024):
            digest.update(data);archive_bytes+=len(data);yield data
    files=0
    source=chunks();first=next(source,b"")
    if not first:raise ValueError("empty download")
    all_chunks=itertools.chain([first],source)
    # Kaggle single-file endpoint may return raw CSV rather than ZIP.
    zipped=first.startswith(b"PK\\x03\\x04")
    members=stream_unzip(all_chunks) if zipped else [(b"discogs_20261201_releases.csv",a.expected_size,all_chunks)]
    for name,size,unzipped in members:
        if name.decode("utf-8").split("/")[-1]!="discogs_20261201_releases.csv":raise ValueError("unexpected archive member")
        if files!=0 or size not in (None,a.expected_size):raise ValueError("unexpected archive member size")
        stream=ChunkStream(unzipped)
        with io.TextIOWrapper(io.BufferedReader(stream),encoding="utf-8-sig",newline="") as f:counts,estimates=census(f)
        if stream.bytes!=a.expected_size:raise ValueError(f"CSV byte count {stream.bytes} != public file metadata {a.expected_size}")
        digest_csv=stream.sha.hexdigest();files+=1
    if files!=1 or counts.get("releases",0)<10000000:raise ValueError("incomplete mirror census")
    doc={"scope":"discogs_cc0_flattened_csv_census_not_unique_recordings","dataset":"ofurkancoban/discogs-data-dumps-december-2026","csv_bytes":a.expected_size,"csv_sha256":digest_csv,"download_encoding":"zip" if zipped else "csv","download_bytes":archive_bytes,"download_sha256":digest.hexdigest(),"counts":counts,"estimates":estimates,"limitations":["Flattened CSV omits blank entries and combines track and release artist fields; titles and positions counted separately; only aligned one-artist rows used for conservative keys","Keys are not distinct recording identities; multiple versions and same titles can collide","No MusicBrainz de-duplication or playback authority; source mirror exact CSV size and full download SHA recorded; ZIP CRC verified when applicable, not official XML checksum"]}
    a.output.write_text(json.dumps(doc,sort_keys=True)+"\n");print("ARIA_DISCOGS_MIRROR_CENSUS",json.dumps(doc,sort_keys=True))
if __name__=="__main__":main()
