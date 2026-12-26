import sqlite3,unittest
from aria_discogs_native_index import prepare_row,SCHEMA,UPSERT
class NativeIndexTest(unittest.TestCase):
    def test_repeat_editions_and_ambiguous_artist(self):
        row={"releases_release_id":"1","releases_release_master_id":"8","releases_release_master_id_is_main_release":"true","artists_artist_id":"42","artists_artist_name":"Band","tracklist_track_title":"Song","tracklist_track_position":"A1","tracklist_track_duration":"3:10","release_genres_genre":"Rock"}
        rel,tr,cand,ar=prepare_row(row);self.assertEqual(len(cand),1)
        db=sqlite3.connect(":memory:");db.executescript(SCHEMA);db.executemany(UPSERT,cand)
        rel,tr,cand,ar=prepare_row(dict(row,releases_release_id="2",releases_release_master_id_is_main_release="false",tracklist_track_duration="3:11"))
        db.executemany(UPSERT,cand)
        self.assertEqual(db.execute("SELECT occurrences,representative_release,min_duration,max_duration FROM dc_candidate").fetchall(),[(2,1,190,191)])
        self.assertEqual(prepare_row(dict(row,artists_artist_id='["42","43"]'))[2],[])
        self.assertEqual(prepare_row(dict(row,tracklist_track_position=""))[2],[])
        self.assertEqual(prepare_row(dict(row,release_genres_genre="Non-Music"))[2],[])
