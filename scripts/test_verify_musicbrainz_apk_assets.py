import tempfile
import unittest
import zipfile
from pathlib import Path
from verify_musicbrainz_apk_assets import verify

class ApkAssetVerificationTest(unittest.TestCase):
    def test_exact_asset_bytes_and_missing_corrupt_duplicate_resources(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            bundle = root / "bundle"
            bundle.mkdir()
            trust = root / "public.der"
            trust.write_bytes(b"pinned")
            for name in ("manifest.bin", "signature.der", "shard-0.bin"):
                (bundle / name).write_bytes(name.encode())
            directory = root / "apk"
            directory.mkdir()
            apk = directory / "app.apk"
            entries = {"assets/musicbrainz-index/" + p.name:p.read_bytes() for p in bundle.iterdir()}
            entries["assets/musicbrainz-index-trust/public.der"] = trust.read_bytes()
            def pack(files):
                with zipfile.ZipFile(apk, "w") as archive:
                    for name, data in files.items():
                        archive.writestr(name, data)
            pack(entries)
            self.assertEqual(1, verify(bundle, trust, directory))
            for name in entries:
                pack({k:v for k,v in entries.items() if k != name})
                with self.assertRaises(ValueError):
                    verify(bundle, trust, directory)
                pack({**entries,name:b"tampered"})
                with self.assertRaises(ValueError):
                    verify(bundle, trust, directory)
            pack({**entries,"assets/musicbrainz-index/extra.bin":b"extra"})
            with self.assertRaises(ValueError):
                verify(bundle, trust, directory)

if __name__ == "__main__":
    unittest.main()
