import hashlib
import struct
import unittest
from dataclasses import replace
from catalog_musicbrainz_compact_manifest import Entry, encode, fixture_bytes
from catalog_musicbrainz_compact_shard import synthetic_fixture, synthetic_id

class ManifestEncoderTest(unittest.TestCase):
    def setUp(self):
        genre, tag, self.snapshot, _, shard = synthetic_fixture()
        self.entry = Entry(genre, tag, 12, len(shard.payload), hashlib.sha256(shard.payload).digest())

    def test_wire_bytes_and_deterministic_sort(self):
        e = self.entry
        raw = e.tag.encode()
        expected = (struct.pack(">8sHqqH", b"ARIAMBMF", 1, 2, self.snapshot, 1)
                    + e.genre.bytes + struct.pack(">H",len(raw)) + raw
                    + struct.pack(">Hi",12,e.size) + e.digest)
        self.assertEqual(expected, fixture_bytes())
        other = replace(e, genre=synthetic_id(1), tag="other genre")
        self.assertEqual(encode(2,self.snapshot,[e,other]),encode(2,self.snapshot,[other,e]))


    def test_one_genre_may_have_multiple_ordered_target_tiers(self):
        e = self.entry
        expanded = replace(e,target=24)
        raw = encode(2,self.snapshot,[expanded,e])
        self.assertEqual(2,struct.unpack(">H",raw[26:28])[0])
        self.assertEqual(12,struct.unpack(">H",raw[8+2+8+8+2+16+2+len(e.tag.encode()):][:2])[0])
        self.assertEqual(24,struct.unpack(">H",raw[8+2+8+8+2+16+2+len(e.tag.encode())+2+4+32+16+2+len(e.tag.encode()):][:2])[0])

    def test_invalid_metadata_and_ambiguous_scopes(self):
        e = self.entry
        for entries in ([], [e,e], [e,replace(e,target=24,tag="other")],
                        [e,replace(e,genre=synthetic_id(1))],
                        [replace(e,tag="Upper")], [replace(e,tag=" x")],
                        [replace(e,tag="x\x00")], [replace(e,target=13)],
                        [replace(e,size=0)], [replace(e,digest=b"x")]):
            with self.subTest(entries=entries), self.assertRaises(ValueError):
                encode(2,self.snapshot,entries)
        for generation in (0,-1,True,2**63):
            with self.assertRaises(ValueError):
                encode(generation,self.snapshot,[e])

if __name__ == "__main__":
    unittest.main()
