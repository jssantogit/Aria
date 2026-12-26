#!/usr/bin/env python3
"""Deterministic bounded sample of the authenticated open UPC plan.
No provider calls or production identity grants."""
import argparse,json,sqlite3
from pathlib import Path
from aria_source_index import require,read,digest
def sample(db):
    # Spread selections across the release ID range and three ISRC strata.
    high=db.execute("SELECT MAX(id) FROM ams_source_edition").fetchone()[0]
    selected={"all_unique":[],"mixed":[],"none_unique":[]}
    seen=set()
    for bucket in range(8):
        bucket_seen=set()
        candidates=db.execute("""SELECT e.id,hex(e.mbid),e.gtin,e.title,c.name,c.expected_artists
          FROM ams_source_edition e JOIN ams_source_gtin_status s ON s.gtin=e.gtin AND s.editions=1
          JOIN mb.disc_credit c ON c.id=e.credit_id
          WHERE e.id>=? AND c.expected_artists BETWEEN 1 AND 5 ORDER BY e.id LIMIT 1800""",(1+high*bucket//8,))
        for eid,release,gtin,title,credit,ncredit in candidates:
            if eid in seen:continue
            rows=db.execute("""SELECT t.disc_position,t.track_position,t.title,c.name,c.expected_artists,t.duration_ms,
                    hex(r.mbid),r.title, r.id
                FROM ams_source_edition_track t JOIN mb.disc_recording r ON r.id=t.recording AND r.is_video=0
                JOIN mb.disc_credit c ON c.id=t.credit_id WHERE t.edition_id=? ORDER BY t.disc_position,t.track_position""",(eid,)).fetchall()
            count=db.execute("SELECT COUNT(*) FROM ams_source_edition_track WHERE edition_id=?",(eid,)).fetchone()[0]
            if not 2<=len(rows)==count<=20 or len({(r[0],r[1]) for r in rows})!=count or any(not r[5] or not r[2] or not r[3] for r in rows):continue
            tracks=[]
            for disc,pos,t,artist,artist_count,duration,mbid,canonical,rid in rows:
                codes=[r[0] for r in db.execute("SELECT isrc FROM ams_source_unique_isrc WHERE recording=? ORDER BY isrc",(rid,))]
                any_codes=[r[0] for r in db.execute("SELECT isrc FROM mb.disc_isrc WHERE recording=? ORDER BY isrc",(rid,))]
                tracks.append(dict(disc=disc,pos=pos,title=t,canonical_title=canonical,credit=artist,credit_count=artist_count,duration=duration,mbid=mbid.lower(),unique_isrcs=codes,source_isrcs=any_codes))
            n=sum(bool(t["unique_isrcs"]) for t in tracks)
            strata="all_unique" if n==count else "mixed" if n else "none_unique"
            if len(selected[strata])>=6 or strata in bucket_seen:continue
            selected[strata].append(dict(edition=release.lower(),gtin=gtin,title=title,credit=credit,credit_count=ncredit,stratum=strata,tracks=tracks));seen.add(eid);bucket_seen.add(strata)
            if all(len(v)>=6 or k in bucket_seen for k,v in selected.items()):break
        # Prevent later buckets from being skipped by filling only one stratum.
        if all(len(v)>=6 for v in selected.values()):break
    rows=[row for group in selected.values() for row in group]
    require(rows and len({r["gtin"] for r in rows})==len(rows)<=18,"bounded unique edition sample")
    return rows
def main():
    p=argparse.ArgumentParser()
    for k in ("plan","plan-manifest","mb","mb-manifest","output"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();pm=read(a.plan_manifest);mm=read(a.mb_manifest)
    require(pm["scope"]=="global_musicbrainz_edition_and_unique_isrc_plan_not_provider_verified" and mm["scope"]=="global_musicbrainz_unified_candidate_not_production" and pm["source_database_sha256"]==mm["database_sha256"] and digest(a.plan)==pm["database_sha256"] and digest(a.mb)==mm["database_sha256"],"plan and source provenance")
    with sqlite3.connect(a.plan.resolve().as_uri()+"?mode=ro&immutable=1",uri=True) as db:
        db.execute("ATTACH DATABASE ? AS mb",(a.mb.resolve().as_uri()+"?mode=ro&immutable=1",));rows=sample(db)
    doc={"scope":"bounded_open_musicbrainz_upc_edition_sample","rows":rows}
    a.output.write_text(json.dumps(doc,ensure_ascii=False,separators=(",",":")))
    print("ARIA_UPC_SAMPLE",json.dumps({"editions":len(rows),"tracks":sum(len(r["tracks"]) for r in rows),"strata":{s:sum(r["stratum"]==s for r in rows) for s in ("all_unique","mixed","none_unique")}}))
if __name__=="__main__":main()
