import unittest,datetime as dt
from aria_index_editorial_study import exact_date,is_recent,rank,diverse,study_stream
def row(i,**kwargs):return dict(identity={"id":str(i)},title=str(i),**kwargs)
class EditorialStudyTest(unittest.TestCase):
 def test_exact_calendar_and_no_future(self):
  today=dt.date(2026,12,27)
  self.assertFalse(is_recent(row(1,first_year=2026,first_month=12,first_day=None),today))
  self.assertFalse(is_recent(row(2,first_year=2026,first_month=12,first_day=28),today))
  self.assertTrue(is_recent(row(3,first_year=2026,first_month=11,first_day=1),today))
 def test_evidence_first_and_credit_diversity(self):
  direct=row(1,credit="A",direct_votes=1);inferred=row(2,credit="B",evidence="inferred_from_direct_artist_genre",inference_support=100)
  self.assertGreater(rank(direct),rank(inferred))
  self.assertEqual([r["identity"]["id"] for r in diverse([direct,row(3,credit="A"),row(4,credit="A"),inferred],3)],["1","3","2"])
 def test_preserved_total_and_recent(self):
  r=[row(i,credit=str(i%5),first_year=2000,first_month=1,first_day=1) for i in range(25)]+[row(26,credit="C",first_year=2026,first_month=12,first_day=1)]
  result,_,recent=study_stream(r,dt.date(2026,12,27),"albums")
  self.assertEqual(result["total"],26);self.assertEqual(result["first20_recent"],0);self.assertEqual(result["recent_exact"],1);self.assertEqual(recent[0]["identity"]["id"],"26")
