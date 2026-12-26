import csv,io
import sqlite3,unittest
from aria_discogs_native_index import prepare_row,SCHEMA,UPSERT,scan,duration_metadata,optint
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

    def test_overflow_and_malformed_duration_preserve_title(self):
        row={"releases_release_id":"1","artists_artist_id":"42","artists_artist_name":"Band","tracklist_track_title":'["Song","Another","Third"]',"tracklist_track_position":'["A1","A2","A3"]',"tracklist_track_duration":'["999999999999999999999999:01","²:01","3:10"]',"release_genres_genre":"Rock","release_styles_style":""}
        buf=io.StringIO();w=csv.DictWriter(buf,fieldnames=list(row));w.writeheader();w.writerow(row);buf.seek(0)
        db=sqlite3.connect(":memory:");db.executescript(SCHEMA)
        self.assertEqual(scan(buf,db),(1,3))
        self.assertEqual(db.execute("SELECT duration_seconds,rejected_duration FROM dc_track ORDER BY ordinal").fetchall(),[(None,"999999999999999999999999:01"),(None,"²:01"),(190,None)])
        self.assertEqual(db.execute("SELECT count(*) FROM dc_candidate").fetchone(),(3,))
        self.assertEqual(db.execute("SELECT min_duration FROM dc_candidate WHERE title_key='song'").fetchone(),(None,))
        self.assertEqual(duration_metadata("1:60"),(None,"1:60"))
        self.assertEqual(duration_metadata("99999999999999999:01"),(None,"99999999999999999:01"))
        self.assertEqual(duration_metadata("120:01"),(7201,None))
        self.assertIsNone(optint("9223372036854775808"))
        self.assertIsNone(optint("9"*5000))
        self.assertEqual(prepare_row(dict(row,artists_artist_id='["42","9223372036854775808"]'))[2],[])
