import datetime as dt,sqlite3,unittest
from uuid import UUID
from aria_index_editorial_revision import prepare_formats,typed_rows,editorial_expected,NEW,annotate_artwork_hints,discogs_native_expected,discogs_native_typed_rows
from aria_index_static_v2 import route_segment
from unittest.mock import patch
class EditorialRevisionTest(unittest.TestCase):
    def test_exact_uuid_types_dates_and_real_edition_direction(self):
        db=sqlite3.connect(":memory:")
        db.execute("ATTACH DATABASE ':memory:' AS formats")
        db.executescript("""
          CREATE TABLE formats.group_identity(id INTEGER,mbid BLOB,primary_type INTEGER);
          CREATE TABLE formats.explicit_group_forms(group_mbid BLOB,type TEXT);
          CREATE TABLE formats.relationship_type(id INTEGER,name TEXT,forward_phrase TEXT,reverse_phrase TEXT);
          CREATE TABLE formats.typed_edition_relations(name TEXT,forward_phrase TEXT,reverse_phrase TEXT,
             entity0_mbid BLOB,entity1_mbid BLOB,entity0_group_mbid BLOB,entity1_group_mbid BLOB,
             entity0_status TEXT,entity1_status TEXT,entity0_title TEXT,entity1_title TEXT);
        """)
        keys=[UUID(int=i).bytes for i in range(1,8)]
        db.executemany("INSERT INTO formats.group_identity VALUES(?,?,?)",[(90+i,k,1) for i,k in enumerate(keys[:4])])
        db.executemany("INSERT INTO formats.explicit_group_forms VALUES(?,?)",[(keys[0],"Live"),(keys[0],"Remix"),(keys[1],"Compilation")])
        db.execute("INSERT INTO formats.relationship_type VALUES(1,'reissue','reissue of','reissued as')")
        db.execute("INSERT INTO formats.typed_edition_relations VALUES(?,?,?,?,?,?,?,?,?,?,?)",
          ("reissue","reissue of","reissued as",keys[4],keys[5],keys[0],keys[0],"Official","Official","Exact edition","Original"))
        db.execute("INSERT INTO formats.typed_edition_relations VALUES(?,?,?,?,?,?,?,?,?,?,?)",
          ("reissue","reissue of","reissued as",keys[6],keys[5],keys[0],keys[0],"Official","Bootleg","Unsupported","Original"))
        proof=prepare_formats(db,dict(name="reissue",forward="reissue of",reverse="reissued as",target="entity0"))
        self.assertEqual(proof["reissue_editions"],1)
        def row(i,primary="Album",day=10):
            return dict(identity=dict(namespace="musicbrainz_release_group",id=str(UUID(bytes=keys[i]))),
                primary_type=primary,title="same title",first_year=2026,first_month=12,first_day=day)
        supplied=[row(0),row(1),row(2,"EP",None),row(3,"Album",29),row(6)]
        out=list(typed_rows(db,supplied,dt.date(2026,12,27)))
        forms=[(kind,r["identity"]["id"]) for kind,r in out]
        self.assertIn(("live",str(UUID(bytes=keys[0]))),forms)
        self.assertIn(("remixes",str(UUID(bytes=keys[0]))),forms)
        self.assertIn(("compilations",str(UUID(bytes=keys[1]))),forms)
        self.assertIn(("editorial_singles_eps",str(UUID(bytes=keys[2]))),forms)
        self.assertIn(("editorial_albums",str(UUID(bytes=keys[3]))),forms)
        self.assertNotIn(("launches",str(UUID(bytes=keys[3]))),forms)
        self.assertNotIn(("editorial_albums",str(UUID(bytes=keys[6]))),forms)
        self.assertNotIn(("editorial_albums",str(UUID(bytes=keys[0]))),forms)
        edition=next(r for kind,r in out if kind=="reissues")
        self.assertEqual(edition["identity"],dict(namespace="musicbrainz_release",id=str(UUID(bytes=keys[4]))))
        self.assertEqual(edition["group_mbid"],str(UUID(bytes=keys[0])))
        self.assertEqual(edition["title"],"Exact edition")
        db.close()

    def test_independent_sql_counts_match_typed_rows(self):
        db=sqlite3.connect(":memory:")
        db.execute("ATTACH DATABASE ':memory:' AS formats")
        db.execute("ATTACH DATABASE ':memory:' AS base")
        db.executescript("""
          CREATE TABLE formats.group_identity(id INTEGER,mbid BLOB,primary_type INTEGER);
          CREATE TABLE formats.explicit_group_forms(group_mbid BLOB,type TEXT);
          CREATE TABLE base.disc_group(id INTEGER,mbid BLOB,primary_type INTEGER,first_year INTEGER,first_month INTEGER,first_day INTEGER);
          CREATE TABLE base.disc_group_type(id INTEGER,name TEXT);
          CREATE TABLE member(route TEXT,entity INTEGER);
          INSERT INTO base.disc_group_type VALUES(1,'Album'),(2,'EP');
        """)
        keys=[UUID(int=i).bytes for i in range(1,5)]
        groups=[(1,keys[0],1,2026,12,12),(2,keys[1],2,2026,12,28),(3,keys[2],1,2026,2,30),(4,keys[3],1,2026,12,20)]
        db.executemany("INSERT INTO base.disc_group VALUES(?,?,?,?,?,?)",groups)
        db.executemany("INSERT INTO member VALUES('test',?)",[(i,) for i in range(1,5)])
        db.executemany("INSERT INTO formats.group_identity VALUES(?,?,?)",[(100+i,k,1) for i,k in enumerate(keys[:3])])
        db.executemany("INSERT INTO formats.explicit_group_forms VALUES(?,?)",[(keys[0],"Live"),(keys[0],"Remix")])
        prepare_formats(db)
        as_of=dt.date(2026,12,27)
        rows=[dict(identity=dict(namespace="musicbrainz_release_group",id=str(UUID(bytes=k))),primary_type="Album" if t==1 else "EP",
                   title="same",first_year=y,first_month=m,first_day=d) for _,k,t,y,m,d in groups]
        counts={sec:0 for sec in NEW}
        for sec,row in typed_rows(db,rows,as_of):counts[sec]+=1
        prefix="genre/"+route_segment("test")+"/"
        with patch("aria_index_editorial_revision.merged_expected",return_value={}),patch("aria_index_editorial_revision.routes",return_value=[{"id":"test"}]),patch("aria_index_editorial_revision.membership_sql",return_value="SELECT route,entity FROM main.member"):
            self.assertEqual(editorial_expected(db,"genre",as_of),{prefix+k:v for k,v in counts.items()})
        self.assertEqual(counts["launches"],2)
        self.assertEqual(counts["editorial_albums"],1)
        db.close()

    def test_materialized_known_mask_releases_the_tenth_attach_slot(self):
        db=sqlite3.connect(":memory:")
        db.setlimit(sqlite3.SQLITE_LIMIT_ATTACHED,10)
        db.execute("ATTACH DATABASE ':memory:' AS formats")
        for i in range(9):db.execute("ATTACH DATABASE ':memory:' AS dummy"+str(i))
        db.executescript("""
          CREATE TABLE formats.group_identity(id INTEGER,mbid BLOB,primary_type INTEGER);
          CREATE TABLE formats.explicit_group_forms(group_mbid BLOB,type TEXT);
        """)
        keys=[UUID(int=i).bytes for i in range(1,4)]
        db.executemany("INSERT INTO formats.group_identity VALUES(?,?,1)",[(1,keys[0]),(2,keys[1])])
        db.execute("INSERT INTO formats.explicit_group_forms VALUES(?,?)",(keys[0],"Live"))
        db.commit()
        with self.assertRaises(sqlite3.OperationalError):db.execute("ATTACH DATABASE ':memory:' AS caahints")
        db.execute("PRAGMA query_only=ON")
        proof=prepare_formats(db)
        self.assertEqual(proof["known_group_identities"],2)
        self.assertEqual(proof["secondary_groups"],1)
        self.assertEqual(db.execute("PRAGMA query_only").fetchone()[0],1)
        self.assertNotIn("formats",[r[1] for r in db.execute("PRAGMA database_list")])
        db.execute("ATTACH DATABASE ':memory:' AS caahints")
        rows=[dict(identity=dict(namespace="musicbrainz_release_group",id=str(UUID(bytes=k))),
                   primary_type="Album",title="T",first_year=2020) for k in keys]
        forms=[(kind,r["identity"]["id"]) for kind,r in typed_rows(db,rows,dt.date(2026,12,27))]
        self.assertEqual(forms,[("live",str(UUID(bytes=keys[0]))),
                                ("editorial_albums",str(UUID(bytes=keys[1])))])
        db.close()

    def test_compact_hints_belong_to_exact_recording_group_and_edition(self):
        db=sqlite3.connect(":memory:")
        db.execute("ATTACH DATABASE ':memory:' AS base");db.execute("ATTACH DATABASE ':memory:' AS hints")
        db.executescript("""
            CREATE TABLE base.disc_recording(id INTEGER,mbid BLOB);
            CREATE TABLE base.disc_group(id INTEGER,mbid BLOB);
            CREATE TABLE base.disc_credit(id INTEGER,name TEXT);
            CREATE TABLE hints.recording_hint(recording INTEGER,isrc TEXT);
            CREATE TABLE hints.group_hint(release_group INTEGER,gtin TEXT,edition_mbid BLOB,title TEXT,credit_id INTEGER,barcode_raw TEXT);
            INSERT INTO base.disc_credit VALUES(7,'Exact Artist');
            INSERT INTO hints.recording_hint VALUES(1,'USABC2612345');
        """)
        db.execute("INSERT INTO base.disc_recording VALUES(?,?)",(1,UUID(int=11).bytes))
        db.execute("INSERT INTO base.disc_group VALUES(?,?)",(1,UUID(int=21).bytes))
        db.execute("INSERT INTO hints.group_hint VALUES(?,?,?,?,?,?)",(1,"00036000291452",UUID(int=31).bytes,"Edition",7,"036000291452"))
        def row(ns,i,**kw):return dict(identity=dict(namespace=ns,id=str(UUID(int=i))),title="Same",**kw)
        rows=[row("musicbrainz_recording",11),row("musicbrainz_recording",12),
              row("musicbrainz_release_group",21),row("musicbrainz_release",31,group_mbid=str(UUID(int=21))),
              row("musicbrainz_release",32,group_mbid=str(UUID(int=21)))]
        stats={};result=list(annotate_artwork_hints(db,rows,stats))
        self.assertEqual(stats,dict(examined=5,hinted=3))
        self.assertEqual(result[0]["artwork_identity_hint"]["isrcs"],["USABC2612345"])
        self.assertNotIn("artwork_identity_hint",result[1])
        self.assertEqual(result[2]["artwork_identity_hint"]["editions"][0]["edition_id"],str(UUID(int=31)))
        self.assertEqual(result[3]["artwork_identity_hint"]["id"],str(UUID(int=31)))
        self.assertNotIn("artwork_identity_hint",result[4])
        self.assertEqual([r["identity"] for r in rows],[r["identity"] for r in result])
        db.close()

    def test_recording_album_occurrence_respects_exact_subject_and_canonical_credit(self):
        db=sqlite3.connect(":memory:")
        for name in ("base","hints","recalbum"):db.execute("ATTACH DATABASE ':memory:' AS "+name)
        db.executescript("""
            CREATE TABLE base.disc_recording(id INTEGER,mbid BLOB,credit_id INTEGER,is_video INTEGER);
            CREATE TABLE base.disc_credit(id INTEGER,name TEXT);
            CREATE TABLE hints.recording_hint(recording INTEGER,isrc TEXT);
            CREATE TABLE recalbum.recording_album_hint(recording INTEGER,edition INTEGER);
            CREATE TABLE recalbum.edition_hint(edition INTEGER,edition_mbid BLOB,gtin TEXT,title TEXT,credit_id INTEGER);
            INSERT INTO base.disc_credit VALUES(7,'Artist'),(8,'Other');
            INSERT INTO hints.recording_hint VALUES(1,'USABC2612345');
            INSERT INTO recalbum.recording_album_hint VALUES(1,3),(2,3),(3,3);
        """)
        for i,credit,video in [(1,7,0),(2,8,0),(3,7,1)]:
            db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,?)",(i,UUID(int=i+10).bytes,credit,video))
        db.execute("INSERT INTO recalbum.edition_hint VALUES(?,?,?,?,?)",(3,UUID(int=33).bytes,"00036000291452","Album",7))
        rows=[dict(identity=dict(namespace="musicbrainz_recording",id=str(UUID(int=i+10))),title="Track") for i in (1,2,3,4)]
        stats={};out=list(annotate_artwork_hints(db,rows,stats,True))
        h=out[0]["artwork_identity_hint"]
        self.assertEqual(h["isrcs"],["USABC2612345"])
        self.assertEqual(h["recording_album"]["recording_id"],rows[0]["identity"]["id"])
        self.assertEqual(h["recording_album"]["edition_id"],str(UUID(int=33)))
        self.assertEqual(h["recording_album"]["evidence"],"official_track_in_unique_gtin_edition_same_credit")
        self.assertEqual(stats,dict(examined=4,hinted=1,recording_album=1))
        self.assertTrue(all("artwork_identity_hint" not in r for r in out[1:]))
        self.assertEqual([r["identity"] for r in rows],[r["identity"] for r in out])
        db.close()

    def test_caa_front_nomination_binds_exact_recording_uuid_and_credit_only(self):
        db=sqlite3.connect(":memory:")
        for name in ("base","hints","caahints"):db.execute("ATTACH DATABASE ':memory:' AS "+name)
        db.executescript("""
            CREATE TABLE base.disc_recording(id INTEGER,mbid BLOB);
            CREATE TABLE hints.recording_hint(recording INTEGER,isrc TEXT);
            CREATE TABLE caahints.recording_hint(recording_mbid BLOB,edition_id INTEGER);
            CREATE TABLE caahints.edition_hint(edition_id INTEGER,edition_mbid BLOB,credit TEXT);
        """)
        for i in (11,12):
            db.execute("INSERT INTO base.disc_recording VALUES(?,?)",(i,UUID(int=i).bytes))
            db.execute("INSERT INTO caahints.recording_hint VALUES(?,?)",(UUID(int=i).bytes,3))
        db.execute("INSERT INTO caahints.edition_hint VALUES(?,?,?)",(3,UUID(int=33).bytes,"Artist"))
        rows=[dict(identity=dict(namespace="musicbrainz_recording",id=str(UUID(int=i))),title="Track",credit=credit)
            for i,credit in ((11,"Artist"),(12,"Other"),(13,"Artist"))]
        stats={};out=list(annotate_artwork_hints(db,rows,stats,caa_front_hints=True))
        h=out[0]["artwork_identity_hint"]["recording_caa"]
        self.assertEqual(h["recording_id"],rows[0]["identity"]["id"])
        self.assertEqual(h["edition_id"],str(UUID(int=33)))
        self.assertEqual(h["evidence"],"official_recording_occurrence_caa_front_type_candidate")
        self.assertTrue(all("artwork_identity_hint" not in r for r in out[1:]))
        self.assertEqual(stats,dict(examined=3,hinted=1,recording_caa=1))
        db.close()

    def test_discogs_reissue_route_is_native_and_requires_explicit_form(self):
        db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row
        for name in ("base","bank","dcctx","dcformat"):db.execute("ATTACH DATABASE ':memory:' AS "+name)
        db.executescript("""
            CREATE TABLE bank.route(id TEXT,title TEXT,state TEXT,kind TEXT);
            INSERT INTO bank.route VALUES('metal','Metal','active','genre');
            CREATE TABLE base.dc_release(id INTEGER,title TEXT,released TEXT,artist_ids TEXT,genres TEXT,styles TEXT);
            INSERT INTO base.dc_release VALUES(1,'Official edition','2024','[7]','["Rock"]','["Heavy Metal"]'),(2,'Remastered','2025','[7]','["Rock"]','["Heavy Metal"]');
            CREATE TABLE dcctx.dc_route_release(route TEXT,release_id INTEGER,style_labels TEXT,genre_labels TEXT);
            INSERT INTO dcctx.dc_route_release VALUES('metal',1,'Heavy Metal','Rock'),('metal',2,'Heavy Metal','Rock');
            CREATE TABLE dcformat.release_format(release_id INTEGER,form TEXT);
            INSERT INTO dcformat.release_format VALUES(1,'reissue'),(1,'compilation'),(2,'remastered');
        """)
        expected=discogs_native_expected(db,{})
        self.assertEqual(expected["genre/"+route_segment("metal")+"/discogs_reissues"],1)
        rows=list(discogs_native_typed_rows(db,dict(generation="g",components={"dcctx":{}}),"metal","discogs_reissues"))
        self.assertEqual(len(rows),1)
        self.assertEqual(rows[0]["identity"],{"namespace":"discogs_release","id":"1"})
        self.assertEqual(rows[0]["editorial_form"],"discogs_reissues")
        self.assertEqual(rows[0]["format_evidence"],"discogs_explicit_format_description")
        self.assertEqual(list(discogs_native_typed_rows(db,dict(generation="g",components={"dcctx":{}}),"metal","discogs_remixes")),[])
        db.close()
