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
            with tempfile.TemporaryDirectory(dir=root) as folder:
                folder = Path(folder)
                archive = folder/"input.zip"
                with archive.open("wb") as out:
                    subprocess.run(["gh","api",f"{api}/artifacts/{a['id']}/zip"],stdout=out,check=True)
                if "sha256:"+checksum(archive) != a["digest"]:
                    raise ValueError("Checkpoint digest mismatch")
                with ZipFile(archive) as z:
                    if name == STATE:
                        state = json.loads(z.read("catalog-state.json"))
                        if state["schema"] != 1 or state["publish"] is not False or not state["batches"]:
                            raise ValueError("Invalid previous state")
                        print("RESTORED",run["id"],len(state["batches"]))
                        return state
                    if not REPORT_FILES.issubset(z.namelist()):
                        continue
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
    # Initialization is permitted only with no earlier successful state-producing run.
    from urllib.parse import quote
    prior = get(f"{api}/workflows/aria-reverse-audit.yml/runs?branch={quote(branch,safe='')}&status=success&per_page=1")
    if prior["workflow_runs"]:
        raise ValueError("Previous run found without a restorable checkpoint")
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
        save(out,"catalog-state.json",state)
        counts = materialize(state,out/"catalog.sqlite")
        save(out,"summary.json",dict(stats=stats,counts=counts,generation=state["generation"],
             digest=checksum(out/"catalog.sqlite"),publish=False))
        print("CATALOG_UPDATE",stats,counts)
    else:
        raise ValueError("Unknown checkpoint operation")
