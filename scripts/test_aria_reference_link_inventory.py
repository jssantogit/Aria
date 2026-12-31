import sqlite3,unittest
from aria_reference_link_inventory import exact_native,relation_allowed,init,summarize,APPLE_ARTIST,YT_ARTIST
class ReferenceLinkInventoryTest(unittest.TestCase):
    def test_apple_artist_storefront_and_slug_are_optional(self):
        base=b"https://music.apple.com/"
        for path in (b"artist/123",b"artist/example/123",b"us/artist/id123",b"br/artist/beyonc%C3%A9/123"):
            self.assertEqual(exact_native(base+path),("artist","ams","123"))
        for path in (b"artist/0123",b"artist/123?i=456",b"artist/a%2fb/123",b"artist/a/b/123",b"artist/%zz/123",b"artist/abc"):
            self.assertIsNone(exact_native(base+path))
    def test_apple_artist_streaming_only(self):
        stream="63cc5d1f-f096-4c94-a43f-ecb32ea94161"
        self.assertTrue(relation_allowed("artist","ams",stream))
        for kind in ("release","recording"):
            self.assertFalse(relation_allowed(kind,"ams",stream))
        for other in ("769085a1-c2f7-4c24-a532-2375a77693bd","purchase for download","official homepage",""):
            self.assertFalse(relation_allowed("artist","ams",other))
        self.assertIsNone(exact_native(b"https://music.apple.com.example.org/artist/123"))
    def test_typed_links_only(self):
        self.assertEqual(exact_native(b"https://open.spotify.com/track/"+b"a"*22),("recording","spotify","a"*22))
        self.assertEqual(exact_native(b"https://music.apple.com/br/album/test/123?i=456"),("recording","ams","456"))
        self.assertIsNone(exact_native(b"https://music.apple.com/br/album/test/123?i=456&i=789"))
        self.assertIsNone(exact_native(b"https://www.youtube.com/watch?v=abcdefghijk"))
        self.assertEqual(exact_native(b"https://music.youtube.com/watch?v=abcdefghijk"),("recording","youtube_music","abcdefghijk"))
        self.assertTrue(relation_allowed("artist","ams",APPLE_ARTIST))
        self.assertFalse(relation_allowed("artist","spotify",APPLE_ARTIST))
        self.assertTrue(relation_allowed("artist","youtube_music",YT_ARTIST))
    def test_independent_link_counts_exclude_ambiguity_not_name(self):
        db=sqlite3.connect(":memory:");init(db)
        ids=["a","b","c","d"]
        db.executemany("INSERT INTO entity_keys VALUES(?,?,?)",[("artist",i+1,v) for i,v in enumerate(ids)])
        links=[("artist",1,"ams","x","type"),("artist",1,"spotify","shared","type"),
               ("artist",2,"spotify","shared","type"),("artist",2,"youtube_music","y","type"),
               ("artist",3,"ams","c1","type"),("artist",3,"youtube_music","c2","type"),
               ("artist",4,"spotify","d1","type"),("artist",4,"spotify","d2","type")]
        db.executemany("INSERT INTO raw_links VALUES(?,?,?,?,?)",links)
        summary=summarize(db)
        self.assertEqual(summary["artist"]["linked_entities"],{1:2,2:1})
        self.assertEqual(summary["artist"]["reverse_conflicts"],1)
        self.assertEqual(summary["artist"]["entity_provider_conflicts"],1)
        self.assertEqual(db.execute("SELECT mbid FROM candidate_agreement WHERE independent_links>=2").fetchall(),[("c",)])
if __name__=="__main__":unittest.main()
