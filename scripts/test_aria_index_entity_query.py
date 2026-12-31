import sqlite3,unittest
from uuid import UUID
from aria_index_entity_query import page_entity,representative_edition,acoustic_evidence
from aria_index_official_editions import SCHEMA as EDITIONS
from aria_index_recording_aliases import SCHEMA as ALIASES

def uid(i):return str(UUID(int=i))
def raw(i):return UUID(int=i).bytes
def subject(namespace,i):return dict(namespace=namespace,id=uid(i))

class EntityQueryTest(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(":memory:");self.db.row_factory=sqlite3.Row
        for n in ("base","editions","aliases","plan","acoustic"):self.db.execute("ATTACH DATABASE ':memory:' AS "+n)
        self.db.executescript("""
        CREATE TABLE base.disc_artist(id,mbid,name);
        CREATE TABLE base.disc_credit(id,name);
        CREATE TABLE base.disc_credit_artist(credit,position,artist);
        CREATE TABLE base.disc_recording(id,mbid,title,credit_id,duration_ms,is_video);
        CREATE TABLE base.disc_group(id,mbid,title,credit_id,primary_type,first_year,first_month,first_day);
        CREATE TABLE base.disc_group_type(id,name);
        CREATE TABLE base.disc_group_recording(release_group,recording);
        CREATE TABLE base.disc_isrc(recording,isrc);
        CREATE TABLE plan.ams_source_unique_isrc(isrc,recording);
        CREATE TABLE acoustic.ab_model_rollup(mbid,ordinals,usable,missing_version,models,versions);
        CREATE TABLE acoustic.ab_crosspart_quarantine(mbid);
        INSERT INTO base.disc_credit VALUES(3,'Artist'),(4,'CoArtist');
        INSERT INTO base.disc_credit_artist VALUES(3,0,17),(3,1,17),(4,0,18);
        INSERT INTO base.disc_group_type VALUES(1,'Album');
        INSERT INTO base.disc_group_recording VALUES(101,200);
        INSERT INTO base.disc_isrc VALUES(200,'AAABC2600001'),(200,'AAABC2600002');
        INSERT INTO plan.ams_source_unique_isrc VALUES('AAABC2600001',200);
        """)
        self.db.executemany("INSERT INTO base.disc_artist VALUES(?,?,?)",[(17,raw(17),"Artist"),(18,raw(18),"CoArtist")])
        self.db.executemany("INSERT INTO base.disc_group VALUES(?,?,?,3,1,2026,12,1)",[(101,raw(101),"Album"),(102,raw(102),"Album 2")])
        self.db.executemany("INSERT INTO base.disc_recording VALUES(?,?,?,3,123000,?)",[(i,raw(i),"R"+str(i),int(i==213)) for i in range(200,214)])
        self.db.execute("INSERT INTO base.disc_recording VALUES(214,?,'other artist',4,123000,0)",(raw(214),))
        # Build attached source-local schemas using the production declarations.
        import re
        for ns,schema in (("editions",EDITIONS),("aliases",ALIASES)):
            schema=re.sub(r"CREATE TABLE (\w+)",r"CREATE TABLE "+ns+r".\1",schema)
            schema=re.sub(r"CREATE (UNIQUE )?INDEX (\w+)",lambda m:"CREATE "+(m[1] or "")+"INDEX "+ns+"."+m[2],schema)
            self.db.executescript(schema)
        self.db.execute("INSERT INTO editions.edition_credit VALUES(3,'Source credit distinct from base')")
        # Deliberately different IDs: group 91 matches MB group 101, while
        # edition recording 1 matches base 200; local integer 200 has no base UUID.
        self.db.executemany("INSERT INTO editions.edition_group_identity VALUES(?,?,?,3)",[(91,raw(101),"Album"),(92,raw(999),"New group")])
        self.db.executemany("INSERT INTO editions.edition_recording_identity VALUES(?,?)",[(1,raw(200)),(200,raw(9999))])
        self.db.executemany("INSERT INTO editions.edition VALUES(?,?,91,?,3,1,'',NULL)",[(7,raw(700),"First"),(8,raw(800),"Alt")])
        self.db.execute("INSERT INTO editions.representative_edition VALUES(91,7,'deterministic_official_fallback')")
        self.db.execute("INSERT INTO editions.edition_track_count VALUES(7,3)")
        self.db.executemany("INSERT INTO editions.edition_track VALUES(7,?,?,?,1,?,'1','Track',3,1234)",[(1,1,40,1),(1,2,41,1),(2,1,42,200)])
        self.db.execute("INSERT INTO aliases.mb_explicit_alias VALUES('recording',1,200,'Alt name','alt name','en',1,'',1,0)")
        self.db.execute("INSERT INTO aliases.mb_alias_type VALUES('recording',1,'Recording name')")
        self.db.execute("INSERT INTO aliases.mb_recording_edition_title VALUES(200,'Printed title','printed title',3,2,7,40)")
        self.db.execute("INSERT INTO acoustic.ab_model_rollup VALUES(?,'[1]',1,0,'{}','{}')",(raw(200),))
        self.db.execute("INSERT INTO acoustic.ab_crosspart_quarantine VALUES(?)",(raw(201),))
        self.m={"generation":"pinned","components":{n:{} for n in ("base","editions","aliases","plan","acoustic")}}
        self.m["components"]["editions"]["edition_snapshot"]="20261226-002605"
    def tearDown(self):self.db.close()
    def test_artist_pages_full_without_duplicate_credit(self):
        a=subject("musicbrainz_artist",17)
        p=page_entity(self.db,self.m,a,"artist_recordings",10)
        q=page_entity(self.db,self.m,a,"artist_recordings",10,p["next"])
        self.assertEqual(len(p["rows"])+len(q["rows"]),13)
        self.assertEqual(len({r["identity"]["id"] for r in p["rows"]+q["rows"]}),13)
        self.assertIsNone(q["next"])
        for foreign in (subject("musicbrainz_artist",18),subject("musicbrainz_recording",200)):
            with self.assertRaises(Exception):page_entity(self.db,self.m,foreign,"artist_recordings",10,p["next"])
        with self.assertRaises(Exception):page_entity(self.db,dict(self.m,generation="new"),a,"artist_recordings",10,p["next"])
        g=page_entity(self.db,self.m,a,"artist_release_groups")["rows"]
        self.assertEqual([r["has_official_recordings"] for r in g],[1,0])
    def test_edition_occurrences_and_uuid_only(self):
        r=representative_edition(self.db,self.m,uid(101))
        self.assertEqual(r["identity"]["id"],uid(700));self.assertEqual(r["track_count"],3)
        e=page_entity(self.db,self.m,subject("musicbrainz_release_group",101),"group_editions",1)
        self.assertEqual(e["rows"][0]["representative_method"],"deterministic_official_fallback")
        t=page_entity(self.db,self.m,subject("musicbrainz_release",700),"edition_tracks",2)
        p=page_entity(self.db,self.m,subject("musicbrainz_release",700),"edition_tracks",2,t["next"])
        rows=t["rows"]+p["rows"]
        self.assertEqual(len(rows),3)
        self.assertEqual([x["recording_mbid"] for x in rows],[uid(200),uid(200),uid(9999)])
        self.assertEqual([x["base_recording_mbid"] for x in rows],[uid(200),uid(200),None])
        self.assertEqual([x["identity"]["track_id"] for x in rows],["40","41","42"])
        self.assertEqual(rows[0]["credit"],"Source credit distinct from base")
    def test_identity_evidence(self):
        r=subject("musicbrainz_recording",200)
        a=page_entity(self.db,self.m,r,"recording_aliases")["rows"][0]
        self.assertEqual(a["alias_type"],"Recording name")
        t=page_entity(self.db,self.m,r,"recording_edition_titles")["rows"][0]
        self.assertEqual(t["title"],"Printed title")
        i=page_entity(self.db,self.m,r,"recording_isrcs")["rows"]
        self.assertEqual([x["globally_unique_in_snapshot"] for x in i],[1,0])
        self.assertEqual(acoustic_evidence(self.db,self.m,uid(200))["state"],"model_evidence")
        self.assertEqual(acoustic_evidence(self.db,self.m,uid(201))["state"],"quarantined_crosspart")
        self.assertEqual(acoustic_evidence(self.db,self.m,uid(202))["state"],"not_present")
if __name__=="__main__":unittest.main()
