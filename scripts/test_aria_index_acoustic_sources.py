import gzip,io,json,sqlite3,tarfile,tempfile,unittest
from pathlib import Path
from aria_index_acoustic_sources import ab_record,ab_scan,ac_scan,AC_SCHEMA
MBID="0b3a44d4-0ccd-49dc-a9a9-cc97a2eeb1bc"
class AcousticSourcesTest(unittest.TestCase):
    def test_highlevel_descriptor_is_typed_not_canonical_genre(self):
        doc={"highlevel":{"genre_dortmund":{"value":"metal","probability":0.91,"all":{"metal":0.91,"rock":0.09}},"mood_happy":{"value":"happy","probability":0.4},"other":{"value":"junk","probability":1},"genre_invalid":{"value":"x","probability":1.5}},"metadata":{"version":{"extractor":"music 2.0"}}}
        path=f"highlevel/0b/3/{MBID}-0.json"
        row=ab_record(path,doc)
        self.assertEqual(ab_record("acousticbrainz-highlevel-sample-20220623/"+path,doc),row)
        with self.assertRaises(ValueError):ab_record("../"+path,doc)
        no_version=ab_record(path,dict(doc,metadata=None))
        self.assertEqual(json.loads(no_version[2]),json.loads(row[2]))
        self.assertEqual(json.loads(no_version[3]),{})
        self.assertEqual(json.loads(ab_record(path,{"highlevel":None,"metadata":None})[2]),{})
        self.assertEqual(json.loads(ab_record(path,None)[2]),{})
        self.assertEqual(set(json.loads(row[2])),{"genre_dortmund","mood_happy"})
        stream=io.BytesIO()
        with tarfile.open(fileobj=stream,mode="w") as tar:
            for ordinal in (0,1):
                body=json.dumps(doc).encode();member=tarfile.TarInfo(f"highlevel/0b/3/{MBID}-{ordinal}.json");member.size=len(body)
                tar.addfile(member,io.BytesIO(body))
            readme=tarfile.TarInfo("README.txt");readme.size=3;tar.addfile(readme,io.BytesIO(b"abc"))
            empty=tarfile.TarInfo(f"highlevel/0b/3/{MBID}-2.json");empty.size=0;tar.addfile(empty,io.BytesIO(b""))
        stream.seek(0);db=sqlite3.connect(":memory:")
        stats=ab_scan(stream,db)
        self.assertEqual(stats["distinct_recording_mbids"],1)
        self.assertEqual(stats["empty_submission_members"],1)
        self.assertEqual(stats["ancillary_or_unrecognized_members"],1)
        self.assertEqual(stats["without_selected_models"],1)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM ab_model_evidence").fetchone(),(3,))
    def test_disabled_and_duplicates_retained(self):
        with tempfile.TemporaryDirectory() as tmp:
            file=Path(tmp)/"mapping.gz";db=sqlite3.connect(":memory:");db.executescript(AC_SCHEMA)
            with gzip.open(file,"wt") as f:
                for date,disabled in (("2026-01-01",None),("2026-01-02",True),("2025-12-31",False)):
                    f.write(json.dumps({"track_id":42,"mbid":MBID,"submission_count":2,"disabled":disabled,"updated":date})+"\n")
            self.assertEqual(ac_scan(file,db,"map"),3)
            self.assertEqual(db.execute("SELECT disabled,updated FROM acoustid_mbid").fetchall(),[(1,"2026-01-02")])
