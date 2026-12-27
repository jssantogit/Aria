"""Generate an isolated sample with real compact hints from a pinned snapshot."""
from pathlib import Path
import json, os, tempfile, gzip
from uuid import UUID
from aria_index_static_projection import selected, NEEDED
from aria_source_index import read
from aria_index_editorial_revision import attach_artwork_hints, annotate_artwork_hints

root = Path("index-ref/scripts")
tmp = Path(os.environ["RUNNER_TEMP"])
data = read(tmp/"sample/aria-editorial-study.json")
assert data["as_of"] == "2026-12-27" and data["sequence"] == 3
NEEDED["preview"] = ("base",)
def encode(v):
    return json.dumps(v,ensure_ascii=False,sort_keys=True,separators=(",",":")).encode()

with tempfile.TemporaryDirectory(dir=tmp) as d:
    stage=Path(d)
    db,m,proof=selected(stage,"preview",read(root/"aria_index_full_package_pins.json"),read(root/"aria_index_restore_proof_pins.json"))
    assert (data["generation"],data["full_proof_sha256"]) == (m["generation"],proof)
    attach_artwork_hints(db,m,proof,stage,read(root/"aria_index_editorial_format_pins.json")["artwork_hints"])
    stats={}
    for tag,section in data["sections"].items():
        rows=section["proposed_preview"]["launches"]
        enriched=list(annotate_artwork_hints(db,rows,stats))
        assert [r["identity"] for r in enriched]==[r["identity"] for r in rows]
        group_ids=[]
        for row in rows:
            assert row["identity"]["namespace"]=="musicbrainz_release_group"
            group_ids.append(db.execute("SELECT id FROM base.disc_group WHERE mbid=?",(UUID(row["identity"]["id"]).bytes,)).fetchone()[0])
        section["sample_groups"]=group_ids
        section["proposed_preview"]["launches"]=enriched
        print("ARIA_SIZE",tag.replace(" ","_"),len(rows),sum("artwork_identity_hint" in r for r in enriched),len(encode(rows)),len(encode(enriched)),len(gzip.compress(encode(rows),mtime=0)),len(gzip.compress(encode(enriched),mtime=0)))
    db.close()
    assert stats["examined"]==103 and stats["hinted"]>0
    print("ARIA_HINTS",stats)
    (tmp/"paired.json").write_bytes(encode(data))
