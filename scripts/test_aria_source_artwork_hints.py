import unittest
from aria_source_artwork_hints import album_id,barcode,keyed
class TestArtworkHints(unittest.TestCase):
    def test_only_typed_album(self):
        self.assertEqual(album_id(b"https://music.apple.com/br/album/name/12345"),"12345")
        self.assertIsNone(album_id(b"https://music.apple.com/br/album/name/12345?i=99"))
        self.assertIsNone(album_id(b"https://music.apple.com/br/artist/name/12345"))
        self.assertIsNone(album_id(b"https://music.apple.com.evil.example/br/album/name/12345"))
    def test_exact_metadata(self):
        self.assertEqual(keyed("A  B"),"a b")
        self.assertNotEqual(keyed("A Deluxe"),keyed("A"))
        self.assertEqual(barcode("00000000"),"")
        self.assertEqual(barcode("012345678905"),"012345678905")
