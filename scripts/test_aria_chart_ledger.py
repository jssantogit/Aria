import json
import sqlite3
import tempfile
import unittest
from pathlib import Path
from aria_chart_ledger import empty, apply, materialize
from aria_chart_checkpoint import allowed


def row(market="br", code="BRABC2600001", ident="audio", title="Song"):
    return dict(status="new_recording_candidate",baseline="no_match",market=market,
        metadata=dict(id="apple"+code,title=title,credit="Band",duration_ms=120000,isrc=code),
        providers=dict(ams="apple"+code,youtube_music=ident),issues=[],recording=None)


def update(state, rows, n=1, generation="gen"):
    return apply(state,dict(rows=rows,generation=generation,chart_digest=str(n)),[],str(n),n*86400)


class Ledger(unittest.TestCase):
    def test_market_dedup_and_replay(self):
        s=empty()
        rows=[row(),row("kr")]
        self.assertEqual(update(s,rows)["added"],1)
        original=json.dumps(s,sort_keys=True)
        self.assertEqual(update(s,rows),{"replay":1})
        self.assertEqual(json.dumps(s,sort_keys=True),original)
        update(s,[row(ident="other")],2)
        r=s["recordings"]["BRABC2600001"]
        self.assertEqual(r["observations"],2)
        self.assertEqual(set(r["markets"]),{"br","kr"})
        self.assertEqual(r["providers"]["youtube_music"],["audio","other"])
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/"test.db"
            self.assertEqual(materialize(s,p)["new"],1)
            db=sqlite3.connect(p)
            self.assertEqual(db.execute("SELECT count(*) FROM provider").fetchone()[0],3)
            db.close()

    def test_collision_quarantines_both_and_preserves_history(self):
        for together in [True,False]:
            s=empty()
            other=row(code="USABC2600001")
            if together:
                update(s,[row(),other])
            else:
                update(s,[row()])
                update(s,[other],2)
            self.assertEqual(len(s["conflicts"]),2)
            with tempfile.TemporaryDirectory() as d:
                self.assertEqual(materialize(s,Path(d)/"c.db")["active"],0)

    def test_reject_weak_evidence_versions_and_mixed_generations(self):
        s=empty()
        weak=row()
        del weak["providers"]["youtube_music"]
        update(s,[weak])
        self.assertFalse(s["recordings"])
        s=empty()
        update(s,[row()])
        update(s,[row(title="Song (Live)")],2)
        self.assertIn("incompatible_metadata",s["conflicts"]["BRABC2600001"])
        with self.assertRaises(ValueError):
            update(s,[],3,"other")

    def test_existing_recording_and_review(self):
        s=empty()
        r=dict(row(),status="supported_recording",recording="00000000-0000-0000-0000-000000000001")
        update(s,[r])
        update(s,[dict(r,status="review")],2)
        self.assertTrue(s["conflicts"])
        update(s,[r],3)
        self.assertFalse(s["conflicts"])
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(materialize(s,Path(d)/"c.db")["linked"],1)

    def test_provenance(self):
        run=dict(conclusion="success",head_branch="main",event="schedule",
            path=".github/workflows/aria-reverse-audit.yml",repository=dict(full_name="a/b",id=1),
            head_repository=dict(id=1))
        self.assertTrue(allowed(run,"a/b","main"))
        for bad in [dict(head_repository=dict(id=2)),dict(event="pull_request"),dict(conclusion="failure")]:
            self.assertFalse(allowed(dict(run,**bad),"a/b","main"))


if __name__=="__main__":
    unittest.main()
