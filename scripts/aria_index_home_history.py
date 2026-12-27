"""Exact original album anniversaries for Home, over future local calendar weeks.
No provider/media calls; no guessed dates, edition dates or popularity ranking."""
import datetime as dt
from uuid import UUID
from collections import Counter
from aria_source_index import require

POLICY="home_original_album_anniversary_v1"
WEEKS=54
def week_window(as_of):
    first=as_of-dt.timedelta(days=as_of.weekday())
    last=first+dt.timedelta(weeks=WEEKS)
    return first,last
def route(week):return "home/anniversary/"+week.isoformat()
def window_weeks(as_of):
    start,end=week_window(as_of)
    return [start+dt.timedelta(weeks=i) for i in range(WEEKS)]
def independent_counts(db,as_of):
    first,last=week_window(as_of)
    counts=Counter({route(w):0 for w in window_weeks(as_of)})
    # An independent SQL calendar conversion validates both source date and
    # anniversary date by normalized text equality; February 29 is never
    # silently moved into March when the anniversary year isn't a leap year.
    for year in range(first.year,(last-dt.timedelta(days=1)).year+1):
        q="""WITH original AS (
            SELECT g.id,g.first_year y,
                printf('%04d-%02d-%02d',g.first_year,g.first_month,g.first_day) original,
                printf('%04d-%02d-%02d',?,g.first_month,g.first_day) anniversary
            FROM base.disc_group g JOIN base.disc_group_type t ON t.id=g.primary_type
            JOIN base.disc_credit c ON c.id=g.credit_id
            WHERE lower(t.name)='album' AND g.first_year BETWEEN 1 AND ?-5
              AND (?-g.first_year)%5=0 AND g.first_month BETWEEN 1 AND 12
              AND g.first_day BETWEEN 1 AND 31 AND length(g.title)>0 AND length(c.name)>0),
          valid AS (SELECT date(anniversary,'-'||((cast(strftime('%w',anniversary) AS INTEGER)+6)%7)||' days') week
            FROM original WHERE date(original,'+0 days')=original AND date(anniversary,'+0 days')=anniversary)
          SELECT week,count(*) FROM valid WHERE week>=? AND week<? GROUP BY week"""
        for week,n in db.execute(q,(year,year,year,first.isoformat(),last.isoformat())):
            counts["home/anniversary/"+week]+=n
    return dict(counts)
def prepare(db,as_of):
    first,last=week_window(as_of)
    prior=db.execute("PRAGMA query_only").fetchone()[0]
    db.execute("PRAGMA query_only=OFF")
    try:
        db.executescript("""CREATE TEMP TABLE home_anniversary(week TEXT NOT NULL, group_id INTEGER NOT NULL,
              anniversary TEXT NOT NULL, age INTEGER NOT NULL,PRIMARY KEY(week,group_id)) WITHOUT ROWID;""")
        for year in range(first.year,(last-dt.timedelta(days=1)).year+1):
            src=db.execute("""SELECT g.id,g.first_year,g.first_month,g.first_day FROM base.disc_group g
                JOIN base.disc_group_type t ON t.id=g.primary_type JOIN base.disc_credit c ON c.id=g.credit_id
                WHERE lower(t.name)='album' AND g.first_year BETWEEN 1 AND ?-5 AND (?-g.first_year)%5=0
                AND g.first_month BETWEEN 1 AND 12 AND g.first_day BETWEEN 1 AND 31 AND length(g.title)>0 AND length(c.name)>0""",(year,year))
            def rows():
                for gid,y,m,d in src:
                    try: dt.date(y,m,d); anniversary=dt.date(year,m,d)
                    except (ValueError,TypeError):continue
                    week=anniversary-dt.timedelta(days=anniversary.weekday())
                    if first<=week<last:yield week.isoformat(),gid,anniversary.isoformat(),year-y
            db.executemany("INSERT INTO home_anniversary VALUES(?,?,?,?)",rows())
        db.commit()
        actual=Counter({route(w):0 for w in window_weeks(as_of)})
        actual.update({"home/anniversary/"+w:n for w,n in db.execute("SELECT week,count(*) FROM home_anniversary GROUP BY week")})
        require(dict(actual)==independent_counts(db,as_of),"independent home anniversary counts")
        return dict(policy=POLICY,first_week=first.isoformat(),end_exclusive=last.isoformat(),weeks=WEEKS,rows=sum(actual.values()))
    finally:db.execute("PRAGMA query_only="+("ON" if prior else "OFF"))
def rows(db,week):
    # Diversity only among the same anniversary date. No implicit chart rank.
    sql="""WITH entries AS (
        SELECT g.mbid,g.title,c.name credit,g.first_year,g.first_month,g.first_day,a.anniversary,a.age,
            row_number() OVER(PARTITION BY a.anniversary,g.credit_id ORDER BY a.age DESC,g.mbid) credit_round
        FROM home_anniversary a JOIN base.disc_group g ON g.id=a.group_id JOIN base.disc_credit c ON c.id=g.credit_id
        WHERE a.week=?)
        SELECT mbid,title,credit,first_year,first_month,first_day,anniversary,age FROM entries
        ORDER BY anniversary,(credit_round-1)/2,age DESC,mbid"""
    for mbid,title,credit,y,m,d,ann,age in db.execute(sql,(week.isoformat(),)):
        yield dict(identity=dict(namespace="musicbrainz_release_group",id=str(UUID(bytes=mbid))),
            title=title,credit=credit,primary_type="Album",first_year=y,first_month=m,first_day=d,
            anniversary_date=ann,anniversary_years=age,evidence="exact_original_album_anniversary")
