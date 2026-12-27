#!/usr/bin/env python3
"""Read-only editorial organizer study, pinned to sequence 3, not a publication.
The complete admission streams remain untouched. Samples are deliberately bounded
to compare what a 20-card landing looks like, not to cap the underlying catalog.
"""
import argparse, collections, datetime as dt, heapq, json, tempfile
from pathlib import Path
from uuid import UUID
from aria_source_index import read, require
from aria_index_static_projection import selected
from aria_index_genre_supplement_revision import attach_induction,attach_supplement,prepare,merged_rows
from aria_index_query_bank import routes

PAGE=20
FOCUS=("k-pop","progressive metal","rock","technical death metal","v-pop","t-pop")
SIGNED={"reviewed_metallum_artist_genre","wikidata_artist_genre_claim","musicbrainz_signed_artist_json_tag","musicbrainz_signed_community_tag"}
def ident(row):return row["identity"]["id"]
def textkey(s):return " ".join(str(s or "").casefold().split())
def exact_date(row):
    try:return dt.date(row["first_year"],row["first_month"],row["first_day"])
    except (KeyError, TypeError, ValueError):return None
def is_recent(row,today):
    d=exact_date(row)
    return d is not None and today-dt.timedelta(days=180)<=d<=today
def strength(row):
    e=row.get("evidence","")
    if e in SIGNED or (row.get("direct_votes") or 0)>0:return 3
    k=str(row.get("inference_class") or e)
    if "predominant" in k:return 2
    if "provisional" in k:return 0
    if "inferred" in k or (row.get("inference_support") or 0)>0:return 1
    return 0
def rank(row):
    # Evidence first. Votes/support are signals, NOT popularity/chart positions.
    return (strength(row),row.get("direct_votes") or 0,row.get("agreement_bp") or 0,
            row.get("inference_support") or 0,row.get("prior_confirmed") or 0,
            textkey(row.get("title")),ident(row))
def launch_rank(row):
    return (exact_date(row).toordinal(),)+rank(row)
def diverse(rows,n=PAGE,exclude=()):
    excluded=set(exclude);out=[];deferred=[];used=collections.Counter()
    for row in rows:
        if ident(row) in excluded:continue
        # Credit groups are a display-diversity heuristic only, not identity.
        k=textkey(row.get("credit")) or ident(row)
        if used[k]<2:
            out.append(row);used[k]+=1;excluded.add(ident(row))
        else:deferred.append(row)
        if len(out)==n:return out
    return out+[r for r in deferred if ident(r) not in excluded][:n-len(out)]
def sample(row):
    return {k:row[k] for k in ("identity","title","credit","primary_type","first_year","first_month","first_day","evidence","direct_votes","inference_class","inference_support","agreement_bp","source_votes") if k in row}
def study_stream(rows,today,kind):
    n=0;counts=collections.Counter();first=[];top=[];recent=[];latest=0;partial=0;controls={}
    for r in rows:
        n+=1;counts[str(strength(r))]+=1
        if len(first)<PAGE:first.append(r)
        if kind=="artists" and textkey(r.get("title")) in {"rammstein","kansas","rush","dream theater","haken","opeth","twice","newjeans","massive attack","metallica","bts","blackpink","seventeen","stray kids","aespa"}:
            controls[textkey(r.get("title"))]=sample(r)
        # Select sufficient headroom for diverse preview, not amount accessible via pagination.
        key=rank(r)
        if len(top)<2000:heapq.heappush(top,(key,r))
        elif key>top[0][0]:heapq.heapreplace(top,(key,r))
        if kind in ("albums","singles_eps","other_releases"):
            if is_recent(r,today):
                latest+=1;k=launch_rank(r)
                if len(recent)<2000:heapq.heappush(recent,(k,r))
                elif k>recent[0][0]:heapq.heapreplace(recent,(k,r))
            elif r.get("first_year")==today.year and exact_date(r) is None:partial+=1
    head=[r for _,r in sorted(top,key=lambda x:x[0],reverse=True)]
    launch=[r for _,r in sorted(recent,key=lambda x:x[0],reverse=True)]
    return dict(total=n,evidence_strength=dict(counts),first20=[sample(r) for r in first],
                first20_recent=sum(is_recent(r,today) for r in first),
                first20_credits=len({textkey(r.get("credit")) for r in first if r.get("credit")}),
                recent_exact=latest,year_only_or_partial=partial,controls=controls),head,launch
def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--report",type=Path,required=True);p.add_argument("--as-of",required=True);a=p.parse_args()
    today=dt.date.fromisoformat(a.as_of);here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        stage=Path(td);db,m,proof=selected(stage,"genre",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            receipt=attach_induction(db,m,proof,stage);receipt.update(attach_supplement(db,m,proof,stage,read(here/"aria_index_genre_supplement_pins.json")));prepare(db)
            labels={x["title"].casefold():x["id"] for x in routes(db)}
            results={}
            for label in FOCUS:
                route=labels[label];parts={};heads={};launch=[]
                for sec in ("artists","albums","singles_eps","tracks","other_releases"):
                    summary,head,recent=study_stream(merged_rows(db,m,route,sec),today,sec)
                    parts[sec]=summary;heads[sec]=head;launch+=recent
                # Actual day/month/year only, no "now" claim on year-only dates.
                recent=diverse(sorted(launch,key=launch_rank,reverse=True))
                used={ident(r) for r in recent}
                preview={sec:[sample(r) for r in diverse(head,exclude=used if sec in ("albums","singles_eps","other_releases") else ())] for sec,head in heads.items()}
                preview["launches"]=[sample(r) for r in recent]
                actual=parts["tracks"]["total"]
                known={"k-pop":49904,"progressive metal":155770,"technical death metal":26270,"v-pop":3546,"t-pop":2417}
                if label in known:require(known[label]==actual,"sequence 3 track count mismatch "+label)
                results[label]={"sections":parts,"proposed_preview":preview,
                    "launches_total":sum(parts[s]["recent_exact"] for s in ("albums","singles_eps","other_releases"))}
                print("ARIA_EDITORIAL_STUDY "+json.dumps({"genre":label,
                    "totals":{s:v["total"] for s,v in parts.items()},
                    "launches_exact":results[label]["launches_total"],
                    "first20_legacy_recent":sum(parts[s]["first20_recent"] for s in ("albums","singles_eps","other_releases")),
                    "first20_artists":[x["title"] for x in parts["artists"]["first20"][:8]],
                    "ranked_artists":[x["title"] for x in preview["artists"][:8]],
                    "launches":[(x["title"],x.get("credit"),x["first_year"],x["first_month"],x["first_day"]) for x in preview["launches"][:5]],
                    "controls":parts["artists"]["controls"]},ensure_ascii=True),flush=True)
            a.report.parent.mkdir(parents=True,exist_ok=True)
            a.report.write_text(json.dumps(dict(scope="editorial_preview_study_not_production",sequence=3,generation=m["generation"],full_proof_sha256=proof,as_of=a.as_of,sections=results,notes="20 display samples only; no popularity claim, no new memberships or playback."),sort_keys=True,ensure_ascii=False)+"\n")
        finally:db.close()
if __name__=="__main__":main()
