import unittest
from unittest.mock import Mock
from aria_index_static_channel_publish import RangeTransport,inventory,validate_root,ROOT,SIG,PROOF,sha
class Resp:
    def __init__(self,data,status=206,header="bytes 2-4/8"):
        self.data=data;self.status=status;self.headers={"Content-Range":header}
    def read(self,n):return self.data[:n]
    def __enter__(self):return self
    def __exit__(self,*args):pass
class StaticChannelPublisherTests(unittest.TestCase):
    def test_exact_ranges_never_accept_full_object(self):
        t=RangeTransport("fixture")
        t.opener=Mock();t.opener.open.return_value=Resp(b"abc")
        self.assertEqual(t.read(dict(id=1,size=8),2,3),b"abc")
        self.assertEqual((t.calls,t.bytes),(1,3))
        for response in (Resp(b"abcdefgh",200),Resp(b"abc",206,"bytes 0-2/8"),Resp(b"ab")):
            t.opener.open.return_value=response
            with self.assertRaises(Exception):t.read(dict(id=1,size=8),2,3)
        with self.assertRaises(Exception):t.read(dict(id=1,size=8),7,2)
    def test_pack_and_receipt_inventory(self):
        generation="a"*64;full="b"*64
        root=dict(schema=2,scope="github_static_typed_catalog_candidate_not_production",generation=generation,page_size=50,provenance=dict(family="catalog",full_proof_sha256=full),assets={"catalog-pack-00000.bin":dict(size=3,sha256=sha(b"abc"))})
        files={ROOT:b"root",SIG:b"sig",PROOF:b"proof","SHA256SUMS":b"sums"}
        proof=dict(scope="complete_static_projection_reconciled_not_published",family="catalog",generation=generation,full_proof_sha256=full,root_sha256=sha(files[ROOT]),independent_counts_equal=True,packs=1,bytes=3,total_rows=3,section_totals={"recordings":3})
        request=dict(generation=generation,full_proof_sha256=full)
        validate_root(root,proof,files[ROOT],"catalog",request)
        assets=[dict(name=n,size=len(v),digest="sha256:"+sha(v),state="uploaded",id=i+1) for i,(n,v) in enumerate({**files,"catalog-pack-00000.bin":b"abc"}.items())]
        release=dict(id=21,tag_name="tag",draft=True,assets=assets);pin=dict(release_id=21,tag="tag")
        self.assertEqual(inventory(root,files,release,pin)["packs"]["catalog-pack-00000.bin"]["size"],3)
        assets[-1]["digest"]="sha256:"+"c"*64
        with self.assertRaises(Exception):inventory(root,files,release,pin)
        with self.assertRaises(Exception):validate_root(root,dict(proof,independent_counts_equal=False),files[ROOT],"catalog",request)
if __name__=="__main__":unittest.main()
