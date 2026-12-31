"""Private Android search hints. No rankings, playback data, or public IDs."""
import json
import os
from pathlib import Path
import sqlite3
import sys
from tempfile import TemporaryDirectory

from aria_chart_ledger import materialize
from aria_chart_pipeline import checksum, save

DAY = 86400


def mature(times):
    return len(set(times)) >= 2 and max(times)-min(times) >= DAY


def export(state, path):
    if state["schema"] != 1 or state["publish"] is not False:
        raise ValueError("Wrong state contract")
    times = [b["time"] for b in state["batches"].values()]
    if not times:
        return dict(schema=1, observed=0, rows=[])
    with sqlite3.connect(path.resolve().as_uri()+"?mode=ro&immutable=1", uri=True) as db:
        rows = []
        for code, title, credit, duration, last in db.execute(
                "SELECT isrc,title,credit,duration_ms,last_seen FROM recording ORDER BY last_seen DESC,isrc"):
            if code in state["conflicts"]:
                raise ValueError("Quarantined recording in overlay")
            if last != max(times):
                continue
            refs = {}
            for provider, ident in db.execute(
                    "SELECT source,native_id FROM provider WHERE isrc=? ORDER BY source,native_id",(code,)):
                refs.setdefault(provider,[]).append(ident)
            if "ams" not in refs or len(refs)<2:
                raise ValueError("Missing independent evidence")
            rows.append(dict(code=code,title=title,credit=credit,ms=duration,refs=refs))
    print("ANDROID_HINTS",len(rows),"span_seconds",max(times)-min(times),
          "two_observations_24h",mature(times))
    return dict(schema=1, observed=max(times),rows=rows)


if __name__=="__main__":
    root=Path(os.environ["RUNNER_TEMP"])
    output=Path("app/src/devDebug/assets")
    output.mkdir(parents=True,exist_ok=True)
    with TemporaryDirectory(dir=root) as tmp:
        if sys.argv[1]=="previous":
            state=json.loads((root/"previous-catalog.json").read_bytes())
            db=Path(tmp)/"seed.sqlite"
            materialize(state,db)
        else:
            base=root/"catalog-checkpoint"
            state=json.loads((base/"catalog-state.json").read_bytes())
            db=base/"catalog.sqlite"
            if checksum(db)!=json.loads((base/"summary.json").read_bytes())["digest"]:
                raise ValueError("Catalog digest mismatch")
        save(output,"aria-track-hints.json",export(state,db))
