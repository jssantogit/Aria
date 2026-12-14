import unittest
from pathlib import Path
from uuid import UUID
from catalog_musicbrainz_compact_shard import Candidate, build, synthetic_fixture, synthetic_id, synthetic_properties

class CompactShardEncoderTest(unittest.TestCase):
    def test_independent_fixed_binary_fixture(self):
        _,_,_,_,r=synthetic_fixture()
        self.assertEqual(("fits",120,3,5,10,15),(r.status,r.eligible,r.cutoff,r.above,r.tied,r.complete_rows))
        self.assertEqual(877,len(r.payload))
        fixture=Path(__file__).resolve().parent.parent/"app/src/test/resources/musicbrainz-compact-shard-synthetic.properties"
        self.assertEqual(fixture.read_text(encoding="ascii"),synthetic_properties())

    def test_input_order_is_not_rank(self):
        genre,tag,snapshot,rows,r=synthetic_fixture()
        self.assertEqual(r,build(genre,tag,snapshot,12,reversed(rows)))

    def test_overflow_never_silently_discards_tied_candidates(self):
        genre,tag,snapshot,rows,_=synthetic_fixture()
        r=build(genre,tag,snapshot,12,rows,cap=12)
        self.assertEqual("tie_overflow",r.status)
        self.assertEqual(15,r.complete_rows)
        self.assertIsNone(r.payload)
        self.assertIsNone(r.sha256)

    def test_underfill_preserves_complete_population(self):
        genre,tag,snapshot,rows,_=synthetic_fixture()
        r=build(genre,tag,snapshot,12,rows[:2])
        self.assertEqual(("underfilled",2,None,0,0,2),
                         (r.status,r.eligible,r.cutoff,r.above,r.tied,r.complete_rows))
        self.assertIsNotNone(r.payload)

    def test_duplicate_or_invalid_evidence_rejected(self):
        genre,tag,snapshot,rows,_=synthetic_fixture()
        for invalid in (
            rows+[rows[0]],
            rows+[Candidate(synthetic_id(999),0,(synthetic_id(1),))],
            rows+[Candidate(synthetic_id(999),True,(synthetic_id(1),))],
            rows+[Candidate(synthetic_id(999),3,())],
            rows+[Candidate(synthetic_id(999),3,tuple(synthetic_id(i+1) for i in range(65)))],
            rows+[Candidate(UUID(int=0),3,(synthetic_id(1),))],
        ):
            with self.assertRaises(ValueError):
                build(genre,tag,snapshot,12,invalid)

    def test_expanded_complete_tie_preserves_every_row(self):
        genre,tag,snapshot,_,_=synthetic_fixture()
        rows=[Candidate(synthetic_id(i+1),1,(synthetic_id(9000),)) for i in range(2212)]
        ordinary=build(genre,tag,snapshot,12,rows)
        expanded=build(genre,tag,snapshot,12,rows,cap=2304)
        self.assertEqual(("tie_overflow",2212,None),(ordinary.status,ordinary.complete_rows,ordinary.payload))
        self.assertEqual(("fits",2212,2212),(expanded.status,expanded.complete_rows,expanded.tied))
        self.assertEqual(expanded,build(genre,tag,snapshot,12,reversed(rows),cap=2304))

    def test_scope_and_limits(self):
        genre,tag,snapshot,rows,_=synthetic_fixture()
        for invalid in (""," x","x\t","x\u0080","é"*129):
            with self.assertRaises(ValueError):
                build(genre,invalid,snapshot,12,rows)
        with self.assertRaises(ValueError):
            build(genre,tag,snapshot,12,rows,cap=2305)
        with self.assertRaises(ValueError):
            build(genre,tag,-1,12,rows)

if __name__=="__main__":
    unittest.main()
