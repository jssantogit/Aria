import tempfile,unittest
from pathlib import Path
from aria_index_generation_backup import pieces,assemble,validate_entry
from aria_source_index import digest
class BackupTest(unittest.TestCase):
    def test_split_and_reconstruct(self):
        with tempfile.TemporaryDirectory() as td:
            p=Path(td);a=p/"archive";a.write_bytes(b"abcdefghij")
            pin=dict(zip_sha256=digest(a));parts=[v for _,v in pieces(a,"base",p,3)]
            self.assertEqual([v["size"] for v in parts],[3,3,3,1])
            e=dict(pin=pin,bytes=10,parts=parts)
            def get(n,d):d.write_bytes((p/n).read_bytes())
            out=p/"out";assemble("base",e,pin,out,get);self.assertEqual(out.read_bytes(),a.read_bytes())
            (p/parts[0]["name"]).write_bytes(b"xxx")
            with self.assertRaises(ValueError):assemble("base",e,pin,p/"bad",get)
            parts[0]["name"]="../escape"
            with self.assertRaises(ValueError):validate_entry("base",e,pin)
if __name__=="__main__":unittest.main()
