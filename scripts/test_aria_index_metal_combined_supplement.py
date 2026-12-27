import sqlite3,unittest
from uuid import UUID
from aria_index_metal_combined_supplement import materialize,specialist_claims
class SupplementTest(unittest.TestCase):
    def test_direct_evidence_and_conflict_guard(self):
        db=sqlite3.connect(":memory:")
        try:
            for n in ("base","bank","result"):db.execute("ATTACH DATABASE ':memory:' AS "+n)
            db.executescript("""
            CREATE TABLE bank.route(id,title,genre_mbid);
            CREATE TABLE bank.route_parent(route,parent);
            CREATE TABLE bank.route_artist(route,artist);
            CREATE TABLE bank.route_recording(route,recording);
            CREATE TABLE bank.route_release_group(route,release_group);
            CREATE TABLE base.full_genre(id,mbid);
            CREATE TABLE base.global_direct_genre(entity,entity_id,genre,votes);
            CREATE TABLE base.full_genre_quarantine(recording,genre);
            CREATE TABLE base.disc_artist(id,mbid,name);
            CREATE TABLE base.disc_recording(id,mbid,credit_id,is_video);
            CREATE TABLE base.disc_group(id,mbid,credit_id);
            CREATE TABLE base.disc_credit(id,expected_artists);
            CREATE TABLE base.disc_credit_artist(artist,credit,position);
            INSERT INTO bank.route VALUES('metal','Metal',x'01'),('progressive death metal','Progressive Death Metal',NULL),('pop','Pop',x'02');
            INSERT INTO bank.route_parent VALUES('progressive death metal','metal');
            INSERT INTO base.full_genre VALUES(1,x'01'),(2,x'02');
            INSERT INTO base.disc_credit VALUES(1,1),(2,2);
            INSERT INTO base.disc_credit_artist VALUES(10,1,0),(10,2,0);
            INSERT INTO bank.route_recording VALUES('pop',2),('metal',3);
            """)
            db.execute("INSERT INTO base.disc_artist VALUES(10,?,'Band')",(UUID(int=10).bytes,))
            for i in range(1,7):db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?)",(i,UUID(int=i).bytes,2 if i==6 else 1,int(i==5)))
            db.execute("INSERT INTO base.disc_group VALUES(1,?,1)",(UUID(int=101).bytes,))
            def claim(kind,i,source,votes):return dict(route="progressive death metal",kind=kind,mbid=str(UUID(int=i)),source=source,votes=votes,detail={})
            stats=materialize(db,[claim("artist",10,"wikidata_artist_genre_claim",None),claim("recording",4,"musicbrainz_signed_community_tag",-1),claim("recording",1,"musicbrainz_signed_community_tag",4),claim("artist",99,"wikidata_artist_genre_claim",None)])
            self.assertEqual(db.execute("SELECT entity,evidence FROM result.supp_recording ORDER BY entity").fetchall(),[(1,"musicbrainz_signed_community_tag"),(3,"inferred_from_specialist_artist_genre")])
            self.assertEqual(db.execute("SELECT entity FROM result.supp_group").fetchall(),[(1,)])
            self.assertEqual(stats["unresolved_claims"],1)
        finally:db.close()

    def test_combined_release_context_and_reverse_uses_only_original_bank_evidence(self):
        db=sqlite3.connect(":memory:")
        try:
            for n in ("base","bank","result"):db.execute("ATTACH DATABASE ':memory:' AS "+n)
            db.executescript("""
            PRAGMA automatic_index=OFF;
            CREATE TABLE bank.route(id TEXT PRIMARY KEY,title,genre_mbid);
            CREATE TABLE bank.route_parent(route,parent);
            CREATE TABLE bank.route_artist(route,artist,PRIMARY KEY(route,artist)) WITHOUT ROWID;
            CREATE TABLE bank.route_recording(route,recording,PRIMARY KEY(route,recording)) WITHOUT ROWID;
            CREATE TABLE bank.route_release_group(route,release_group,PRIMARY KEY(route,release_group)) WITHOUT ROWID;
            CREATE TABLE base.full_genre(id PRIMARY KEY,mbid);
            CREATE TABLE base.global_direct_genre(entity,entity_id,genre,votes,PRIMARY KEY(entity,entity_id,genre)) WITHOUT ROWID;
            CREATE TABLE base.full_genre_quarantine(recording,genre);
            CREATE TABLE base.disc_artist(id INTEGER PRIMARY KEY,mbid,name);
            CREATE TABLE base.disc_recording(id INTEGER PRIMARY KEY,mbid,credit_id,is_video);
            CREATE TABLE base.disc_group(id INTEGER PRIMARY KEY,mbid,credit_id);
            CREATE TABLE base.disc_credit(id INTEGER PRIMARY KEY,expected_artists);
            CREATE TABLE base.disc_credit_artist(artist,credit,position,PRIMARY KEY(credit,position)) WITHOUT ROWID;
            CREATE INDEX base.artist_credit ON disc_credit_artist(artist,credit);
            CREATE INDEX base.recording_credit ON disc_recording(credit_id);
            CREATE INDEX base.group_credit ON disc_group(credit_id);
            CREATE TABLE base.disc_group_recording(release_group,recording,PRIMARY KEY(release_group,recording)) WITHOUT ROWID;
            INSERT INTO bank.route VALUES('metal','Metal',x'01'),('progressive death metal','Progressive Death Metal',x'03'),('pop','Pop',x'02');
            INSERT INTO bank.route_parent VALUES('progressive death metal','metal');
            INSERT INTO base.full_genre VALUES(1,x'01'),(2,x'02'),(3,x'03');
            INSERT INTO base.disc_credit VALUES(10,1),(20,1),(30,1);
            INSERT INTO base.disc_credit_artist VALUES(10,10,0),(20,20,0),(30,30,0);
            INSERT INTO bank.route_recording VALUES('pop',12),('metal',13),('progressive death metal',22),('pop',23);
            INSERT INTO bank.route_release_group VALUES('progressive death metal',201);
            INSERT INTO base.global_direct_genre VALUES('recording',14,3,-2);
            INSERT INTO base.full_genre_quarantine VALUES(15,3);
            INSERT INTO base.disc_group_recording VALUES(301,31),(301,33);
            """)
            for i in (10,20,30):db.execute("INSERT INTO base.disc_artist VALUES(?,?,?)",(i,UUID(int=1000+i).bytes,"Artist "+str(i)))
            for i in (11,12,13,14,15,16,21,22,23,24,25,31,32,33):
                db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?)",(i,UUID(int=i).bytes,i//10*10,int(i==16)))
            for i,credit in ((201,20),(301,30)):
                db.execute("INSERT INTO base.disc_group VALUES(?,?,?)",(i,UUID(int=i).bytes,credit))
            def claim(kind,i,source="musicbrainz_signed_community_tag",votes=3):
                return dict(route="progressive death metal",kind=kind,mbid=str(UUID(int=i)),source=source,votes=votes,detail={})
            claims=[claim("artist",1010,"musicbrainz_signed_artist_json_tag",3),
                    claim("recording",21),claim("recording",25),claim("release_group",301),
                    claim("recording",33,votes=-1)]
            stats=materialize(db,claims,include_release_context=True)
            self.assertEqual(db.execute("SELECT entity,evidence FROM result.supp_recording ORDER BY entity").fetchall(),
                             [(11,"inferred_from_signed_artist_tag"),(13,"inferred_from_signed_artist_tag"),
                              (21,"musicbrainz_signed_community_tag"),(25,"musicbrainz_signed_community_tag"),
                              (31,"inferred_from_tagged_release_group")])
            self.assertEqual(db.execute("SELECT entity,evidence FROM result.supp_artist ORDER BY entity").fetchall(),
                             [(10,"musicbrainz_signed_artist_json_tag"),(20,"predominant_from_original_tagged_works"),
                              (30,"provisional_from_original_tagged_works")])
            self.assertEqual(db.execute("SELECT artist,support,sample,agreement_bp FROM result.artist_support ORDER BY artist").fetchall(),[(20,4,5,8000),(30,1,1,10000)])
            self.assertEqual(db.execute("SELECT entity,release_group FROM result.release_origin").fetchall(),[(31,301)])
            self.assertEqual(stats["unresolved_claims"],0)
        finally:db.close()
if __name__=="__main__":unittest.main()
