import hashlib,sqlite3,unittest
from aria_index_discogs_artist_bridge import native_artist,recover,resolve,PROOF_SCHEMA
class ArtistBridgeTest(unittest.TestCase):
    def test_proven_hashes_and_conflicts(self):
        a=b"https://www.discogs.com/artist/123-Artist"
        alias=b"http://discogs.com/artist/123"
        b=b"https://www.discogs.com/artist/456-Other"
        evil=b"https://discogs.com.evil.test/artist/789"
        self.assertEqual(native_artist(a),123)
        self.assertIsNone(native_artist(evil))
        self.assertIsNone(native_artist(b"https://discogs.com/release/123"))
        self.assertIsNone(native_artist(b"https://discogs.com/artist/9223372036854775808"))
        db=sqlite3.connect(":memory:");db.executescript(PROOF_SCHEMA)
        edges={hashlib.sha256(a).digest():{b"a"*16},hashlib.sha256(alias).digest():{b"b"*16},hashlib.sha256(b).digest():{b"c"*16}}
        recover(db,edges,[b"1\tx\t"+u+b"\tx\tx\n" for u in (a,alias,b,evil)])
        resolve(db)
        self.assertEqual(db.execute("SELECT * FROM dc_artist_bridge").fetchall(),[(456,b"c"*16)])
        self.assertEqual(db.execute("SELECT COUNT(*) FROM dc_artist_link_proof").fetchone(),(3,))
