import sqlite3,unittest
from uuid import UUID
from aria_index_source_evidence_query import source_inventory,page_source_evidence,page_native_source_genre

class SpecialistQueryTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:");self.db.row_factory=sqlite3.Row
        self.db.execute("ATTACH DATABASE ':memory:' AS base")
        self.db.executescript("""
        CREATE TABLE base.disc_recording(id,mbid);
        CREATE TABLE base.disc_artist(id,mbid);
        CREATE TABLE base.disc_group(id,mbid);
        CREATE TABLE base.source(id,family,mode,scope,home,evidence_url);
        CREATE TABLE base.edge(source,kind,mbid,link_hash,external_id,origin);
        CREATE TABLE base.collision(source,kind,external_id);
        CREATE VIEW base.usable_edge AS SELECT e.* FROM edge e WHERE NOT EXISTS(
          SELECT 1 FROM collision c WHERE c.source=e.source AND c.kind=e.kind AND c.external_id=e.external_id);
        CREATE TABLE base.source_claim(source,kind,mbid,external_id,qid,origin);
        CREATE TABLE base.verified_provider(kind,mbid,storefront,apple_id,proof);
        CREATE TABLE base.artwork_identity(kind,mbid,apple_id,evidence);
        CREATE TABLE base.native_source_genre(source,kind,native_id,tag,title,credit,duration_seconds,tag_id,tag_count,source_url,license_url);
        INSERT INTO base.source VALUES('metal','metal','external_metadata','[]','https://example.org','https://example.org');
        INSERT INTO base.source VALUES('vocal','pop','native_metadata','[]','https://example.org','https://example.org');
        INSERT INTO base.collision VALUES('metal','recording','collision');
        INSERT INTO base.native_source_genre VALUES('vocal','recording','1','synth','One','Artist',100,'2',3,'https://example.org','https://example.org');
        INSERT INTO base.native_source_genre VALUES('vocal','recording','2','synth','Two','Artist',100,'2',3,'https://example.org','https://example.org');
        """)
        self.uid=UUID(int=1)
        self.db.execute("INSERT INTO base.disc_recording VALUES(101,?)",(self.uid.bytes,))
        for i,title in ((1,'x'),(2,'y'),(3,'collision')):
            self.db.execute("INSERT INTO base.edge VALUES('metal','recording',?,?,?,'native_link')",(self.uid.bytes,bytes([i])*32,title))
        self.db.execute("INSERT INTO base.source_claim VALUES('metal','recording',?,'claim','Q1','unverified')",(self.uid.bytes,))
        self.db.execute("INSERT INTO base.verified_provider VALUES('recording',?,'br','100','exact_isrc')",(self.uid.bytes,))
        self.db.execute("INSERT INTO base.artwork_identity VALUES('song',?,'100','historical')",(self.uid.bytes,))
        self.m={"generation":"x","components":{"base":{}}}
        self.subject={"namespace":"musicbrainz_recording","id":str(self.uid)}
    def tearDown(self):self.db.close()
    def test_source_links_separate_from_collision_and_claim(self):
        inv={x["id"]:x for x in source_inventory(self.db)}
        self.assertEqual(inv["metal"]["usable_identity_edges"],2)
        self.assertEqual(inv["metal"]["unresolved_claims"],1)
        self.assertEqual(inv["vocal"]["native_genre_pairs"],2)
        p=page_source_evidence(self.db,self.m,self.subject,"specialist_identity",1)
        q=page_source_evidence(self.db,self.m,self.subject,"specialist_identity",1,p["next"])
        self.assertEqual([x["external_id"] for x in p["rows"]+q["rows"]],["x","y"])
        self.assertIsNone(q["next"])
        with self.assertRaises(Exception):page_source_evidence(self.db,self.m,self.subject,"specialist_claims",1,p["next"])
        c=page_source_evidence(self.db,self.m,self.subject,"specialist_claims")
        self.assertEqual(c["rows"][0]["evidence"],"unverified_external_identifier_claim")
    def test_provider_and_native_source_not_canonical_genre(self):
        for section in ("apple_historical_identity","apple_artwork_identity"):
            p=page_source_evidence(self.db,self.m,self.subject,section)
            self.assertEqual(p["rows"][0]["apple_id"],"100")
        p=page_native_source_genre(self.db,self.m,"vocal","synth",1)
        q=page_native_source_genre(self.db,self.m,"vocal","synth",1,p["next"])
        self.assertEqual([x["identity"]["id"] for x in p["rows"]+q["rows"]],["1","2"])
        self.assertEqual(p["rows"][0]["identity"]["namespace"],"vocal")
        with self.assertRaises(Exception):page_native_source_genre(self.db,self.m,"vocal","other",1,p["next"])
if __name__=="__main__":unittest.main()
