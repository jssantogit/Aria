import datetime as dt,sqlite3,unittest
from uuid import UUID
from aria_index_home_history import prepare,rows,route,independent_counts,window_weeks
class HomeHistoryTest(unittest.TestCase):
    def test_week_boundary_original_dates_and_leap_days(self):
        db=sqlite3.connect(":memory:")
        db.execute("ATTACH DATABASE ':memory:' AS base")
        db.executescript("""
          CREATE TABLE base.disc_group(id INTEGER,mbid BLOB,title TEXT,credit_id INTEGER,primary_type INTEGER,first_year INTEGER,first_month INTEGER,first_day INTEGER);
          CREATE TABLE base.disc_group_type(id INTEGER,name TEXT);
          CREATE TABLE base.disc_credit(id INTEGER,name TEXT);
          INSERT INTO base.disc_group_type VALUES(1,'Album'),(2,'EP');
          INSERT INTO base.disc_credit VALUES(7,'Artist');
        """)
        groups=[(1,1,2016,12,27),(2,1,2017,1,1),(3,1,2021,12,28),(4,2,2017,1,1),(5,1,2017,2,29),(6,1,2022,2,None),(7,1,2023,1,1),(8,1,2020,2,29)]
        db.executemany("INSERT INTO base.disc_group VALUES(?,?,?,?,?,?,?,?)",[(i,UUID(int=i).bytes,str(i),7,kind,y,m,d) for i,kind,y,m,d in groups])
        as_of=dt.date(2026,12,27)
        proof=prepare(db,as_of)
        self.assertEqual(proof["weeks"],54)
        week=dt.date(2026,12,28)
        found=list(rows(db,week))
        self.assertEqual([r["identity"]["id"] for r in found],[str(UUID(int=3)),str(UUID(int=2))])
        self.assertEqual([r["anniversary_years"] for r in found],[5,10])
        self.assertEqual(independent_counts(db,as_of)[route(week)],2)
        self.assertEqual(sum(independent_counts(db,as_of).values()),proof["rows"])
        self.assertEqual(len(window_weeks(as_of)),54)
        db.close()
if __name__=="__main__":unittest.main()
