#!/usr/bin/env python3
"""Aria-owned period relevance. Source lists nominate recordings; their order
is never copied. Historical chart evidence and contemporary retrospectives
are distinct. Date-only samples may remain Panorama, never ranked hits."""
import collections,math
from uuid import UUID

PROVIDERS={"ams","spotify","ytm"}
KINDS={"historical_chart","retrospective_editorial","current_popularity"}
STRONG_MATCH={"unique_isrc_verified","exact_artist_title_duration_unique"}
def canonical_uuid(s):
    try:return str(UUID(s))==s
    except (ValueError,TypeError,AttributeError):return False

def rank_period(canonical,observations,start,end,limit=100):
    if not (1900<=start<=end<=2026 and (start==end or start%10==0 and end==min(start+9,2026)) and 1<=limit<=200):
        raise ValueError("period")
    pool={}
    for r in canonical:
        rid=r.get("recording_id")
        if not canonical_uuid(rid) or type(r.get("year"))!=int or not start<=r["year"]<=end or r.get("date_evidence")!="earliest_known_ordinary_group_year" or not r.get("credit") or not r.get("title") or r.get("video") is not False:continue
        if rid in pool and pool[rid]!=r:raise ValueError("conflicting canonical identity")
        pool[rid]=r
    # Each provider is one voice per evidence kind, independent of number
    # of playlists, storefronts, duplicate occurrences or refreshes.
    votes=collections.defaultdict(dict);rejected=collections.Counter()
    for o in observations:
        rid=o.get("recording_id");p=o.get("provider");kind=o.get("kind")
        if p not in PROVIDERS or kind not in KINDS or o.get("match") not in STRONG_MATCH or o.get("verified_source") is not True or not o.get("source_id") or rid not in pool:
            rejected["unverified_or_ineligible"]+=1;continue
        lo,hi=o.get("period_start"),o.get("period_end")
        if type(lo)!=int or type(hi)!=int or not 1900<=lo<=hi<=2026:
            rejected["invalid_period"]+=1;continue
        year=pool[rid]["year"]
        if kind=="historical_chart":
            # Evidence must be from the period itself. Present day streams
            # of old releases cannot be converted into historic chart rank.
            if not start<=lo<=hi<=end or not lo<=year<=hi or not o.get("chart_region"):
                rejected["foreign_chart_period"]+=1;continue
            n,pos=o.get("chart_size"),o.get("chart_position")
            if type(n)!=int or type(pos)!=int or not 1<=pos<=n<=10000:
                rejected["invalid_chart_position"]+=1;continue
            value=1-(pos-1)/max(1,n)
        elif kind=="retrospective_editorial":
            # A decade editorial can nominate an exact-year recording;
            # it is NOT evidence for a historical chart position.
            if not lo<=year<=hi:
                rejected["foreign_editorial_period"]+=1;continue
            value=1.0 if lo>=start and hi<=end else .6
        else:
            # Aggregate current popularity can support discoverability only.
            # It cannot establish historical popularity or membership.
            if o.get("measured_year")!=2026:
                rejected["unknown_popularity_epoch"]+=1;continue
            value=.25
        key=(p,kind)
        votes[rid][key]=max(votes[rid].get(key,0),value)
    eligible=[]
    for rid,r in pool.items():
        v=votes.get(rid,{})
        historical=sum(x for (p,k),x in v.items() if k=="historical_chart")
        editorial=sum(x for (p,k),x in v.items() if k=="retrospective_editorial")
        current=sum(x for (p,k),x in v.items() if k=="current_popularity")
        if not historical and not editorial:continue
        providers={p for p,k in v if k!="current_popularity"}
        # Our own relevance score, not a historical numerical chart.
        eligible.append(dict(recording_id=rid,year=r["year"],credit=r["credit"],title=r["title"],
            evidence_score=round(3*historical+2*editorial+current,6),historical_sources=sum(k=="historical_chart" for p,k in v),
            editorial_sources=sum(k=="retrospective_editorial" for p,k in v),provider_count=len(providers),
            evidence_kind="historical_and_editorial" if historical and editorial else "historical" if historical else "retrospective"))
    # Deterministic consensus priority with a credit cap, not source order.
    # No copying the order of an existing playlist, no date-only candidates
    # promoted to Hits. Distinct releases are not merged by title.
    eligible.sort(key=lambda r:(-r["provider_count"],-r["evidence_score"],r["recording_id"]))
    counts=collections.Counter();selected=[]
    for r in eligible:
        credit=r["credit"].casefold().strip()
        if counts[credit]>=3:continue
        counts[credit]+=1;selected.append(r)
        if len(selected)==limit:break
    return dict(scope="aria_period_editorial_relevance_not_global_chart",start=start,end=end,
        eligible=len(eligible),selected=selected,rejected=dict(rejected),date_only=len(pool)-len(eligible))
