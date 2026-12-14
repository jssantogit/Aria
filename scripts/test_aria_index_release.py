import unittest
import json
import shutil
import subprocess
import tempfile
import hashlib
from pathlib import Path
from unittest.mock import patch
from catalog_musicbrainz_compact_manifest import Entry, encode
from catalog_musicbrainz_compact_shard import synthetic_fixture, build
from aria_index_release import publish, download, needs_generation
from aria_index_release import asset_names, generation_tag
from aria_index_packed_transport import pack, unpack, packed_count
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

    def test_packed_asset_contract(self):
        info = self.info()
        info["assets"] = [{"name":"bundle-294.bin","size":2000000}]
        self.assertEqual({"bundle-294.bin"}, asset_names(info))
        for name in ("bundle-0.bin", "bundle-0294.bin", "bundle-8193.bin", "../bundle-294.bin"):
            info["assets"][0]["name"] = name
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

class PrivateReleaseTransactionTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.bundle = self.root / "bundle"
        self.bundle.mkdir()
        self.key = self.root / "key.pem"
        self.trust = self.root / "public.der"
        self.openssl("genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-out", self.key)
        self.openssl("pkey", "-in", self.key, "-pubout", "-outform", "DER", "-out", self.trust)
        genre, tag, _, candidates, _ = synthetic_fixture()
        import time
        stamp = int(time.time())
        payload = build(genre, tag, stamp, 12, candidates).payload
        (self.bundle / "manifest.bin").write_bytes(encode(2, stamp, [
            Entry(genre, tag, 12, len(payload), hashlib.sha256(payload).digest())]))
        (self.bundle / "shard-0.bin").write_bytes(payload)
        self.openssl("dgst", "-sha256", "-sign", self.key, "-out",
                     self.bundle / "signature.der", self.bundle / "manifest.bin")
        self.calls = []
        self.uploaded = {}
        self.tags = []
        self.corrupt = False
        self.wrong_size = False

    def openssl(self, *args):
        subprocess.run(["openssl", *map(str,args)], check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def fake_gh(self, *args):
        self.calls.append(args[:2])
        if args[:2] == ("release", "list"):
            return json.dumps(self.tags)
        if args[:2] == ("release", "create"):
            self.tags.append({"tagName": args[2], "isDraft": True, "isPrerelease": False})
        elif args[:2] == ("release", "upload"):
            self.uploaded = {Path(p).name: Path(p).read_bytes() for p in args[3:]}
        elif args[:2] == ("release", "view"):
            return json.dumps({**self.tags[-1], "assets": [
                {"name": n, "size": len(b) + int(self.wrong_size)} for n,b in self.uploaded.items()]})
        elif args[:2] == ("release", "download"):
            root = Path(args[args.index("--dir") + 1])
            for n,b in self.uploaded.items():
                if self.corrupt and (n == "shard-0.bin" or n.startswith("bundle-")):
                    b = b[:-1] + bytes([b[-1] ^ 1])
                (root / n).write_bytes(b)
        elif args[:2] == ("release", "edit"):
            self.tags[-1]["isDraft"] = False
        return ""

    def test_draft_is_verified_before_promotion_and_reader_can_reuse(self):
        with patch("aria_index_release.gh", side_effect=self.fake_gh):
            self.assertTrue(needs_generation(2))
            publish(self.bundle, self.trust, "synthetic test")
            self.assertFalse(needs_generation(2))
            self.assertFalse(needs_generation(1))
            info = json.loads(self.fake_gh("release","view"))
            destination = self.root / "downloaded"
            download(info, destination, self.trust)
            self.assertEqual(self.uploaded, {p.name:p.read_bytes() for p in destination.iterdir()})
            self.assertLess(self.calls.index(("release","download")), self.calls.index(("release","edit")))
            with self.assertRaises(ValueError):
                publish(self.bundle, self.trust, "duplicate")
            self.assertEqual(1, self.calls.count(("release","create")))

    def test_packed_release_roundtrip_and_legacy_reader_contract(self):
        with patch("aria_index_release.gh", side_effect=self.fake_gh):
            publish(self.bundle, self.trust, "packed synthetic", packed=True)
            self.assertEqual({"bundle-1.bin"}, set(self.uploaded))
            info = json.loads(self.fake_gh("release","view"))
            destination = self.root / "packed-downloaded"
            download(info, destination, self.trust)
            self.assertEqual({p.name:p.read_bytes() for p in self.bundle.iterdir()},
                             {p.name:p.read_bytes() for p in destination.iterdir()})
            self.assertLess(self.calls.index(("release","download")), self.calls.index(("release","edit")))

    def test_packed_transport_rejects_truncation_trailing_bytes_and_bad_count(self):
        packed = self.root / "bundle-1.bin"
        pack(self.bundle, packed, 1)
        original = packed.read_bytes()
        for bad in (original[:-1], original+b"x", original[:10]+bytes((0,2))+original[12:]):
            packed.write_bytes(bad)
            destination = self.root / "invalid-unpack"
            with self.assertRaises(ValueError):
                unpack(packed, destination, 1)
            self.assertFalse(destination.exists())

    def test_corrupt_draft_never_promotes_and_stranded_draft_blocks_regeneration(self):
        self.corrupt = True
        with patch("aria_index_release.gh", side_effect=self.fake_gh):
            with self.assertRaises(ValueError):
                publish(self.bundle, self.trust, "synthetic test")
            self.assertNotIn(("release","edit"), self.calls)
            with self.assertRaises(ValueError):
                needs_generation(2)

    def test_corrupt_packed_draft_never_promotes(self):
        self.corrupt = True
        with patch("aria_index_release.gh", side_effect=self.fake_gh):
            with self.assertRaises(ValueError):
                publish(self.bundle, self.trust, "synthetic packed corruption", packed=True)
            self.assertNotIn(("release","edit"), self.calls)
            with self.assertRaises(ValueError):
                needs_generation(2)

    def test_packed_preparation_failure_does_not_create_remote_draft(self):
        with patch("aria_index_release.gh", side_effect=self.fake_gh), \
             patch("aria_index_release.pack", side_effect=ValueError("local preparation failed")):
            with self.assertRaisesRegex(ValueError, "local preparation failed"):
                publish(self.bundle, self.trust, "synthetic local failure", packed=True)
            self.assertNotIn(("release","create"), self.calls)
            self.assertTrue(needs_generation(2))

    def test_advertised_size_mismatch_blocks_promotion(self):
        self.wrong_size = True
        with patch("aria_index_release.gh", side_effect=self.fake_gh):
            with self.assertRaisesRegex(ValueError, "download asset size or type mismatch"):
                publish(self.bundle, self.trust, "synthetic metadata mismatch", packed=True)
            self.assertNotIn(("release","edit"), self.calls)

    def test_wrong_generation_and_extra_assets_are_rejected_before_install(self):
        self.uploaded = {p.name:p.read_bytes() for p in self.bundle.iterdir()}
        self.tags = [{"tagName":"musicbrainz-3", "isDraft":False, "isPrerelease":False}]
        with patch("aria_index_release.gh", side_effect=self.fake_gh):
            info = json.loads(self.fake_gh("release","view"))
            with self.assertRaises(ValueError):
                download(info, self.root / "downloaded", self.trust)
            self.assertFalse((self.root / "downloaded").exists())
            self.tags[0]["tagName"] = "musicbrainz-2"
            self.uploaded["shard-1.bin"] = self.uploaded["shard-0.bin"]
            with self.assertRaises(ValueError):
                download(json.loads(self.fake_gh("release","view")), self.root / "downloaded", self.trust)
            self.assertFalse((self.root / "downloaded").exists())

if __name__ == "__main__":
    unittest.main()
