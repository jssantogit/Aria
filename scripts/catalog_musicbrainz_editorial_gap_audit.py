#!/usr/bin/env python3
"""Read-only exact aliases and community tag counts for the original 18 gaps.

Run against matching GPG-verified core/derived archives; verify SHA256 again.
No community tag is promoted to official identity. No entity IDs leave the audit.
"""
import argparse
from collections import defaultdict
from contextlib import ExitStack
import json
from pathlib import Path
import sys
from uuid import UUID

ROUTES = ("arabic pop", "p-pop", "chamber music", "uplifting trance",
          "progressive death metal", "raw black metal", "youth crew", "choral",
          "celtic folk", "space music", "drone ambient", "reggae fusion",
          "traditional gospel", "clube da esquina", "música caipira",
          "hokkien pop", "banda", "soleá")
# Candidate search labels are deliberately not a runtime crosswalk.
# Distinct scope and spelling are reported independently.
ALTERNATIVES = {
    "arabic pop": ("arab pop", "arabic pop music"),
    "p-pop": ("pinoy pop", "philippine pop", "opm"),
    "chamber music": ("chamber classical", "musique de chambre"),
    "uplifting trance": ("melodic trance", "epic trance", "euphoric trance"),
    "progressive death metal": ("prog death metal",),
    "raw black metal": ("raw black",),
    "youth crew": ("youth crew hardcore",),
    "choral": ("choral music", "choir music"),
    "celtic folk": ("celtic",),
    "space music": ("space ambient", "spacemusic"),
    "drone ambient": ("ambient drone", "drone"),
    "reggae fusion": ("reggae-fusion",),
    "traditional gospel": ("traditional black gospel",),
    "clube da esquina": (),
    "música caipira": ("musica caipira", "sertanejo raiz", "sertanejo de raiz"),
    "hokkien pop": ("taiwanese hokkien pop", "taiwanese pop", "tai-pop"),
    "banda": ("banda sinaloense",),
    "soleá": ("solea", "soleares"),
}
TAG_TABLES = {"recording_tag", "artist_tag", "release_group_tag", "release_tag"}

def summarize_core(archive, tables, copy_name, ident):
    names = {}
    ids = {}
    aliases = []
    wanted = set(ROUTES) | {label for values in ALTERNATIVES.values() for label in values}
    for table, stream in tables(archive, {"genre", "genre_alias"}):
        for line in stream:
            p = line.rstrip(b"\n").split(b"\t")
            if table == "genre":
                if len(p) != 6:
                    raise ValueError("unexpected genre schema")
                key = ident(p[0])
                gid = p[1].decode("ascii")
                name = copy_name(p[2])
                if key in ids or name.lower() in names or str(UUID(gid)) != gid or UUID(gid).int == 0:
                    raise ValueError("invalid official genre identity")
                ids[key] = (name, gid)
                names[name.lower()] = (name, gid)
            else:
                if len(p) != 16:
                    raise ValueError("unexpected genre alias schema")
                label = copy_name(p[2]).lower()
                if label in wanted:
                    if p[15] not in (b"t", b"f"):
                        raise ValueError("invalid alias ended flag")
                    aliases.append((label, ident(p[1]), p[6].decode("ascii"), p[15] == b"t"))
    if not names or len({v[1] for v in names.values()}) != len(names):
        raise ValueError("invalid taxonomy")
    result = defaultdict(list)
    for label, parent, alias_type, ended in aliases:
        if parent not in ids:
            raise ValueError("orphan genre alias")
        name, gid = ids[parent]
        result[label].append({"official_name": name, "mbid": gid,
                              "alias_type_id": alias_type, "ended": ended})
    return names, result

