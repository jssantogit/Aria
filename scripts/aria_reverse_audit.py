"""Metadata-only reverse audit. No admission, merge or publication."""
import json,sqlite3,tempfile,os,re
from collections import Counter,defaultdict
from pathlib import Path
from uuid import UUID
from aria_index_recording_aliases import title_key as norm
from aria_source_index import read,require,digest

MARKETS=("br","us","jp","kr")
def decide(owners,native,linked,verified,similar,videos):
    if linked and native is None:return "native_outside_snapshot"
    if native is not None and owners and native not in owners:return "id_conflict"
    if len(owners)>1:return "shared_isrc"
    target=next(iter(owners),native)
    if target is not None:
        if target in videos:return "video_only_id"
        if target in verified:return "verified_isrc" if owners else "verified_native"
        return "id_metadata_disagreement"
    if len(verified)>1:return "multiple_metadata_candidates"
    if verified:return "unique_metadata_candidate"
    return "partial_metadata" if similar else "no_match"

def audit(db,links,chart,enrichment=None):
    from aria_chart_enrichment import credit as credit_key, signature
    codes={x["isrc"] for x in chart}
    owners=defaultdict(set)
    for rid,k in db.execute("SELECT recording,isrc FROM base.disc_isrc WHERE isrc IN ("+",".join("?" for _ in codes)+")",sorted(codes)):
        owners[k].add(rid)
    print("GLOBAL_ISRC",len(codes),len(owners),flush=True)
    results=[]
    for x in chart:
        key=norm(x["title"]);artist=norm(x["credit"]);duration=x["duration_ms"]
        codeset=owners.get(x["isrc"],set())
        link=links.execute("SELECT mbid FROM candidate_links WHERE kind='recording' AND provider='ams' AND native_id=?",(x["id"],)).fetchone()
        native=None
        if link:
            row=db.execute("SELECT id FROM base.disc_recording WHERE mbid=?",(UUID(link[0]).bytes,)).fetchone()
            if row:native=row[0]
        strong=set(codeset)
        if native is not None:strong.add(native)
        ids={r[0] for r in db.execute("""SELECT recording FROM search.recording_search WHERE title_key=?
            UNION SELECT entity_id FROM aliases.mb_explicit_alias WHERE kind='recording' AND title_key=?
            UNION SELECT recording FROM aliases.mb_recording_edition_title WHERE title_key=?""",(key,key,key))} if key else set()
        verified=set();similar=set();videos=set();albums=set();reasons=set();details={};pool={};identities={}
        allids=sorted(ids|strong)
        for start in range(0,len(allids),500):
            chunk=allids[start:start+500]
            sql="""SELECT r.id,r.mbid,r.title,c.name,r.duration_ms,r.is_video,r.credit_id FROM base.disc_recording r
                JOIN base.disc_credit c ON c.id=r.credit_id WHERE r.id IN ("""+",".join("?" for _ in chunk)+")"
            for rid,mbid,title,credit,ms,video,cid in db.execute(sql,chunk):
                if rid in strong:identities[rid]=str(UUID(bytes=mbid))
                if video:
                    videos.add(rid);continue
                same_title=bool(key and (rid in ids or norm(title)==key))
                same_artist=bool(artist and artist==norm(credit))
                near=bool(duration and ms and duration>0 and ms>0 and abs(ms-duration)<=2000)
                if not same_artist and artist and (near or rid in strong):
                    names=list(db.execute("""SELECT a.id,a.name,ca.printed_name FROM base.disc_credit_artist ca
                        JOIN base.disc_artist a ON ca.artist=a.id WHERE ca.credit=?""",(cid,)))
                    if len(names)==1:
                        aid,name,printed=names[0]
                        same_artist=artist in (norm(name),norm(printed)) or bool(db.execute(
                            "SELECT 1 FROM aliases.mb_explicit_alias WHERE kind='artist' AND entity_id=? AND title_key=? LIMIT 1",(aid,artist)).fetchone())
                if rid in strong:
                    if not same_title:reasons.add("title")
                    if not same_artist:reasons.add("credit")
                    if not near:reasons.add("duration")
                expanded=same_title and near and (same_artist or bool(credit_key(x["credit"]) and credit_key(x["credit"])==credit_key(credit)))
                if near and rid in strong and not expanded and credit and artist:
                    expanded=signature(x["title"],x["credit"])==signature(title,credit)
                if not (rid in strong or same_artist or near):continue
                album=norm(x["album"])
                if album and any(norm(a[0])==album for a in db.execute("""SELECT g.title FROM base.disc_group_recording gr
                     JOIN base.disc_group g ON g.id=gr.release_group WHERE gr.recording=?""",(rid,))):albums.add(rid)
                if same_title and same_artist and near:verified.add(rid)
                if same_title and (same_artist or (near and rid in albums)):similar.add(rid)
                details[rid]=str(UUID(bytes=mbid))
                if expanded:pool[details[rid]]=rid in albums
        status=decide(codeset,native,bool(link),verified,similar,videos)
        target=next(iter(codeset),native)
        candidate=target if status.startswith("verified_") else next(iter(verified)) if status=="unique_metadata_candidate" else None
        results.append(dict(market=x["market"],ams=x["id"],status=status,isrc_owners=len(codeset),native_link=bool(link),
            title_hits=len(ids),metadata_hits=len(verified),album_supported=candidate in albums,reasons=sorted(reasons),
            recording=details.get(candidate),release_date=x.get("release_date")))
        if enrichment:
            enrichment.add(x,results[-1],pool,{identities[i] for i in codeset},identities.get(native))
    return results

