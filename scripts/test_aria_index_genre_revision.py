import sqlite3,unittest
from uuid import UUID
from aria_index_genre_revision import revised_rows, additions, revised_expected
from aria_index_static_v2 import route_segment
from test_aria_index_query_bank import QueryTest

class RevisionTest(QueryTest):
    def setUp(self):
        super().setUp()
        self.db.execute("ATTACH DATABASE ':memory:' AS induction")
        self.db.executescript("""
          CREATE TABLE induction.induced_recording(route,recording,recording_mbid,artist,artist_mbid,evidence,artist_votes,artist_support,artist_sample,PRIMARY KEY(route,recording));
          CREATE TABLE induction.induced_artist(route,artist,artist_mbid,support,sample,agreement_bp,evidence,PRIMARY KEY(route,artist));
          CREATE TABLE induction.induced_group(route,release_group,release_group_mbid,artist,artist_mbid,evidence,artist_votes,artist_support,artist_sample,PRIMARY KEY(route,release_group));
          CREATE TABLE bank.route_artist(route,artist,artist_mbid,direct_votes,inference_class,inference_support,inference_sample,agreement_bp);
          CREATE TABLE bank.route_release_group(route,release_group,release_group_mbid,direct_votes);
          CREATE TABLE base.disc_artist(id,mbid,name);
          CREATE TABLE base.disc_group(id,mbid,title,credit_id,primary_type,first_year,first_month,first_day);
          CREATE TABLE base.disc_group_type(id,name);
          CREATE TABLE dcctx.dc_route_release(route,release_id);
          INSERT INTO base.disc_group_type VALUES(1,'Album'),(2,'Single');
          """)
        self.db.execute("INSERT INTO base.disc_artist VALUES(1,?,'Artist')",(UUID(int=100).bytes,))
        self.db.execute("INSERT INTO base.disc_artist VALUES(2,?,'Other')",(UUID(int=101).bytes,))
        self.db.execute("INSERT INTO bank.route_artist VALUES('rock',1,?,0,'secondary_inferred',2,4,5000)",(UUID(int=100).bytes,))
        for num in (1,2):
            self.db.execute("INSERT INTO induction.induced_artist VALUES('rock',?,?,1,1,10000,'provisional_predominant_from_original_recordings')",(num,UUID(int=99+num).bytes))
        for num in (24,25):
            self.db.execute("INSERT INTO induction.induced_recording VALUES('rock',?,?,1,?,'inferred_from_direct_artist_genre',1,NULL,NULL)",(num,UUID(int=num).bytes,UUID(int=100).bytes))
        for num in (1,2):
            self.db.execute("INSERT INTO base.disc_group VALUES(?,?,?,1,?,2026,1,1)",(num,UUID(int=200+num).bytes,str(num),num))
            self.db.execute("INSERT INTO induction.induced_group VALUES('rock',?,?,1,?,'inferred_from_direct_artist_genre',1,NULL,NULL)",(num,UUID(int=200+num).bytes,UUID(int=100).bytes))
    def test_fold_and_context(self):
        track=list(revised_rows(self.db,self.m,"rock","tracks"))
        self.assertEqual(len(track),25)
        self.assertEqual(track[0]["evidence"],"direct_recording_membership")
        self.assertEqual(track[-1]["evidence"],"inferred_from_direct_artist_genre")
        self.assertEqual(len({r["identity"]["id"] for r in track}),25)
        self.assertFalse(list(revised_rows(self.db,self.m,"rock","related_releases")))
        self.assertFalse(list(revised_rows(self.db,self.m,"rock","related_artists")))
        artists=list(revised_rows(self.db,self.m,"rock","artists"))
        self.assertEqual(len(artists),2)
        self.assertEqual(artists[-1]["evidence"],"provisional_predominant_from_original_recordings")
        self.assertEqual(len(list(additions(self.db,"rock","albums"))),1)
        self.assertEqual(len(list(additions(self.db,"rock","singles_eps"))),1)
        n=revised_expected(self.db,"genre");key="genre/"+route_segment("rock")+"/"
        self.assertEqual([n[key+s] for s in ("tracks","artists","albums","singles_eps","related_releases","related_artists")],[25,2,1,1,0,0])
if __name__=="__main__":unittest.main()
