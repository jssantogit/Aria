import datetime as dt,sqlite3,unittest
from uuid import UUID
from aria_index_editorial_revision import prepare_formats,typed_rows,editorial_expected,NEW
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
        prepare_formats(db,dict(name="reissue",forward="reissue of",reverse="reissued as",target="entity0"))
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
