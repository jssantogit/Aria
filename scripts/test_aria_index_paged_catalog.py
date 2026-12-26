import tempfile,unittest
from pathlib import Path
from aria_index_paged_catalog import build_pages,get_page,verify
class PagedTest(unittest.TestCase):
    def test_no_truncation_cursor_binding_and_integrity(self):
        route="genre:11111111-1111-1111-1111-111111111111:tracks"
        other="genre:22222222-2222-2222-2222-222222222222:tracks"
        with tempfile.TemporaryDirectory() as td:
            p=Path(td)/"pages"
            root=build_pages(p,"v1",[[(route,{"id":str(i)}) for i in range(121)] +[(other,{"id":"other"})]],{})
            verify(p,root)
            first=get_page(p,root,route);self.assertEqual(len(first["rows"]),50)
            second=get_page(p,root,route,first["next"]);self.assertEqual(len(second["rows"]),50)
            last=get_page(p,root,route,second["next"]);self.assertEqual(len(last["rows"]),21);self.assertIsNone(last["next"])
            self.assertEqual([x["id"] for x in first["rows"]+second["rows"]+last["rows"]],list(map(str,range(121))))
            with self.assertRaises(ValueError):get_page(p,root,other,first["next"])
            with self.assertRaises(ValueError):get_page(p,root,route,{"generation":"old","route":route,"page":1})
            asset=next(iter(root["assets"]));data=bytearray((p/asset).read_bytes());data[0]^=1;(p/asset).write_bytes(data)
            with self.assertRaises(ValueError):verify(p,root)
