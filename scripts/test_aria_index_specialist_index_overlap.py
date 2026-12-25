import hashlib
import tempfile
import unittest
from pathlib import Path

from aria_index_specialist_index_overlap import analyze, shard_rows, seeds_from_discovery
from catalog_musicbrainz_compact_manifest import Entry, encode
from catalog_musicbrainz_compact_shard import Candidate, build, synthetic_id


class SpecialistOverlapTest(unittest.TestCase):
    def test_distinct_recordings_credit_and_scope(self):
        genre, other, lead, co, missing = map(synthetic_id, (1,2,3,4,5))
        rec = synthetic_id(6)
        rows = [Candidate(rec, 1, (lead, co))]
        entries, payloads = [], []
        for g, tag in [(genre,"test a"), (other,"test b")]:
            built = build(g,tag,100,12,rows)
            payloads.append(built.payload)
            entries.append(Entry(g,tag,12,len(built.payload),hashlib.sha256(built.payload).digest()))
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            (root/"manifest.bin").write_bytes(encode(100,100,entries))
            for i, data in enumerate(payloads):
                (root/f"shard-{i}.bin").write_bytes(data)
            result = analyze(root,{a:{"sources":["test"]} for a in [lead,co,missing]},200)
            self.assertEqual(result["distinct_recordings"],1)
            self.assertEqual(result["distinct_credited_artists"],2)
            self.assertEqual(result["outcomes"], {"present_lead_credit":1,"present_other_credit":1,"not_in_published_shards":1})
            self.assertEqual(result["rows"][0]["exact_tags"], {"test a":1,"test b":1})
            self.assertEqual(result["rows"][0]["recordings"],1)
            self.assertEqual(result["rows"][1]["lead_recordings"],0)
            self.assertEqual(result["rows"][2]["recordings"],0)
        with self.assertRaises(ValueError):
            shard_rows(payloads[0],entries[1],100)
        with self.assertRaises(ValueError):
            shard_rows(payloads[0],entries[0],101)

    def test_reject_corrupted_digest_and_identity_join(self):
        g = synthetic_id(1)
        good = build(g,"test",100,12,[Candidate(synthetic_id(2),1,(synthetic_id(3),))])
        entry=Entry(g,"test",12,len(good.payload),hashlib.sha256(good.payload).digest())
        with self.assertRaises(ValueError):
            shard_rows(good.payload[:-1]+b"x",entry,100)
        seed={"mbid":str(g),"sources":["a"],"artwork_declared":True}
        with self.assertRaises(ValueError):
            seeds_from_discovery({"artist_seeds":[seed]}, {"artists":[{**seed,"status":"partial"}]})
        self.assertEqual(len(seeds_from_discovery({"artist_seeds":[seed]}, {"artists":[{**seed,"status":"complete"}]})),1)
