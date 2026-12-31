import unittest
from uuid import UUID
from aria_period_ranking import rank_period
def row(n,year=1995,credit=None):
    return dict(recording_id=str(UUID(int=n)),year=year,date_evidence="earliest_known_ordinary_group_year",credit=credit or "Artist "+str(n),title="Track "+str(n),video=False)
def vote(r,provider="ams",kind="retrospective_editorial",lo=1990,hi=1999,**extra):
    return dict(dict(recording_id=r["recording_id"],provider=provider,kind=kind,period_start=lo,period_end=hi,verified_source=True,source_id="source",match="unique_isrc_verified"),**extra)
class PeriodRankTest(unittest.TestCase):
    def test_consensus_per_provider_and_no_source_order(self):
        a,b,c,d=row(1),row(2),row(3),row(4,2010)
        v=[vote(a),vote(a,source_id="other"),vote(a,"spotify"),vote(b),vote(c,verified_source=False),vote(d,"ytm")]
        result=rank_period([a,b,c,d],v,1990,1999)
        self.assertEqual([r["recording_id"] for r in result["selected"]],[a["recording_id"],b["recording_id"]])
        self.assertEqual(result["selected"][0]["editorial_sources"],2)
        self.assertEqual(result["date_only"],1)
        self.assertEqual(result,rank_period([d,c,b,a],list(reversed(v)),1990,1999))
    def test_historical_current_and_annual_evidence(self):
        a,b,c,d=row(1),row(2),row(3),row(4,1994)
        v=[vote(a,"ams","historical_chart",1995,1995,chart_region="US",chart_size=100,chart_position=10),
           vote(b,"spotify","current_popularity",1990,1999,measured_year=2026),
           vote(c,"ytm","historical_chart",2026,2026,chart_region="GLOBAL",chart_size=100,chart_position=1),
           vote(d),vote(a,"ytm",match="ambiguous")]
        out=rank_period([a,b,c,d],v,1995,1995)
        self.assertEqual(len(out["selected"]),1)
        self.assertEqual(out["selected"][0]["historical_sources"],1)
        self.assertEqual(out["selected"][0]["evidence_kind"],"historical")
        self.assertEqual(out["date_only"],2)
        self.assertEqual(out["rejected"]["foreign_chart_period"],1)
    def test_diversity_and_unknown_date(self):
        rows=[row(n,credit="Same") for n in range(1,8)]
        rows.append(dict(row(8),date_evidence="edition_year"))
        rows.append(dict(row(9),video=True))
        out=rank_period(rows,[vote(r) for r in rows],1990,1999,100)
        self.assertEqual(len(out["selected"]),3)
        self.assertEqual(out["eligible"],7)
if __name__=="__main__":unittest.main()
