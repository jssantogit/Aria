import sqlite3
import unittest
from uuid import UUID
from aria_authorial_bank_projection import prepare_years
from aria_artist_collections import compile_artist, evidence_stream


def uid(n):
    return str(UUID(int=n))


def row(i, **kwargs):
    return dict(rid=uid(i), title=str(i), credit="Credit", duration=120000, size=1,
                group=uid(1000+i), year=1990+i, **kwargs)


def select(pool):
    scope="entity/musicbrainz_artist/"+uid(500)+"/artist_recordings"
    return {kind: rows for kind, _, rows in compile_artist(uid(500), scope, pool)}


class ArtistCollectionsTest(unittest.TestCase):
    def test_essentials_first_exclusion_and_output_parity(self):
        hits=[row(i,ams=.8) for i in range(1,7)]
        for reason,pool in [
            ("eligible",hits),
            ("single_credit",[dict(r,size=2) for r in hits]),
            ("observed",[row(i) for i in range(1,7)]),
            ("scored",[row(i,spotify=10) for i in range(1,7)]),
            ("above_cutoff",[dict(r,ams=.4) for r in hits]),
            ("distinct_titles",[dict(r,title="Same") for r in hits]),
            ("eligible",[dict(r,group=uid(1001)) for r in hits]),
        ]:
            with self.subTest(reason=reason):
                detail={}
                args=(uid(500),"entity/musicbrainz_artist/"+uid(500)+"/artist_recordings",pool)
                result=list(compile_artist(*args,diagnostics=detail))
                self.assertEqual(result,list(compile_artist(*args)))
                self.assertEqual(detail["outcome"],reason)
                self.assertEqual(any(k=="artist_essentials" for k,_,_ in result),reason=="eligible")

    def test_album_rotation_fills_only_the_shortfall(self):
        pool=[dict(row(i,ams=.9),group=uid(1001)) for i in range(1,10)]
        pool.append(dict(row(10,ams=.7),group=uid(1002)))
        hits=select(pool)["artist_essentials"]
        self.assertEqual(len(hits),6)
        self.assertEqual(hits[1]["group_id"],uid(1002))
        self.assertEqual(hits,select(pool[::-1])["artist_essentials"])
        self.assertNotIn("artist_essentials",select(pool[:5]+[row(11,ams=.49)]))
        versions=[dict(r,version="live") for r in pool]
        self.assertNotIn("artist_live",select(versions))

    def test_roles_formats_and_relationships_are_independent(self):
        pool=[row(i, spotify=i) for i in range(1, 21)]
        for n,version in enumerate(("live","acoustic","remix")):
            pool.extend(row(i+30+n*6, version=version) for i in range(6))
        pool.extend(dict(row(i+50), role="guest", size=2, source="official") for i in range(6))
        for i,relation in enumerate(("verified_similarity","documented_influence")):
            pool.extend(row(j+60+i*6, peer=uid(600+j%2), relation=relation, source="proof") for j in range(6))
        by_kind=select(pool)
        self.assertEqual(set(by_kind), {"artist_"+s for s in
            ("live","acoustic","remixes","essentials","deep_cuts","career","guest","related","influences")})
        ids=lambda k:{r["identity"]["id"] for r in by_kind[k]}
        self.assertFalse(ids("artist_essentials") & ids("artist_deep_cuts"))
        self.assertEqual(ids("artist_deep_cuts"), {uid(i) for i in range(1,11)})
        self.assertTrue(all(r["original_year"]<=s["original_year"] for r,s in
            zip(by_kind["artist_career"],by_kind["artist_career"][1:])))

    def test_unknown_counts_and_titles_are_not_proof(self):
        rows=[dict(row(i),title="Acoustic Live Remix "+str(i),year=2001) for i in range(1,21)]
        self.assertEqual(select(rows),{})
        self.assertEqual(select([dict(r,lb=0) for r in rows]),{})

    def test_sql_joins_and_group_identity(self):
        db=sqlite3.connect(":memory:")
        db.row_factory=sqlite3.Row
        db.executescript("""
        ATTACH ':memory:' AS base;
        ATTACH ':memory:' AS formats;
        CREATE TABLE base.disc_artist(id,mbid);
        CREATE TABLE base.disc_recording(id,mbid,title,credit_id,duration_ms,is_video);
        CREATE TABLE base.disc_credit(id,name);
        CREATE TABLE base.disc_group(id,mbid,primary_type,first_year);
        CREATE TABLE base.disc_group_type(id,name);
        INSERT INTO base.disc_group_type VALUES(1,'Album');
        CREATE TABLE base.disc_group_recording(recording,release_group);
        CREATE TABLE formats.group_type(group_id,type_id);
        CREATE TABLE formats.type(id,label);
        CREATE TABLE formats.group_identity(id,mbid,primary_type);
        CREATE TABLE ca(credit,artist);
        CREATE TABLE cs(credit,n);
        INSERT INTO ca VALUES(1,1);
        INSERT INTO cs VALUES(1,1);
        INSERT INTO base.disc_credit VALUES(1,'Artist');
        INSERT INTO formats.type VALUES(1,'Live');
        """)
        db.execute("INSERT INTO base.disc_artist VALUES(1,?)",(UUID(int=500).bytes,))
        for i in range(1,21):
            gid=UUID(int=100+i).bytes
            db.execute("INSERT INTO base.disc_recording VALUES(?,?,?,1,180000,?)",
                       (i,UUID(int=i).bytes,str(i),int(i==20)))
            db.execute("INSERT INTO base.disc_group VALUES(?,?,1,?)",(i,gid,2000+i))
            db.execute("INSERT INTO base.disc_group_recording VALUES(?,?)",(i,i))
            db.execute("INSERT INTO formats.group_identity VALUES(?,?,1)",(i,gid))
            if i>12:
                db.execute("INSERT INTO formats.group_type VALUES(?,1)",(i,))
        self.assertEqual(prepare_years(db, keep_formats=True)["recordings"],12)
        snapshot=dict(generation="g",scope="aria_recording_popularity_v1",
                      rows=[dict(recording_mbid=uid(i),spotify_plays=i) for i in range(1,13)])
        [(seed,pool)]=list(evidence_stream(db,"g",snapshot))
        self.assertEqual((seed,len(pool)),(1,19))
        selected=select(pool)
        self.assertEqual(len(selected["artist_live"]),7)
        self.assertEqual(len(selected["artist_essentials"]),6)
        self.assertEqual(len(selected["artist_career"]),12)
        db.close()


if __name__=="__main__":
    unittest.main()