def main():
    from aria_index_static_projection import selected,NEEDED
    from aria_index_restore import fetch,validate_lookup
    from aria_authorial_composition import GEN,PROOF
    root=Path(os.environ["RUNNER_TEMP"])
    chart=read(root/"charts.json")
    require(len(chart)==400 and all(len({r["id"] for r in chart if r["market"]==m})==100 for m in MARKETS),"incomplete charts")
    for r in chart:
        r["isrc"]=r["isrc"].upper().replace("-","")
        require(re.fullmatch("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}",r["isrc"]),"invalid ISRC")
    ref=Path("index-ref/scripts")
    with tempfile.TemporaryDirectory(dir=root) as td:
        stage=Path(td);pp=read(ref/"aria_index_restore_proof_pins.json")
        NEEDED["reverse"]=("base","aliases")
        db,m,full=selected(stage,"reverse",read(ref/"aria_index_full_package_pins.json"),pp)
        require(m["generation"]==GEN and full==PROOF,"base lineage")
        folder=fetch(pp["lookup"],stage,"title-lookup",{"title-lookup.sqlite","manifest.json","proof.json"})
        glob=read(stage/"global-receipt"/"global-catalog-proof.json")
        validate_lookup(folder,stage/"full-receipt"/"full-proof.json",m,glob)
        db.execute("ATTACH DATABASE ? AS search",((folder/"title-lookup.sqlite").resolve().as_uri()+"?mode=ro&immutable=1",))
        links=sqlite3.connect((root/"reference-links-candidate.sqlite").as_uri()+"?mode=ro&immutable=1",uri=True)
        counts={k:glob["checks"][k]["source_rows"] for k in ("recordings","videos")}
        print("INDEX_COUNTS",counts,flush=True)
        from aria_chart_enrichment import Enrichment, Localized
        search=root/"gap-search.json"
        editions=root/"editions.json"
        labels=root/"locales.json"; local_search=root/"local-search.json"
        localized=None
        if labels.exists() or local_search.exists():
            localized=Localized(chart,read(labels)["rows"],read(local_search))
            require(len(localized.groups)==75,"wrong retry cohort")
            variants=[v for group in localized.variants.values() for v in group]
            if variants:audit(db,links,variants,localized)
        enrichment=Enrichment(read(search),links,read(editions) if editions.exists() else [],localized) if search.exists() else None
        rows=audit(db,links,chart,enrichment)
        if enrichment:
            (root/"enrichment.json").write_text(json.dumps(dict(generation=GEN,chart_digest=digest(root/"charts.json"),
                locale_digests=[digest(labels),digest(local_search)] if localized else [],
                edition_digest=digest(editions) if editions.exists() else None,search_digest=digest(search),publish=False,rows=enrichment.report()),sort_keys=True))
        for market in (*MARKETS,"all"):
            group=[r for r in rows if market=="all" or r["market"]==market]
            print("REVERSE",market,dict(Counter(r["status"] for r in group)),
                "isrc",sum(r["isrc_owners"]>0 for r in group),"native",sum(r["native_link"] for r in group),
                "album",sum(r["album_supported"] for r in group),"disagreement",dict(Counter(s for r in group for s in r["reasons"])),flush=True)
        print("UNIQUE_AMS",len({r["ams"] for r in rows}))
        (root/"reverse-report.json").write_text(json.dumps(dict(generation=GEN,counts=counts,chart_digest=digest(root/"charts.json"),rows=rows),sort_keys=True))
        db.close();links.close()
if __name__=="__main__":main()
