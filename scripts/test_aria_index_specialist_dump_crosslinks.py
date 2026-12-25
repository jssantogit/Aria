import gzip
import hashlib
import io
import json
import sqlite3
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from aria_index_specialist_dump_crosslinks import WIDTH, REL, ENTITIES, DB_SCHEMA, run, classify_url, hosts_for, select_edges

class DumpCrosslinksTest(unittest.TestCase):
    def test_fixture_links_roles_and_conflicts(self):
        registry=json.loads(Path("docs/research/aria-specialist-source-registry.json").read_text())
        def row(table,vals):
            a=["\\N"]*WIDTH[table]
            for i,v in vals.items(): a[i]=str(v)
            return "\t".join(a)+"\n"
        def gid(n): return f"00000000-0000-4000-8000-{n:012d}"
        data={k:"" for k in WIDTH}
        data["url"]="".join([row("url",{0:1,2:"https://ra.co/dj/alpha"}),row("url",{0:2,2:"https://vgmdb.net/artist/123"}),row("url",{0:3,2:"https://ra.co/dj/conflict"}),row("url",{0:4,2:"https://ra.co/dj/ended"}),row("url",{0:5,2:"https://ra.co/dj/other"}),row("url",{0:6,2:"https://www.riddimguide.com/song/1"}),row("url",{0:7,2:"https://thesession.org/tunes/123"})])
        data["link_type"]=row("link_type",{0:10,4:"artist",5:"url",6:"other databases",12:"f"})+row("link_type",{0:20,4:"artist",5:"url",6:"streaming",12:"f"})+row("link_type",{0:30,4:"recording",5:"url",6:"other databases",12:"f"})+row("link_type",{0:40,4:"url",5:"work",6:"other databases",12:"f"})
        data["link"]=row("link",{0:1,1:10,10:"f"})+row("link",{0:2,1:10,10:"t"})+row("link",{0:3,1:20,10:"f"})+row("link",{0:4,1:30,10:"f"})+row("link",{0:5,1:40,10:"f"})
        data["l_artist_url"]="".join(row("l_artist_url",{1:l,2:a,3:u}) for l,a,u in [(1,10,1),(1,11,2),(1,10,3),(1,11,3),(2,10,4),(3,10,5)])
        data["l_recording_url"]=row("l_recording_url",{1:4,2:12,3:6})
        data["artist"]=row("artist",{0:10,1:gid(10)})+row("artist",{0:11,1:gid(11)})
        data["recording"]=row("recording",{0:12,1:gid(12),8:"t"})
        data["l_url_work"]=row("l_url_work",{1:5,2:7,3:13})
        # Literal seven-column COPY row independent of the parser WIDTH map.
        data["work"]="13\t"+gid(13)+"\tTest work\t\\N\t\t0\t2026-12-16 00:28:10+00\n"
        with tempfile.TemporaryDirectory() as td:
            path=Path(td);core=path/"core.tar.bz2"; out=path/"edges.gz"
            with tarfile.open(core,"w:bz2") as tar:
                for name,content in reversed(list(data.items())):
                    value=content.encode();info=tarfile.TarInfo("mbdump/"+name);info.size=len(value)
                    tar.addfile(info,io.BytesIO(value))
            with patch("aria_index_specialist_dump_crosslinks.BATCH", 2):
                report=run(core,registry,out,"test",path)
            self.assertEqual(report["edge_sha256"],hashlib.sha256(out.read_bytes()).hexdigest())
            self.assertEqual(report["identity_edges"],3)
            self.assertEqual(report["conflict_rows"],2)
            self.assertEqual(report["distinct_entity_mbids"],3)
            self.assertEqual(report["distinct_by_entity"],{"artist":2,"work":1})
            edges=[json.loads(r) for r in gzip.open(out,"rt")]
            self.assertEqual({r["source"] for r in edges},{"resident_advisor","vgmdb","the_session"})
            self.assertTrue(all(r["external_id"] for r in edges if r["entity"]=="artist"))
            self.assertEqual([r["mbid"] for r in edges if r["entity"]=="work"],[gid(13)])
        self.assertIsNone(classify_url(b"https://ra.co.evil.example/dj/alpha",hosts_for(registry)))

    def test_dense_scope_retains_every_qualifying_edge(self):
        registry=json.loads(Path("docs/research/aria-specialist-source-registry.json").read_text())
        with sqlite3.connect(":memory:") as db:
            db.executescript(DB_SCHEMA)
            db.execute("INSERT INTO lt VALUES (1,'other databases','artist')")
            db.execute("INSERT INTO link VALUES (1,1)")
            db.executemany("INSERT INTO url VALUES (?,?,?,?)",
                           ((i,"resident_advisor",str(i),str(i)) for i in range(1,8193)))
            db.executemany("INSERT INTO rel VALUES ('artist',?,?,1)",
                           ((i,i) for i in range(1,8193)))
            self.assertEqual(select_edges(db,registry),(0,8192))
            self.assertEqual(db.execute("SELECT count(*) FROM selected").fetchone()[0],8192)

if __name__=="__main__":
    unittest.main()
