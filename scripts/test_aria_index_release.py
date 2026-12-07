import unittest
from aria_index_release import asset_names, generation_tag
from catalog_musicbrainz_compact_manifest import fixture_bytes

class PrivateReleaseContractTest(unittest.TestCase):
    def info(self):
        return {"tagName": "musicbrainz-2", "isPrerelease": False, "isDraft": False,
                "assets": [{"name": n, "size": s} for n,s in
                           [("manifest.bin",100),("signature.der",72),("shard-0.bin",128)]]}

    def test_canonical_generation(self):
        self.assertEqual("musicbrainz-2", generation_tag(fixture_bytes()))

    def test_exact_assets_only(self):
        self.assertEqual({"manifest.bin","signature.der","shard-0.bin"}, asset_names(self.info()))
        for invalid in ("../shard-0.bin","shard-1.bin","private.pem","public.der","signature.der"):
            info = self.info()
            info["assets"][-1]["name"] = invalid
            with self.assertRaises(ValueError):
                asset_names(info)

    def test_invalid_scope_and_size(self):
        for tag in ("latest", "musicbrainz-0", "musicbrainz-01", "../musicbrainz-2"):
            info = self.info()
            info["tagName"] = tag
            with self.assertRaises(ValueError):
                asset_names(info)
        info = self.info()
        info["assets"][1]["size"] = 81
        with self.assertRaises(ValueError):
            asset_names(info)
        info = self.info()
        info["isPrerelease"] = True
        with self.assertRaises(ValueError):
            asset_names(info)

if __name__ == "__main__":
    unittest.main()
