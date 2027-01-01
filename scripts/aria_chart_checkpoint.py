"""Restore the last successful branch checkpoint or seed from a verified report."""
import datetime
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from zipfile import ZipFile

from aria_chart_pipeline import get, checksum, save
from aria_chart_ledger import empty, apply, materialize, read_batch

STATE = "aria-catalog-state"
REPORT = "aria-reverse-report"
REPORT_FILES = {"charts.json","reverse-report.json","gap-search.json","editions.json",
                "pending.json","locales.json","local-search.json","reference.json","enrichment.json"}


def allowed(run, repo, branch):
    return (run["conclusion"] == "success" and run["head_branch"] == branch
            and run["event"] in {"push","schedule","workflow_dispatch"}
            and run["path"] == ".github/workflows/aria-reverse-audit.yml"
            and run["repository"]["full_name"] == repo
            and run["repository"]["id"] == run["head_repository"]["id"])


# The final successful checkpoint of PR #254. Never follow a moving branch.
SEED_RUN = 52970700136
SEED_ARTIFACT = 18335255149
SEED_DIGEST = "sha256:586100d3970250d63070fc28d1d99a6cc393de213274a13817dfcd78296cbb38"


def bootstrap(api, repo, root):
    run = get(f"{api}/runs/{SEED_RUN}")
    a = get(f"{api}/artifacts/{SEED_ARTIFACT}")
    ref = a.get("workflow_run") or {}
    if (repo != "jssantogit/Aria" or not allowed(run, repo, "feat/aria-genre-collections-20261229")
            or run["id"] != SEED_RUN or ref.get("id") != SEED_RUN
            or run["head_sha"] != "09d8bb8f17e59ddef46079e79c9a1c21ad7bf4a3"
            or ref.get("head_sha") != run["head_sha"] or a["id"] != SEED_ARTIFACT
            or a["name"] != STATE or a["expired"] or a["digest"] != SEED_DIGEST):
        raise ValueError("Untrusted or expired PR #254 checkpoint")
    return read_artifact(root, api, a, run, seed=True)


def read_artifact(root, api, a, run, seed=False):
    with tempfile.TemporaryDirectory(dir=root) as folder:
        folder = Path(folder)
        archive = folder/"input.zip"
        with archive.open("wb") as out:
            subprocess.run(["gh","api",f"{api}/artifacts/{a['id']}/zip"],stdout=out,check=True)
        if "sha256:"+checksum(archive) != a["digest"]:
            raise ValueError("Checkpoint digest mismatch")
        with ZipFile(archive) as z:
            if a["name"] == STATE:
                state = json.loads(z.read("catalog-state.json"))
                if state["schema"] != 1 or state["publish"] is not False or not state["batches"]:
                    raise ValueError("Invalid previous state")
                if seed and str(run["id"]) not in state["batches"]:
                    raise ValueError("Missing seed batch")
                print("RESTORED",run["id"],len(state["batches"]))
                return state
            if not REPORT_FILES.issubset(z.namelist()):
                return None
            for filename in REPORT_FILES:
                (folder/filename).write_bytes(z.read(filename))
        state = empty()
        report, base = read_batch(folder)
        stamp = int(datetime.datetime.fromisoformat(a["created_at"]).timestamp())
        batch = str(run["id"])
        print("BOOTSTRAP",batch,apply(state,report,base,batch,stamp))
        if apply(state,report,base,batch,stamp) != {"replay":1}:
            raise ValueError("Replay was not idempotent")
        print("SEED_INDEX",materialize(state,folder/"seed.sqlite"))
        return state


def restore(root):
    repo = os.environ["GITHUB_REPOSITORY"]
    branch = os.environ["GITHUB_REF_NAME"]
    api = f"repos/{repo}/actions"
    for name in (STATE,REPORT):
        items = get(f"{api}/artifacts?name={name}&per_page=100")["artifacts"]
        for a in sorted(items,key=lambda v:v["created_at"],reverse=True):
            ref = a.get("workflow_run") or {}
            if a["name"] != name or ref.get("head_branch") != branch:
                continue
            run = get(f"{api}/runs/{ref['id']}")
            if not allowed(run,repo,branch) or run["head_sha"] != ref["head_sha"]:
                continue
            if a["expired"]:
                raise ValueError("Checkpoint expired; restore history before continuing")
            state = read_artifact(root, api, a, run)
            if state is not None:
                return state
    # Initialization is permitted only with no earlier successful state-producing run.
    from urllib.parse import quote
    prior = get(f"{api}/workflows/aria-reverse-audit.yml/runs?branch={quote(branch,safe='')}&status=success&per_page=1")
    if prior["workflow_runs"]:
        raise ValueError("Previous run found without a restorable checkpoint")
    if branch in {"main", "fix/aria-chart-history-20261231"}:
        return bootstrap(api, repo, root)
    return empty()


if __name__ == "__main__":
    root = Path(os.environ["RUNNER_TEMP"])
    if sys.argv[1] == "restore":
        save(root,"previous-catalog.json",restore(root))
    elif sys.argv[1] == "apply":
        state = json.loads((root/"previous-catalog.json").read_bytes())
        report, base = read_batch(root)
        stamp = int((root/"charts.json").stat().st_mtime)
        stats = apply(state,report,base,os.environ["GITHUB_RUN_ID"],stamp)
        out = root/"catalog-checkpoint"
        out.mkdir()
        from aria_chart_positions import record
        positions = record(state, os.environ["GITHUB_RUN_ID"], json.loads((root/"charts.json").read_bytes()))
        save(out,"country-movement.json",positions)
        for market, result in positions.items():
            print("AMS_MOVEMENT", market, {k:v for k,v in result.items() if k != "changes"})
        save(out,"catalog-state.json",state)
        counts = materialize(state,out/"catalog.sqlite")
        save(out,"summary.json",dict(stats=stats,counts=counts,generation=state["generation"],
             digest=checksum(out/"catalog.sqlite"),publish=False))
        times = [b["time"] for b in state["batches"].values()]
        span = max(times) - min(times)
        print("COLLECTION_HISTORY", len(times), "span_seconds", span, "at_least_24h", span >= 86400)
        print("CATALOG_UPDATE",stats,counts)
    else:
        raise ValueError("Unknown checkpoint operation")
