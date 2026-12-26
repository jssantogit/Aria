import sqlite3,unittest
from uuid import UUID
from aria_index_metal_supplement import materialize,specialist_claims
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
if __name__=="__main__":unittest.main()
