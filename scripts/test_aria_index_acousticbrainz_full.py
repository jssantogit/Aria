import io,json,sqlite3,tarfile,unittest
from aria_index_acousticbrainz_full import SCHEMA,rollup_archive,iterrows,merge_rows,merge_with_quarantine,stats_row
from aria_index_acoustic_sources import AB_SCHEMA,ab_scan
from collections import Counter
class FullRollupTest(unittest.TestCase):
    def test_merged_model_disagreement_and_duplicate_ordinals(self):
        def make(ordinal,label,p):
            raw=sqlite3.connect(":memory:");raw.executescript(AB_SCHEMA)
            models=json.dumps({"genre_dortmund":{"label":label,"p":p}})
            raw.execute("INSERT INTO ab_model_evidence VALUES(?,?,?,?)",(b"x"*16,ordinal,models,'{"extractor":"2.0"}'))
            result=sqlite3.connect(":memory:");rollup_archive(raw,result)
            return next(iterrows(result))
        a=make(0,"metal",0.91);b=make(1,"rock",0.72)
        v=merge_rows([a,b]);self.assertEqual(json.loads(v[1]),[0,1])
        self.assertEqual(json.loads(v[4])["genre_dortmund"],{"metal":[1,910000,910000,910000],"rock":[1,720000,720000,720000]})
        counts=Counter();stats_row(counts,v)
        self.assertEqual(counts["recordings_with_model_disagreement"],1)
        self.assertEqual(counts["submissions"],2)
        with self.assertRaises(ValueError):merge_rows([a,a])

    def test_source_duplicate_evidence_is_preserved_and_conflicts_not_scored(self):
        stream=io.BytesIO()
        mbid="0b3a44d4-0ccd-49dc-a9a9-cc97a2eeb1bc"
        with tarfile.open(fileobj=stream,mode="w") as tar:
            for ordinal,label in [(0,"metal"),(0,"metal"),(1,"metal"),(1,"rock")]:
                raw=json.dumps({"highlevel":{"genre_dortmund":{"value":label,"probability":0.9}}}).encode()
                member=tarfile.TarInfo(f"highlevel/{mbid}-{ordinal}.json");member.size=len(raw)
                tar.addfile(member,io.BytesIO(raw))
        stream.seek(0);db=sqlite3.connect(":memory:")
        counts=ab_scan(stream,db,audit_duplicates=True)
        self.assertEqual(counts["submissions"],4);self.assertEqual(counts["stored_submission_keys"],2)
        self.assertEqual(counts["duplicate_submission_keys"],2);self.assertEqual(counts["duplicate_conflicting_keys"],1)
        self.assertEqual(counts["duplicate_identical_only_keys"],1)
        self.assertEqual(db.execute("SELECT SUM(occurrences) FROM ab_duplicate_variant").fetchone()[0],4)
        self.assertEqual(db.execute("SELECT models FROM ab_model_evidence WHERE ordinal=1").fetchone()[0],"{}")
        out=sqlite3.connect(":memory:");rollup_archive(db,out)
        row=next(iterrows(out));self.assertEqual(row[2],1)
        counts=Counter();merged=merge_with_quarantine(out,[(0,row),(1,row)],counts)
        self.assertEqual(json.loads(merged[1]),[0,1]);self.assertEqual(merged[2],0)
        self.assertEqual(counts["crosspart_duplicate_occurrences"],2)
        self.assertEqual(out.execute("SELECT COUNT(*) FROM ab_crosspart_quarantine").fetchone()[0],2)

    def test_no_duplicates_produces_explicit_zero_accounting(self):
        stream=io.BytesIO()
        with tarfile.open(fileobj=stream,mode="w") as tar:
            raw=b'{}'
            member=tarfile.TarInfo("highlevel/0b3a44d4-0ccd-49dc-a9a9-cc97a2eeb1bc-0.json");member.size=len(raw)
            tar.addfile(member,io.BytesIO(raw))
        stream.seek(0)
        raw=sqlite3.connect(":memory:")
        counts=ab_scan(stream,raw,audit_duplicates=True)
        self.assertEqual(counts["duplicate_submission_keys"],0)
        self.assertEqual(counts["duplicate_conflicting_keys"],0)
        self.assertEqual(counts["stored_submission_keys"],1)
