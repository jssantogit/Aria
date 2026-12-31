import tempfile
import unittest
from pathlib import Path
from aria_chart_android import export, mature
from aria_chart_ledger import materialize, empty, apply
from test_aria_chart_ledger import row, update


class AndroidProjection(unittest.TestCase):
    def test_complete_window(self):
        start=1770000000
        for elapsed in (0,1,86399,86400,86401):
            self.assertEqual(mature([start,start+elapsed]),elapsed>=86400)
        self.assertFalse(mature([start]))

    def test_quarantine_stale_and_dedup(self):
        state=empty()
        update(state,[row(),row("kr"),row(code="USABC2600002",ident="second")])
        with tempfile.TemporaryDirectory() as folder:
            def project(n):
                db=Path(folder)/str(n)
                materialize(state,db)
                return export(state,db)["rows"]
            self.assertEqual(len(project(1)),2)
            update(state,[row()],2)
            self.assertEqual([r["code"] for r in project(2)],["BRABC2600001"])
            update(state,[row(title="Song (Live)")],3)
            self.assertEqual(project(3),[])


if __name__=="__main__":
    unittest.main()
