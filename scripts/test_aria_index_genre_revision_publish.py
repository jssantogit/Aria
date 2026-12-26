import unittest
from aria_index_static_channel_publish import expected_release_tag,validate_revision_transition
class RevisionPublishTest(unittest.TestCase):
    def test_bound_tag_and_identity(self):
        gen="a"*64;root="b"*64;rev={"induction":"checked"}
        self.assertEqual(expected_release_tag("genre",gen,root,rev),"aria-static-v2-genre-"+"a"*16+"-r-"+"b"*16)
        self.assertEqual(expected_release_tag("genre",gen,root,None),"aria-static-v2-genre-"+"a"*16)
        with self.assertRaises(Exception):expected_release_tag("entities",gen,root,rev)
    def test_frozen_base_transition(self):
        gen="a"*64;f={k:{"root_sha256":k} for k in ("catalog","genre","entities","lookup")}
        prior={"generation":gen,"families":f}
        updated=dict(f,genre={"root_sha256":"new"})
        validate_revision_transition(prior,gen,updated,{"checked":True})
        validate_revision_transition(None,gen,f,None)
        for p,g,v,r in [(None,gen,updated,{}),(prior,gen,f,{"checked":True}),(prior,gen,updated,None),(prior,"b"*64,updated,{"checked":True}),(prior,gen,dict(updated,catalog={"root_sha256":"changed"}),{"checked":True})]:
            with self.assertRaises(Exception):validate_revision_transition(p,g,v,r)
if __name__=="__main__":unittest.main()
