import json
import sqlite3
import unittest
from tempfile import TemporaryDirectory
from pathlib import Path
from aria_chart_pipeline import run, save, trusted
from aria_index_catalog_reconciliation import improved_row
from aria_recording_identity import catalog_identity


class PipelineTests(unittest.TestCase):
    def test_identity_separate_from_identifier(self):
        sample = dict(sample_id="x", route="all", tier="A", mb_http="dump", title="Song",
                      credit="Artist", isrcs=["USABC2300001"], duration_ms=180000, search_complete=True)
        song = dict(id="42", title="Song", artist="Artist", isrc=sample["isrcs"][0], duration_ms=180000)
        self.assertEqual(improved_row(dict(sample,candidates=[song]))["recording_identity"], "verified_isrc")
        for change, expected in [(dict(is_video=True),"video_only_id"),
                                 (dict(duration_ms=200000),"id_metadata_disagreement"),
                                 (dict(title="Song (Live)"),"id_metadata_disagreement")]:
            row = improved_row(dict(sample,candidates=[dict(song,**change)]))
            self.assertEqual(row["identity_status"],"AMS_ISRC_MATCH")
            self.assertEqual(row["recording_identity"],expected)
        self.assertEqual(catalog_identity(sample,[song,dict(song,id="43")]),"shared_isrc")
        self.assertEqual(catalog_identity(sample,[song,dict(song,title="Other")]),"id_conflict")

    def test_trusted_source(self):
        a = dict(expired=False,name="aria-reference-link-candidate-inventory",
                 workflow_run=dict(id=1,head_sha="abc",repository_id=2,head_repository_id=2))
        r = dict(id=1,head_sha="abc",repository=dict(id=2,full_name="owner/repo"),
                 path=".github/workflows/aria-reference-link-inventory.yml",event="push",
                 conclusion="success",head_branch="main")
        self.assertTrue(trusted(a,r,"owner/repo"))
        for key in ("event","path","head_sha","conclusion","head_branch"):
            self.assertFalse(trusted(a,dict(r,**{key:"unexpected"}),"owner/repo"))
        self.assertFalse(trusted(dict(a,expired=True),r,"owner/repo"))

    def test_fresh_batch_and_empty_queue(self):
        for status in ("verified_native","no_match"):
            with TemporaryDirectory() as d:
                root = Path(d)
                chart = [dict(id="1", market="mx",title="Track",credit="Band",album="EP",
                              isrc="MXABC2300001",duration_ms=150000)]
                save(root,"charts.json",chart)
                save(root,"reference.json",{})
                save(root,"gap-search.json",["stale"])
                calls = []
                def audit(db,links,chart,batch):
                    row = dict(status=status,market="mx",ams="1")
                    batch.add(chart[0],row,{},set(),None)
                    return [row]
                def collect(root,task,*files):
                    calls.append(task)
                    empty = [dict(provider=p,market="mx",ams="1",state="empty",hits=[])
                             for p in ("spotify","youtube_music")]
                    if task == "AriaChartGapTest":
                        return [empty]
                    self.assertEqual(json.loads((root/"pending.json").read_text()),chart)
                    return [{"rows":[]},empty]
                run(root,chart,None,None,audit,"gen",{},collect)
                report = json.loads((root/"enrichment.json").read_text())
                self.assertFalse(report["publish"])
                self.assertEqual(calls, [] if status=="verified_native" else ["AriaChartGapTest","AriaLocaleTest"])
                self.assertEqual(len(report["rows"]), int(status=="no_match"))
                self.assertNotIn("stale",(root/"gap-search.json").read_text())


if __name__=="__main__":
    unittest.main()
