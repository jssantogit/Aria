"""Compare native GTIN-bearing album positions with all signed-plan groups and route membership."""
from pathlib import Path
import os, tempfile, collections, json, time, subprocess
from aria_index_static_projection import selected, NEEDED
from aria_source_index import read
from aria_index_editorial_revision import membership_sql
from aria_index_genre_supplement_revision import attach_induction,attach_supplement,prepare
from aria_index_query_bank import routes

def artifact(run,name,target):
    for _ in range(120):
        result=subprocess.check_output(["gh","api","repos/jssantogit/Aria/actions/runs/"+run,"--jq",'.conclusion // "pending"'],text=True).strip()
        if result=="success":
            subprocess.run(["gh","run","download",run,"--repo","jssantogit/Aria","--name",name,"--dir",str(target)],check=True)
            return
        if result!="pending":
            raise RuntimeError("upstream did not pass: "+result)
        time.sleep(15)
    raise TimeoutError("upstream pending")

def classify(groups, membership, preview):
    if not groups: return "unresolved"
    if len(groups)>1: return "ambiguous"
    group=next(iter(groups))
    if group in preview:return "preview"
    return "beyond" if group in membership else "outside"

assert [classify(s,{1,2},{1}) for s in [set(),{1,2},{1},{2},{3}]] == ["unresolved","ambiguous","preview","beyond","outside"]
root=Path("index-ref/scripts")
NEEDED["pilot"]=("plan","bank")
with tempfile.TemporaryDirectory(dir=os.environ["RUNNER_TEMP"]) as d:
    stage=Path(d)
    db,m,proof=selected(stage,"pilot",read(root/"aria_index_full_package_pins.json"),read(root/"aria_index_restore_proof_pins.json"))
    attach_induction(db,m,proof,stage)
    attach_supplement(db,m,proof,stage,read(root/"aria_index_genre_supplement_pins.json"))
    prepare(db)
    labels={r["title"].casefold():r["id"] for r in routes(db)}
    artifact(os.environ["PREP"],"aria-paired-sample",stage/"fixture")
    data=read(stage/"fixture/paired.json")
    assert (data["generation"],data["full_proof_sha256"])==(m["generation"],proof)
    membership={}
    previews={}
    for genre,sec in data["sections"].items():
        sql="SELECT entity FROM ("+membership_sql()+") WHERE route=?"
        groups={r[0] for r in db.execute(sql,(labels[genre],))}
        expected=sum(sec["sections"][kind]["total"] for kind in ["albums","singles_eps","other_releases"])
        assert len(groups)==expected,(genre,len(groups),expected)
        membership[genre]=groups
        previews[genre]=set(sec["sample_groups"])
        assert previews[genre]<=groups
        print("ARIA_SCOPE",genre.replace(" ","_"),len(groups),len(previews[genre]),flush=True)
    artifact(os.environ["ARM"],"aria-pilot-external",stage/"external")
    batches=collections.defaultdict(list)
    for line in (stage/"external/external.tsv").read_text().splitlines():
        genre,market,code=line.split("\t")
        assert market in {"br","us"} and genre in membership and len(code)==14 and code.isascii() and code.isdigit()
        batches[genre,market].append(code)
    codes=sorted(set(c for batch in batches.values() for c in batch))
    assert 0<len(codes)<=500
    controls={}
    for genre, sec in data["sections"].items():
        for group, row in zip(sec["sample_groups"],sec["proposed_preview"]["launches"],strict=True):
            for e in row.get("artwork_identity_hint",{}).get("editions",[]):
                code=e["gtin"]
                assert len(code)==14 and code.isdigit() and group in membership[genre]
                assert controls.setdefault(code,group)==group
    assert len(controls)>50
    matches=collections.defaultdict(set)
    editions=collections.Counter()
    targets=sorted(set(codes)|set(controls))
    binds=",".join("?"*len(targets))
    for code,group,count in db.execute("SELECT gtin,release_group,count(*) FROM plan.ams_source_edition WHERE gtin IN ("+binds+") GROUP BY gtin,release_group",targets):
        matches[code].add(group)
        editions[code]+=count
    counts=dict(db.execute("SELECT gtin,release_groups FROM plan.ams_source_gtin_status WHERE gtin IN ("+binds+")",targets))
    assert all(counts.get(c,0)==len(matches[c]) for c in targets)
    assert all(matches[c]=={group} for c,group in controls.items())
    print("ARIA_CONTROL",len(controls),"verified_codes",len(set(controls.values())),"distinct_groups")
    for (genre,market),batch in sorted(batches.items()):
        obs=collections.Counter(classify(matches[c],membership[genre],previews[genre]) for c in batch)
        assert sum(obs.values())==len(batch)
        unique_groups={next(iter(matches[c])) for c in batch if len(matches[c])==1}
        print("ARIA_MATCH",genre.replace(" ","_"),market,"rows",len(batch),"codes",len(set(batch)),"uniqueGroups",len(unique_groups),"multipleEditions",sum(editions[c]>1 and len(matches[c])==1 for c in batch),json.dumps(obs,sort_keys=True))
    print("ARIA_TOTAL codes",len(codes),"unresolved",sum(not matches[c] for c in codes),"ambiguous",sum(len(matches[c])>1 for c in codes),"uniqueGroupCodes",sum(len(matches[c])==1 for c in codes))
    db.close()
