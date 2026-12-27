"""Offline release-selection control. Input is the frozen sequence-3 research sample."""
from datetime import date, timedelta
from collections import Counter, defaultdict
import json
from pathlib import Path
import sys
from uuid import UUID
import unicodedata

def key(row):
    identity = row["identity"]
    assert identity["namespace"] == "musicbrainz_release_group"
    return str(UUID(identity["id"]))

def recent(row, day):
    try:
        stamp = date(*(row["first_"+field] for field in ("year","month","day")))
    except (TypeError, ValueError, KeyError):
        return False
    return day - timedelta(days=180) <= stamp <= day

def norm(value):
    return " ".join(unicodedata.normalize("NFKC", value or "").casefold().split())

def visible(rows, day, distinct_credit=False):
    unique = {}
    for row in rows:
        if recent(row, day):
            unique.setdefault(key(row), row)
    if not distinct_credit:
        return list(unique.values())
    # A temporary presentation deferral never merges or removes a release.
    main, later, seen = [], [], set()
    for row in unique.values():
        fingerprint = (norm(row["credit"]), norm(row["title"]), row["first_year"],
                       row["first_month"], row["first_day"])
        (later if all(fingerprint) and fingerprint in seen else main).append(row)
        seen.add(fingerprint)
    return main + later

def tied(rows):
    # Reorder only a contiguous run sharing the same complete date.
    from itertools import groupby
    def stamp(row):
        return tuple(row['first_'+k] for k in ('year','month','day'))
    output = []
    for _, group in groupby(rows, stamp):
        seen, tail = set(), []
        for row in group:
            credit = norm(row.get("credit"))
            (tail if credit and credit in seen else output).append(row)
            seen.add(credit)
        output.extend(tail)
    assert list(map(stamp,output)) == list(map(stamp,rows))
    assert Counter(map(key,output)) == Counter(map(key,rows))
    return output

def measure(data):
    assert data["sequence"] == 3 and data["scope"] == "editorial_preview_study_not_production"
    day = date.fromisoformat(data["as_of"])
    assert day == date(2026,12,27)
    genres = data["sections"]
    assert set(genres) == {"k-pop","progressive metal","technical death metal","rock","v-pop","t-pop"}
    all_ids, total = Counter(), Counter()
    for genre, block in genres.items():
        before = [row for kind in ("albums","singles_eps","other_releases")
                  for row in block["sections"][kind]["first20"]]
        after = block["proposed_preview"]["launches"]
        legacy = {key(row) for row in visible(before,day)}
        rows = visible(after,day)
        ids = {key(row) for row in rows}
        assert 0 < len(ids) == len(after) <= 20
        all_ids.update(ids)
        alternate = visible(after,day,True)
        assert ids == {key(row) for row in alternate}
        def credits(items):
            return len({norm(r["credit"]) for r in items if norm(r.get("credit"))})
        seen = defaultdict(set)
        for row in rows:
            if row.get("credit") and row.get("title"):
                seen[norm(row["title"]),norm(row["credit"]),row["first_year"],
                     row["first_month"],row["first_day"]].add(key(row))
        summary = dict(old=len(legacy), current=len(ids), shared=len(legacy & ids),
                       added=len(ids-legacy), displaced=len(legacy-ids), credits=credits(rows),
                       possible_pairs=sum(len(v)*(len(v)-1)//2 for v in seen.values()),
                       first5=credits(rows[:5]), deferred5=credits(alternate[:5]), tied5=credits(tied(rows)[:5]), moves=sum(key(a)!=key(b) for a,b in zip(rows,tied(rows))))
        total.update(summary)
        print("ARIA_REPLAY",genre.replace(" ","_"),json.dumps(summary,sort_keys=True))
    print("ARIA_REPLAY total",json.dumps(dict(total,global_distinct=len(all_ids),
          cross_genre_ids=sum(n>1 for n in all_ids.values())),sort_keys=True))

def controls():
    day = date(2026,12,27)
    def sample(index, delta=0):
        d = day + timedelta(days=delta)
        return dict(identity=dict(namespace="musicbrainz_release_group",id=str(UUID(int=index))),
                    title="Same",credit="Artist",first_year=d.year,first_month=d.month,first_day=d.day)
    a,b,c = sample(1),sample(2),sample(3,-180)
    assert visible([a,a,b,c,sample(4,-181),sample(5,1),dict(a,first_day=None)], day) == [a,b,c]
    assert visible([a,a,b,c],day,True) == [a,c,b]
    d = dict(sample(4), credit="Another")
    assert tied([a,b,d,c]) == [a,d,b,c]
    assert tied([a,b,c]) == [a,b,c]
    assert visible([],day) == []
    assert not recent(dict(a,first_month=2,first_day=31),day)
    assert not recent(dict(a,first_month=None),day)

if __name__ == "__main__":
    controls()
    measure(json.loads(Path(sys.argv[1]).read_text()))
