import io
import tempfile
import unittest
import zipfile
from pathlib import Path
from PIL import Image
from aria_authorial_artwork_pack import inventory, digest

class PackTest(unittest.TestCase):
    def make(self, folder, name="cover.webp", valid=True):
        path=folder/"test.zip"
        image=io.BytesIO()
        Image.new("RGB",(32,32),"orange").save(image,format="WEBP")
        with zipfile.ZipFile(path,"w") as z:
            z.writestr("manifest.json","{}")
            z.writestr(name,image.getvalue() if valid else b"invalid")
        return path, dict(family="test",sha256=digest(path.read_bytes()))

    def test_verified(self):
        with tempfile.TemporaryDirectory() as tmp:
            path,pin=self.make(Path(tmp))
            result=inventory(path,pin)
            self.assertEqual(result["files"][0]["width"],32)
            self.assertEqual(result["files"][0]["frames"],1)

    def test_wrong_digest(self):
        with tempfile.TemporaryDirectory() as tmp:
            path,pin=self.make(Path(tmp))
            pin["sha256"]="0"*64
            with self.assertRaisesRegex(ValueError,"digest mismatch"):
                inventory(path,pin)

    def test_traversal(self):
        with tempfile.TemporaryDirectory() as tmp:
            path,pin=self.make(Path(tmp),"../cover.webp")
            with self.assertRaisesRegex(ValueError,"unsafe member"):
                inventory(path,pin)

    def test_corrupt_media(self):
        with tempfile.TemporaryDirectory() as tmp:
            path,pin=self.make(Path(tmp),valid=False)
            with self.assertRaises(OSError):
                inventory(path,pin)

if __name__=="__main__":
    unittest.main()
