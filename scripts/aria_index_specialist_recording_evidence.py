#!/usr/bin/env python3
"""Specialist top-track sample: exact ISRC, MB artist, official group, genre evidence.
Uses public metadata only. Counts absence from a signed shard generation, never
automatic promotion or playback availability. No genre inherited from artist.
"""
import argparse
import json
import tempfile
import time
from collections import Counter, defaultdict
from pathlib import Path
from uuid import UUID

from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_catalog_matching import normalized_isrc, fold
from aria_index_specialist_index_overlap import shard_rows, require
from stage_musicbrainz_index_assets import stage, decode_manifest, read_bounded
from aria_index_specialist_metadata_pilot import mbid


def match_recording(track, artist, candidates):
    isrc = normalized_isrc(track.get("isrc"))
    if not isrc or not candidates:
        return None, "no_isrc_match"
    # Duplicate recordings with the same ISRC remain ambiguous.
    matched = {r["id"]:r for r in candidates if mbid(r.get("id")) and
               isrc in {normalized_isrc(x) for x in r.get("isrcs", [])}}
    if len(matched) != 1:
        return None, "ambiguous_isrc" if matched else "no_exact_isrc"
    rec = next(iter(matched.values()))
    credit = rec.get("artist-credit") or []
    if not credit or (credit[0].get("artist") or {}).get("id") != artist or rec.get("video") is not False:
        return None, "credit_or_video_conflict"
    if not fold(track.get("title")) or fold(track.get("title")) != fold(rec.get("title")):
        return None, "title_conflict"
    a,b = track.get("duration_ms"),rec.get("length")
    if not isinstance(a,int) or not isinstance(b,int) or min(a,b)<=0 or abs(a-b)>3000:
        return None, "duration_unconfirmed"
    return rec, "exact_isrc_credit_title_duration"


def positive(entity, kind):
    return {row["name"].strip().lower() for row in entity.get(kind,[]) if
            isinstance(row.get("name"),str) and int(row.get("count") or 0)>0}


def official_groups(rec):
    return sorted({r["release-group"]["id"] for r in rec.get("releases",[]) if
                   str(r.get("status")).lower()=="official" and
                   mbid((r.get("release-group") or {}).get("id"))})


def confirm_genres(rec, groups, known_tags):
    direct = positive(rec,"genres") & known_tags
    group_labels = set().union(*(positive(g,"genres") for g in groups)) if groups else set()
    negative = {row["name"].strip().lower() for g in groups for row in g.get("tags",[]) if
                isinstance(row.get("name"),str) and int(row.get("count") or 0)<0}
    return sorted((direct & group_labels)-negative), sorted(direct), sorted(group_labels & known_tags)


def lookup_isrc(client, isrc):
    # The identifier endpoint may reject expanded inc values. Resolve identity
    # first, then use the documented recording lookup contract.
    status, body, _ = client.get(f"isrc/{isrc}?fmt=json", retries=2)
    if body is None:
        return None, ("mb_no_isrc" if status == "http404" else
                      "mb_request_error" if status == "http400" else "mb_unavailable"), status
    ids = {r["id"] for r in body.get("recordings", []) if mbid(r.get("id"))}
    if len(ids) != 1:
        return None, "ambiguous_isrc" if ids else "no_isrc_match", status
    gid = next(iter(ids))
    status, record, _ = client.get(
        f"recording/{gid}?fmt=json&inc=artist-credits+releases+release-groups+url-rels+tags+genres+work-rels+isrcs", retries=2)
    if record is None or record.get("id") != gid:
        return None, "mb_request_error" if status == "http400" else "mb_recording_unavailable", status
    return record, "resolved", status


