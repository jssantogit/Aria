import unittest
from aria_index_static_channel_publish import expected_release_tag,validate_revision_transition,required_projection_job,validate_supplement_evidence
class RevisionPublishTest(unittest.TestCase):
    def test_bound_tag_and_identity(self):
        gen="a"*64;root="b"*64;rev={"induction":"checked"}
        self.assertEqual(expected_release_tag("genre",gen,root,rev),"aria-static-v2-genre-"+"a"*16+"-r-"+"b"*16)
        self.assertEqual(expected_release_tag("genre",gen,root,None),"aria-static-v2-genre-"+"a"*16)
        with self.assertRaises(Exception):expected_release_tag("entities",gen,root,rev)
    def test_exact_revision_job_origin(self):
        pin={"family":"genre","tag":"aria-static-v2-genre-"+"a"*16+"-r-"+"b"*16,"root_sha256":"b"*64}
        self.assertEqual(required_projection_job(pin,{"path":".github/workflows/aria-index-genre-revision-real.yml","conclusion":"success"}),("project","aria-static-v2-genre-induction-revision-proof"))
        with self.assertRaises(Exception):required_projection_job(pin,{"path":"other","conclusion":"success"})
        with self.assertRaises(Exception):required_projection_job(pin,{"path":".github/workflows/aria-index-genre-revision-real.yml","conclusion":"failure"})
    def test_supplement_evidence_is_exact_remote_identity(self):
        route="genre/prog-death/tracks"
        def row(evidence,i):return {"evidence":evidence,"identity":{"namespace":"musicbrainz_recording","id":str(i)}}
        a=row("inferred_from_signed_artist_tag",51);b=row("musicbrainz_signed_community_tag",1)
        probes={route:{"inferred":dict(page=1,row=0,**a),"signed":dict(page=0,row=0,**b)}}
        def page(f,r,n):
            self.assertEqual((f,r),("genre",route))
            return {"rows":[a if n==1 else b]}
        validate_supplement_evidence(probes,route,"progressive death metal",51,page)
        with self.assertRaises(Exception):validate_supplement_evidence(probes,route,"progressive death metal",50,page)
        bad={route:{**probes[route],"signed":dict(page=1,row=0,**b)}}
        with self.assertRaises(Exception):validate_supplement_evidence(bad,route,"progressive death metal",51,page)
        with self.assertRaises(Exception):validate_supplement_evidence({route:{"inferred":probes[route]["inferred"]}},route,"progressive death metal",51,page)
    def test_frozen_base_transition(self):
        gen="a"*64;f={k:{"root_sha256":k} for k in ("catalog","genre","entities","lookup")}
        prior={"generation":gen,"families":f}
        updated=dict(f,genre={"root_sha256":"new"})
        validate_revision_transition(prior,gen,updated,{"checked":True})
        validate_revision_transition(None,gen,f,None)
        for p,g,v,r in [(None,gen,updated,{}),(prior,gen,f,{"checked":True}),(prior,gen,updated,None),(prior,"b"*64,updated,{"checked":True}),(prior,gen,dict(updated,catalog={"root_sha256":"changed"}),{"checked":True})]:
            with self.assertRaises(Exception):validate_revision_transition(p,g,v,r)
if __name__=="__main__":unittest.main()
