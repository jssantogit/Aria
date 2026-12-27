#!/usr/bin/env python3
"""Independent editorial ordering for the signed Aria projection.

Admission stays with the verified genre bank. Rank is an evidence-based
presentation policy, not a popularity claim. A bounded diverse landing is
followed by every remaining eligible identity in deterministic order.
The on-disk sorter is per route, so no genre or full discography is capped.
"""
import collections,datetime as dt,json,sqlite3,tempfile,unicodedata
from pathlib import Path
from aria_source_index import require
from aria_index_editorial_study import strength,exact_date

VISIBLE=20
HEADROOM=2000
EDITORIAL_ORDER=("launches","artists","albums","singles_eps","essentials","playlists","tracks","discover","compilations","live","remixes","reissues","subgenres")
SPECIAL={"compilation":"compilations","live":"live","remix":"remixes"}
def norm(s):
    return " ".join(unicodedata.normalize("NFKC",str(s or "")).casefold().split())
def identity(row):
    raw=row["identity"]
    require(isinstance(raw.get("namespace"),str) and isinstance(raw.get("id"),str),"typed catalog identity")
    return raw["namespace"]+":"+raw["id"]
def credit(row):return norm(row.get("credit")) or identity(row)
def rank(row):
    n=lambda k:max(0,int(row.get(k) or 0))
    return (strength(row),n("direct_votes"),n("agreement_bp"),n("inference_support"),n("prior_confirmed"),norm(row.get("title")),identity(row))
def is_launch(row,as_of,days=180):
    d=exact_date(row)
    return d is not None and as_of-dt.timedelta(days=days)<=d<=as_of
def release_shelves(primary,secondary):
    """Positive secondary type evidence outranks a broad primary Album label.
    Unknowns remain accessible through the legacy complete catalog, not
    silently relabelled as an album. Multi-typed special releases may
    inhabit each genuinely supported section."""
    labels={norm(x) for x in secondary}
    special={SPECIAL[x] for x in labels if x in SPECIAL}
    if special:return tuple(sorted(special))
    if norm(primary)=="album":return ("albums",)
    if norm(primary) in {"single","ep"}:return ("singles_eps",)
    return ()
def preview_order(head,limit=VISIBLE):
    # Keep every exact identity. Only diversify presentation, do not conflate
    # distinct release groups simply because normalized titles match.
    used=collections.Counter();chosen=[];rest=[]
    for row in head:
        k=credit(row)
        if len(chosen)<limit and used[k]<2:
            chosen.append(row);used[k]+=1
        else:rest.append(row)
    return chosen+rest
def ordered_rows(rows,work,launch=False,as_of=None):
    """External stable ranking: no unbounded list, no omission of the tail."""
    if launch:require(isinstance(as_of,dt.date),"launch as-of")
    work=Path(work);work.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=work) as tmp,sqlite3.connect(Path(tmp)/"rank.sqlite") as db:
        db.executescript("""
          PRAGMA journal_mode=OFF;PRAGMA synchronous=OFF;PRAGMA temp_store=FILE;
          CREATE TABLE item(id TEXT PRIMARY KEY,release_day INTEGER NOT NULL,
          tier INTEGER NOT NULL,votes INTEGER NOT NULL,agreement INTEGER NOT NULL,
          support INTEGER NOT NULL,confirmed INTEGER NOT NULL,title TEXT NOT NULL,payload TEXT NOT NULL) WITHOUT ROWID;
        """)
        n=0
        def entries():
            nonlocal n
            for row in rows:
                if launch and not is_launch(row,as_of):continue
                tier,votes,agreement,support,confirmed,title,id=rank(row)
                day=exact_date(row).toordinal() if launch else 0
                n+=1
                yield id,day,tier,votes,agreement,support,confirmed,title,json.dumps(row,ensure_ascii=False,separators=(",",":"))
        # A duplicate identity in the union is a pipeline error: not a silent count change.
        db.executemany("INSERT INTO item VALUES(?,?,?,?,?,?,?,?,?)",entries())
        db.commit()
        sort="SELECT payload FROM item ORDER BY release_day DESC,tier DESC,votes DESC,agreement DESC,support DESC,confirmed DESC,title DESC,id DESC"
        cursor=db.execute(sort)
        head=[json.loads(x[0]) for x in cursor.fetchmany(HEADROOM)]
        # Launches must remain in chronological order; credit balancing is
        # for evidence-led shelves, not an excuse to surface older dates first.
        for row in head if launch else preview_order(head):
            yield row
        yielded=len(head)
        for raw, in cursor:
            yielded+=1;yield json.loads(raw)
        require(yielded==n,"editorial order lost identities")