def summarize_tags(archive, tables, fields, copy_name, ident, spool, scratch):
    wanted = set(ROUTES) | {label for values in ALTERNATIVES.values() for label in values}
    labels = {}
    totals = defaultdict(lambda: defaultdict(lambda: {"positive": 0, "two_or_more": 0}))
    seen = False
    deferred = {}
    used = 0
    def consume(table, stream):
        for line in stream:
            p = line.rstrip(b"\n").split(b"\t")
            if len(p) != 4:
                raise ValueError("unexpected tag association schema: " + table)
            label = labels.get(ident(p[1]))
            if label is None:
                continue
            count = int(p[2])
            if count > 0:
                totals[label][table]["positive"] += 1
                totals[label][table]["two_or_more"] += int(count >= 2)
    with ExitStack() as stack:
        for table, stream in tables(archive, TAG_TABLES | {"tag"}):
            if table == "tag":
                for p in fields(stream, "tag"):
                    label = copy_name(p[1]) if b"\\" in p[1] else p[1].decode("utf-8")
                    if label not in wanted:
                        continue
                    key = ident(p[0])
                    if key in labels or label in labels.values():
                        raise ValueError("duplicate exact tag identity")
                    labels[key] = label
                seen = True
                for name, handle in deferred.items():
                    consume(name, handle)
                    handle.close()
                deferred.clear()
            elif seen:
                consume(table, stream)
            else:
                handle, used = spool(stack, stream, scratch, used, 4*1024**3)
                deferred[table] = handle
    return set(labels.values()), totals

def build_report(snapshot, official, aliases, found, totals):
    categories = []
    for route in ROUTES:
        candidates = []
        for label in (route, *ALTERNATIVES[route]):
            identity = official.get(label)
            candidates.append({
                "label": label,
                "official_name": identity[0] if identity else None,
                "official_mbid": identity[1] if identity else None,
                "official_aliases": sorted(aliases.get(label, []),
                                            key=lambda a:(a["official_name"],a["mbid"],a["alias_type_id"],a["ended"])),
                "community_tag_exists": label in found,
                "association_counts": {table:totals.get(label, {}).get(table, {"positive":0,"two_or_more":0})
                                       for table in sorted(TAG_TABLES)},
                "publication_status": "review_required",
            })
        categories.append({"route": route, "candidates": candidates})
    return {"scope":"editorial_gap_review_only", "snapshot":snapshot,
            "categories":categories, "shards_approved":0,
            "attribution":"MusicBrainz contributors",
            "report_license":"CC BY-NC-SA 3.0",
            "limitations":["exact string matching only; candidate labels are not equivalences",
                           "search hints and ended aliases are not identity approvals",
                           "association counts are not eligible recordings or distinct cross-entity counts",
                           "no playback or storefront evidence", "no community tag promoted to official genre"]}

def main():
    import tempfile
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("exporter","core","derived","checksums","output"):
        p.add_argument("--"+name,type=Path,required=True)
    p.add_argument("--snapshot",required=True)
    a=p.parse_args()
    if a.output.exists():
        raise ValueError("output must be new")
    sys.path.insert(0,str(a.exporter.resolve()/"scripts"))
    from catalog_musicbrainz_fast_workspace import verify_sources,epoch
    from catalog_recording_tag_global_eligibility import tables,fields,ident
    from catalog_recording_tag_taxonomy_capacity import copy_name
    from catalog_musicbrainz_single_pass import spool
    epoch(a.snapshot)
    verify_sources(a.core,a.derived,a.checksums)
    official,aliases=summarize_core(a.core,tables,copy_name,ident)
    with tempfile.TemporaryDirectory(prefix="aria-gap-audit-") as tmp:
        found,totals=summarize_tags(a.derived,tables,fields,copy_name,ident,spool,Path(tmp))
    result=build_report(a.snapshot,official,aliases,found,totals)
    with a.output.open("x",encoding="utf-8") as out:
        json.dump(result,out,ensure_ascii=False,indent=2,allow_nan=False)
        out.write("\n")
    for row in result["categories"]:
        print("MB_EDITORIAL_GAP "+json.dumps(row,ensure_ascii=False),flush=True)

if __name__=="__main__":
    main()
