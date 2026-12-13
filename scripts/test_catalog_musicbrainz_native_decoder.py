import os
import shutil
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from catalog_recording_tag_global_eligibility import audit,tables
from test_catalog_recording_tag_global_eligibility import GlobalEligibilityTest

class DecoderTest(unittest.TestCase):
    def test_native_decoder_matches_python_aggregate(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            derived,core,_=GlobalEligibilityTest().fixture(root)
            query=Path(__file__).with_name("catalog_recording_tag_eligibility.sql").read_text()
            with patch.dict(os.environ,{"ARIA_MB_BZIP2_DECODER":"python"}):
                expected=audit(derived,core,root/"plain.sqlite",query)
            for decoder in ("bzip2","lbzip2"):
                with self.subTest(decoder=decoder):
                    self.assertIsNotNone(shutil.which(decoder),"CI must install both decoders")
                    with patch.dict(os.environ,{"ARIA_MB_BZIP2_DECODER":decoder,"ARIA_MB_BZIP2_THREADS":"2"}):
                        self.assertEqual(expected,audit(derived,core,root/(decoder+".sqlite"),query))

    def test_missing_tables_and_corrupt_stream_fail(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            derived,core,_=GlobalEligibilityTest().fixture(root)
            with patch.dict(os.environ,{"ARIA_MB_BZIP2_DECODER":"lbzip2"}):
                with self.assertRaisesRegex(ValueError,"missing archive tables"):
                    list(tables(core,{"does_not_exist"}))
                broken=root/"broken.tar.bz2"
                broken.write_bytes(derived.read_bytes()[:-7])
                with self.assertRaises((ValueError,EOFError,OSError)):
                    list(tables(broken,{"tag"}))
            with patch.dict(os.environ,{"ARIA_MB_BZIP2_DECODER":"arbitrary"}):
                with self.assertRaisesRegex(ValueError,"unsupported"):
                    list(tables(core,{"recording"}))

if __name__=="__main__":
    unittest.main()
