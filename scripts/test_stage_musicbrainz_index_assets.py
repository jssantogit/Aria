import hashlib
import subprocess
import tempfile
import unittest
from pathlib import Path
from catalog_musicbrainz_compact_manifest import Entry, encode
from catalog_musicbrainz_compact_shard import synthetic_fixture, build
from stage_musicbrainz_index_assets import stage, MAX_AGE_SECONDS


class IndexAssetStagingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.bundle = self.root / "bundle"
        self.bundle.mkdir()
        self.output = self.root / "assets"
        self.key = self.root / "key.pem"
        self.trust = self.root / "public.der"
        self.openssl("genpkey", "-algorithm", "EC", "-pkeyopt",
                     "ec_paramgen_curve:P-256", "-out", self.key)
        self.openssl("pkey", "-in", self.key, "-pubout", "-outform", "DER",
                     "-out", self.trust)
        genre, tag, self.snapshot, candidates, _ = synthetic_fixture()
        self.payload = build(genre, tag, self.snapshot, 12, candidates).payload
        self.manifest = encode(2, self.snapshot, [
            Entry(genre, tag, 12, len(self.payload), hashlib.sha256(self.payload).digest())])
        (self.bundle / "manifest.bin").write_bytes(self.manifest)
        (self.bundle / "shard-0.bin").write_bytes(self.payload)
        self.sign()

    def openssl(self, *args):
        subprocess.run(["openssl", *map(str, args)], check=True,
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def sign(self):
        self.openssl("dgst", "-sha256", "-sign", self.key, "-out",
                     self.bundle / "signature.der", self.bundle / "manifest.bin")

    def stage(self, now=None, trust=None):
        return stage(self.bundle, trust or self.trust, self.output,
                     self.snapshot + 60 if now is None else now)

    def assert_rejected(self, now=None, trust=None):
        with self.assertRaises((ValueError, subprocess.CalledProcessError)):
            self.stage(now, trust)
        self.assertFalse(self.output.exists())
        self.assertFalse(list(self.root.glob(".mb-assets-*")))

    def test_valid_package_stages_only_expected_files(self):
        (self.bundle / "unexpected.pem").write_bytes(b"not a real key")
        self.assertEqual(1, self.stage())
        self.assertEqual({"musicbrainz-index-trust/public.der",
                          "musicbrainz-index/manifest.bin",
                          "musicbrainz-index/signature.der",
                          "musicbrainz-index/shard-0.bin"},
                         {str(p.relative_to(self.output)) for p in self.output.rglob("*") if p.is_file()})
        self.assertEqual(self.payload, (self.output / "musicbrainz-index/shard-0.bin").read_bytes())

    def test_corrupt_shard_is_atomic(self):
        (self.bundle / "shard-0.bin").write_bytes(self.payload[:-1] + bytes([self.payload[-1] ^ 1]))
        self.assert_rejected()

    def test_expired_and_future_signed_manifest(self):
        self.assert_rejected(self.snapshot + MAX_AGE_SECONDS + 1)
        self.assert_rejected(self.snapshot - 1)

    def test_aged_reuse_preserves_signature_and_future_rejection(self):
        self.assertEqual(1, stage(self.bundle, self.trust, self.output,
                                 self.snapshot + 90 * 86400, allow_aged=True))
        import shutil
        shutil.rmtree(self.output)
        with self.assertRaises(ValueError):
            stage(self.bundle, self.trust, self.output, self.snapshot - 1, allow_aged=True)
        (self.bundle / "signature.der").write_bytes(b"x" * 70)
        with self.assertRaises(subprocess.CalledProcessError):
            stage(self.bundle, self.trust, self.output, self.snapshot + 90 * 86400, allow_aged=True)

    def test_malformed_signature_and_noncanonical_manifest(self):
        (self.bundle / "signature.der").write_bytes(b"x" * 70)
        self.assert_rejected()
        (self.bundle / "manifest.bin").write_bytes(self.manifest + b"x")
        self.sign()
        self.assert_rejected()

    def test_bundle_cannot_supply_its_own_trust_anchor(self):
        key_inside = self.bundle / "public.der"
        key_inside.write_bytes(self.trust.read_bytes())
        self.assert_rejected(trust=key_inside)

    def test_wrong_key_and_wrong_curve(self):
        for curve in ("P-256", "P-384"):
            self.openssl("genpkey", "-algorithm", "EC", "-pkeyopt",
                         "ec_paramgen_curve:" + curve, "-out", self.key)
            self.openssl("pkey", "-in", self.key, "-pubout", "-outform", "DER",
                         "-out", self.trust)
            self.assert_rejected()
        self.sign()
        self.assert_rejected()

    def test_missing_or_symlink_shard(self):
        shard = self.bundle / "shard-0.bin"
        shard.unlink()
        self.assert_rejected()
        target = self.root / "payload"
        target.write_bytes(self.payload)
        shard.symlink_to(target)
        self.assert_rejected()


if __name__ == "__main__":
    unittest.main()
