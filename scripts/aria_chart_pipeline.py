"""One batch, one index restore. Each collection consumes the preceding result."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
from zipfile import ZipFile
import shutil

from aria_chart_enrichment import Enrichment, Localized, agrees
from aria_chart_queue import chart_index, queue, validate


def checksum(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def get(path):
    return json.loads(subprocess.check_output(["gh", "api", path]))


def trusted(artifact, run, repo):
    ref = artifact["workflow_run"]
    return (not artifact["expired"] and artifact["name"] == "aria-reference-link-candidate-inventory"
            and run["path"] == ".github/workflows/aria-reference-link-inventory.yml"
            and run["event"] == "push" and run["conclusion"] == "success"
            and run["head_branch"] in {"main", "feat/aria-composed-engine-20261227"}
            and run["id"] == ref["id"] and run["head_sha"] == ref["head_sha"]
            and run["repository"]["full_name"] == repo
            and ref["head_repository_id"] == ref["repository_id"] == run["repository"]["id"])


def inventory(root):
    repo = os.environ["GITHUB_REPOSITORY"]
    api = f"repos/{repo}/actions"
    choices = get(api+"/artifacts?name=aria-reference-link-candidate-inventory&per_page=100")["artifacts"]
    for a in sorted(choices, key=lambda a:a["created_at"], reverse=True):
        if a["expired"] or not a.get("workflow_run"):
            continue
        run = get(api+"/runs/"+str(a["workflow_run"]["id"]))
        if trusted(a, run, repo):
            break
    else:
        raise ValueError("No verified reference inventory available")
    archive = root/"inventory.zip"
    with archive.open("wb") as out:
        subprocess.run(["gh", "api", api+"/artifacts/"+str(a["id"])+"/zip"], stdout=out, check=True)
    if "sha256:"+checksum(archive) != a["digest"]:
        raise ValueError("Inventory archive digest mismatch")
    db = root/"reference-links-candidate.sqlite"
    with ZipFile(archive) as z:
        meta = json.loads(z.read("summary.json"))
        if meta["schema"] != "aria-reference-url-candidates-v1" or meta["scope"] != "unsigned_link_inventory_not_live_confirmation_not_public_admission":
            raise ValueError("Wrong inventory contract")
        with z.open(db.name) as source, db.open("wb") as out:
            shutil.copyfileobj(source, out)
    archive.unlink()
    if checksum(db) != meta["database_sha256"]:
        raise ValueError("Inventory database digest mismatch")
    print("REFERENCE", a["id"], meta["snapshot"], flush=True)
    save(root, "reference.json", dict(run=run["id"], artifact=a["id"], sha=run["head_sha"],
                                      digest=a["digest"], snapshot=meta["snapshot"], database=meta["database_sha256"]))


def save(root, name, data):
    (root/name).write_text(json.dumps(data, sort_keys=True))


def collect(root, task, *files):
    for name in files:
        (root/name).unlink(missing_ok=True)
    env = {k:v for k,v in os.environ.items() if k not in {"GH_TOKEN","GITHUB_TOKEN","PYTHONPATH"}}
    print("COLLECT", task, flush=True)
    subprocess.run(["./gradlew","--no-daemon","--build-cache","-Pbitchord.bundleWear=false",
                    ":app:testDevDebugUnitTest","--tests","com.music.aria."+task], env=env, check=True)
    return [json.loads((root/name).read_bytes()) for name in files]


def edition_ids(chart, searches):
    index = chart_index(chart)
    targets = set()
    for row in searches:
        if row["provider"] != "spotify" or row["state"] != "ok":
            continue
        x = index[row["market"],row["ams"]]
        ids = {h["id"] for h in row["hits"] if h["id"] and agrees(x,h)}
        if len(ids)>1:
            targets.update(ids)
    return sorted(targets)


class Batch:
    def __init__(self):
        self.records = []

    def add(self, x, baseline, pool, owners, native):
        if not baseline["status"].startswith("verified_"):
            self.records.append((x,baseline,pool,owners,native))

    def resolve(self, links, searches, editions, localized=None):
        engine = Enrichment(searches,links,editions,localized)
        for record in self.records:
            engine.add(*record)
        return engine.report()


def run(root, chart, db, links, audit, generation, counts, collector=collect):
    batch = Batch()
    baseline = audit(db,links,chart,batch)
    digest = checksum(root/"charts.json")
    save(root,"reverse-report.json",dict(generation=generation,chart_digest=digest,counts=counts,rows=baseline))
    gaps = [r[0] for r in batch.records]
    print("PENDING",len(gaps),flush=True)
    searches, = collector(root,"AriaChartGapTest","gap-search.json") if gaps else ([],)
    validate(gaps,searches)
    ids = edition_ids(chart,searches)
    save(root,"edition-ids.json",ids)
    editions, = collector(root,"AriaEditionTest","editions.json") if ids else ([],)
    if any(r["id"] not in ids for r in editions):
        raise ValueError("Unexpected edition")
    print("EDITION_DETAILS",len(editions),len(ids),flush=True)
    previous = batch.resolve(links,searches,editions)
    pending = queue(chart,dict(rows=previous))
    save(root,"pending.json",pending)
    print("LOCALE_INPUT",len(pending),flush=True)
    labels, local = collector(root,"AriaLocaleTest","locales.json","local-search.json") if pending else ({"rows":[],"failed_batches":0},[])
    validate(pending,local)
    localized = Localized(chart,labels["rows"],local)
    variants = [v for group in localized.variants.values() for v in group]
    if variants:
        audit(db,links,variants,localized)
    rows = batch.resolve(links,searches,editions,localized)
    files = ["charts.json","reverse-report.json","gap-search.json","editions.json","pending.json","locales.json","local-search.json","reference.json"]
    for name, data in [("gap-search.json",searches),("editions.json",editions),("locales.json",labels),("local-search.json",local)]:
        save(root,name,data)
    hashes = {name:checksum(root/name) for name in files}
    save(root,"enrichment.json",dict(generation=generation,chart_digest=digest,inputs=hashes,
         search_digest=hashes["gap-search.json"],edition_digest=hashes["editions.json"],
         locale_digests=[hashes["locales.json"],hashes["local-search.json"]],publish=False,rows=rows))
    verified = len(baseline)-len(gaps)
    supported = sum(r["status"]=="supported_recording" for r in rows)
    print("COVERAGE",len(chart),verified,supported,"unconfirmed",sum(r["status"]=="unconfirmed" for r in rows))
    return baseline