def analyze(bundle, seed_doc, track_doc, client, now):
    manifest = read_bounded(bundle/"manifest.bin",4_000_000)
    entries=decode_manifest(manifest,now,allow_aged=True)
    import struct, hashlib
    _,_,generation,snapshot,_=struct.unpack_from(">8sHqqH",manifest)
    indexed=defaultdict(set)
    known_tags={entry.tag for entry in entries}
    for i,e in enumerate(entries):
        for rec,_,_ in shard_rows(read_bounded(bundle/f"shard-{i}.bin",e.size),e,snapshot):
            indexed[str(rec)].add(e.tag)
    seeds = {row["mbid"]:row for row in seed_doc["artist_seeds"]}
    items = {row["mbid"]:row for row in track_doc["artists"]}
    require(len(seeds)==len(seed_doc["artist_seeds"])==len(items)==len(track_doc["artists"])==6
            and set(seeds)==set(items),"seed mismatch")
    rows=[]
    for artist,item in items.items():
        require(item["sources"]==seeds[artist]["sources"],"source mismatch")
        tracks=item["top_sample"]
        require(len(tracks)<=3 and len({t["id"] for t in tracks})==len(tracks),"track cap/duplicate")
        if item["status"]!="complete":
            rows.append({"artist":artist,"sources":item["sources"],"status":"artist_metadata_incomplete"}); continue
        for track in tracks:
            base={"artist":artist,"sources":item["sources"],"apple_id":track["id"]}
            isrc=normalized_isrc(track.get("isrc"))
            if not isrc:
                rows.append({**base,"status":"missing_isrc_or_track_metadata"}); continue
            record, lookup, http = lookup_isrc(client,isrc)
            if record is None:
                rows.append({**base,"status":lookup,"http":http}); continue
            rec, verdict=match_recording(track,artist,[record])
            if not rec:
                rows.append({**base,"status":verdict}); continue
            gid=rec["id"]
            groups=[]
            for group_id in official_groups(rec)[:2]:
                _,group,_=client.get(f"release-group/{group_id}?fmt=json&inc=genres+tags",retries=1)
                if group and group.get("id")==group_id and group.get("primary-type") in {"Album","EP","Single"}:
                    groups.append(group)
            routes,direct,group_routes=confirm_genres(rec,groups,known_tags)
            hits=indexed.get(gid,set())
            rows.append({**base,"recording_mbid":gid,"status":"exact_identity",
                         "official_groups_verified":len(groups),"direct_genres":direct,"release_group_genres":group_routes,
                         "joint_genres":routes,"indexed_genres":sorted(hits),"new_exact_genres":sorted(set(routes)-hits)})
    unique_recordings={r["recording_mbid"] for r in rows if r.get("recording_mbid")}
    joint={r["recording_mbid"] for r in rows if r.get("joint_genres")}
    wholly_new={r["recording_mbid"] for r in rows if r.get("joint_genres") and not r.get("indexed_genres")}
    new_pairs={(r["recording_mbid"],tag) for r in rows for tag in r.get("new_exact_genres",[])}
    report={"index_generation":generation,"snapshot":snapshot,"snapshot_age_days":round((now-snapshot)/86400,2),
            "manifest_sha256":hashlib.sha256(manifest).hexdigest(),
            "sample_slots":len(rows),"outcomes":dict(Counter(r["status"] for r in rows)),
            "unique_exact_recordings":len(unique_recordings),"joint_genre_recordings":len(joint),
            "joint_genre_recordings_absent_all_shards":len(wholly_new),
            "new_recording_genre_pairs":len(new_pairs),"new_pairs_by_genre":dict(Counter(tag for _,tag in new_pairs)),
            "global_distinct_editorial_releases":track_doc["global_distinct_release_ids"],
            "global_distinct_editorial_top_songs":track_doc["global_distinct_top_song_ids"],"rows":rows}
    return report


def main():
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("bundle","trusted-key","seeds","tracks","cache","output"):
        p.add_argument("--"+name,required=True,type=Path)
    a=p.parse_args()
    now=int(time.time())
    with tempfile.TemporaryDirectory() as tmp:
        dst=Path(tmp)/"verified"
        stage(a.bundle,a.trusted_key,dst,now=now,allow_aged=True)
        result=analyze(dst/"musicbrainz-index",json.loads(a.seeds.read_text()),
                       json.loads(a.tracks.read_text()),MusicBrainzClient(a.cache),now)
    a.output.write_text(json.dumps(result,indent=2)+"\n")
    print("SPECIALIST_RECORDINGS",json.dumps({k:v for k,v in result.items() if k!="rows"},sort_keys=True))
    for n,r in enumerate(result["rows"],1):
        print("SPECIALIST_RECORDING_ROW",n,json.dumps({k:v for k,v in r.items() if k not in {"artist","apple_id","recording_mbid"}},sort_keys=True))
    if result["outcomes"].get("mb_request_error"):
        raise SystemExit("Metadata API rejected request syntax; inspect before any conclusion")


if __name__=="__main__":
    main()
