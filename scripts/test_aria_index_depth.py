import sqlite3,unittest
from unittest.mock import patch
from uuid import UUID
from aria_index_depth import SCHEMA,materialize
def gid(i):return str(UUID(int=i))
class DepthTest(unittest.TestCase):
    def test_full_joint_no_genre_inheritance_and_negative_veto(self):
        db=sqlite3.connect(":memory:")
        db.executescript("""
        CREATE TABLE signed_recording_genre(genre BLOB,recording BLOB,votes INTEGER);
        CREATE TABLE usable_edge(kind TEXT,mbid BLOB,source TEXT);
        ATTACH DATABASE ':memory:' AS w;
        CREATE TABLE w.tag(id INTEGER,name TEXT);
        CREATE TABLE w.workspace_genre(gid TEXT,tag TEXT);
        CREATE TABLE w.fast_association(tag INTEGER,recording INTEGER,votes INTEGER,artist_credit INTEGER);
        CREATE TABLE w.recording_identity(id INTEGER,gid TEXT);
        CREATE TABLE w.recording_release_group(recording INTEGER,release_group INTEGER,primary_type TEXT);
        INSERT INTO w.tag VALUES(1,'death metal'),(2,'rock');
        INSERT INTO w.fast_association VALUES(1,10,5,1),(1,11,2,1),(1,12,7,1),(2,10,2,1);
        INSERT INTO w.recording_release_group VALUES(10,100,'Album'),(11,100,'Album'),(11,101,'Album'),(12,102,'Single');
        """)
        db.executemany("INSERT INTO w.workspace_genre VALUES(?,?)",[(gid(1),"death metal"),(gid(2),"rock")])
        db.executemany("INSERT INTO w.recording_identity VALUES(?,?)",[(i,gid(i)) for i in (10,11,12)])
        db.executescript(SCHEMA)
        def groups(conn,_):
            conn.executemany("INSERT INTO group_tag VALUES(?,?,?)",[(100,1,6),(101,1,-1),(102,2,4)])
        with patch("aria_index_depth.load_groups",groups):res=materialize(db,None)
        self.assertEqual(res,1)
        self.assertEqual(db.execute("SELECT genre,recording FROM full_recording_genre").fetchall(),[(1,10)])
        self.assertEqual(db.execute("SELECT genre,release_group FROM full_group_genre").fetchall(),[(1,100)])
        self.assertEqual(db.execute("SELECT COUNT(*) FROM full_recording").fetchone()[0],1)
        db.close()
if __name__=="__main__":unittest.main()
