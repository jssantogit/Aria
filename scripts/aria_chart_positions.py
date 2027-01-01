"""Private AMS most-played song history. Legacy ID-sorted files have no ranks."""
from collections import Counter
from aria_recording_identity import duration_matches, isrc

DAY = 86400
MARKETS = ("br", "jp", "kr", "us")


def snapshot(rows):
    if len(rows) != 400:
        raise ValueError("Expected four complete Top 100 charts")
    result = {}
    for market in MARKETS:
        group = [r for r in rows if r["market"] == market]
        stamps = {r["observed_at"] for r in group}
        ranks = [r["position"] for r in group]
        if (len(group) != 100 or len({r["id"] for r in group}) != 100
                or any(type(n) is not int for n in ranks)
                or sorted(ranks) != list(range(1, 101))
                or len(stamps) != 1 or any(type(t) is not int or t <= 0 for t in stamps)):
            raise ValueError("Invalid AMS chart for " + market)
        result[market] = dict(time=stamps.pop(), songs={
            r["id"]: dict(rank=r["position"], code=isrc(r["isrc"]), title=r["title"],
                          credit=r["credit"], duration=r["duration_ms"]) for r in group})
    return result


def movement(old, new):
    # Same storefront only. Never treat an entry as a rise from position 101.
    before, after = old["songs"], new["songs"]
    counts = [Counter(r["code"] for r in songs.values()) for songs in (before, after)]
    left = {r["code"]: k for k, r in before.items() if k not in after}
    changes = {}
    aliases = conflicts = 0
    for k, row in after.items():
        code = row["code"]
        if k in before:
            prior = before[k]
            if prior["code"] != code:
                conflicts += 1
                continue
        elif code and code in left and all(c[code] == 1 for c in counts):
            prior = before[left[code]]
            if not (row["title"] and row["credit"] and row["title"] == prior["title"]
                    and row["credit"] == prior["credit"]
                    and duration_matches(row["duration"], prior["duration"])):
                continue
            aliases += 1
        else:
            continue
        changes[k] = prior["rank"] - row["rank"]
    return dict(seconds=new["time"] - old["time"], comparable=len(changes),
                aliases=aliases, conflicts=conflicts, unmatched=len(after)-len(changes),
                rising=sum(d > 0 for d in changes.values()),
                falling=sum(d < 0 for d in changes.values()),
                stable=sum(d == 0 for d in changes.values()), changes=changes)


def record(state, batch, rows):
    current = snapshot(rows)
    history = state.setdefault("ams_most_played_v1", {})
    if batch in history and history[batch] != current:
        raise ValueError("Changed chart for existing batch")
    report = {}
    for market, new in current.items():
        choices = [(item[market]["time"], key) for key, item in history.items()
                   if DAY <= new["time"] - item[market]["time"] <= 14 * DAY]
        if choices:
            _, key = max(choices)
            report[market] = dict(previous=key, **movement(history[key][market], new))
        else:
            report[market] = dict(status="awaiting_ranked_baseline")
    history[batch] = current
    for key in list(history):
        if all(current[m]["time"] - history[key][m]["time"] > 14 * DAY for m in MARKETS):
            del history[key]
    return report
