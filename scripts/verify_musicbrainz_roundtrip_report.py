#!/usr/bin/env python3
"""Verify the dedicated JVM proof ran (not skipped); print aggregate only."""
import argparse
from pathlib import Path
import re
import xml.etree.ElementTree as ET

LIVE_PATTERN = re.compile(
    r"MB_REAL_INDEX_LIVE genres=(\d+) attempts=(\d+) accepted=(\d+) "
    r"unavailable=(\d+) rejected=(\d+) changed_votes=(\d+) "
    r"identity_rejected=(\d+) evidence_rejected=(\d+)"
)
INTEGRITY_PATTERN = "MB_ROUNDTRIP_INTEGRITY entries={count} shards={count} signature_verified=true digests_verified=true"
DURABLE_PATTERN = "MB_ROUNDTRIP_DURABLE entries={count} persisted=true reauthenticated=true"
AUTHORIZATION_PATTERN = re.compile(
    r"MB_ROUNDTRIP_AUTHORIZATION bundle_preflight_denied=1 provider_preflight_denied=1 checks=(\d+) denied=0"
)

STAGE_PATTERN = re.compile(
    r"MB_ROUNDTRIP_STAGE index=(\d+) status=([A-Z_]+) attempts=(\d+) "
    r"accepted=(\d+) unavailable=(\d+) rejected=(\d+) "
    r"proof_age_seconds=(-?\d+) candidate_age_seconds=(-?\d+) "
    r"identity_rejected=(\d+) evidence_rejected=(\d+) "
    r"tag_rejected=(\d+) video_rejected=(\d+) release_rejected=(\d+)"
)
PROJECTION_PATTERN = re.compile(
    r"MB_ROUNDTRIP_PROJECTION index=(\d+) expected=(\d+) actual=(\d+) identity_matches=(true|false)"
)
DIVERSITY_PATTERN = re.compile(
    r"MB_REAL_INDEX_DIVERSITY genres=(\d+) attempts=(\d+) accepted=(\d+) "
    r"unavailable=(\d+) rejected=(\d+) floor_reached=(\d+) "
    r"release_group_proofs=(\d+) distinct_release_groups=(\d+) distinct_album_groups=(\d+)"
)
DIVERSITY_STAGE_PATTERN = re.compile(
    r"MB_ROUNDTRIP_DIVERSITY_STAGE index=(\d+) status=([A-Z_]+) attempts=(\d+) "
    r"accepted=(\d+) unavailable=(\d+) rejected=(\d+) distinct_artists=(\d+) "
    r"release_group_proofs=(\d+) distinct_release_groups=(\d+) distinct_album_groups=(\d+) "
    r"floor_reached=(true|false) oldest_candidate_age_seconds=(-?\d+) "
    r"identity_rejected=(\d+) evidence_rejected=(\d+) "
    r"tag_rejected=(\d+) video_rejected=(\d+) release_rejected=(\d+)"
)
DIVERSITY_PROJECTION_PATTERN = re.compile(
    r"MB_ROUNDTRIP_DIVERSITY_PROJECTION index=(\d+) expected=(\d+) actual=(\d+) identity_matches=(true|false)"
)


def validate_stages(lines, count, aggregate):
    """Reconcile each live shard with the final counters and freshness gate."""
    if len(lines) != count:
        raise ValueError("live stage count missing or duplicated")
    totals = dict.fromkeys(
        ("attempts", "accepted", "unavailable", "rejected", "identity_rejected",
         "evidence_rejected", "tag_rejected", "video_rejected", "release_rejected"), 0
    )
    for expected_index, line in enumerate(lines):
        match = STAGE_PATTERN.fullmatch(line)
        if match is None:
            raise ValueError("invalid live stage format")
        index, status, *numbers = match.groups()
        (attempts, accepted, unavailable, rejected, proof_age, candidate_age,
         identity, evidence, tag, video, release) = map(int, numbers)
        if (int(index) != expected_index or accepted != 1
                or not 1 <= attempts <= 24 or attempts != accepted + unavailable + rejected
                or status != ("TARGET_REACHED_WITH_GAPS" if unavailable else "TARGET_REACHED")
                or not 0 <= candidate_age <= 300 or proof_age < candidate_age
                or identity + evidence > rejected or tag + video + release != evidence):
            raise ValueError("live stage accounting, scope or freshness inconsistent")
        for key, value in zip(totals, (attempts, accepted, unavailable, rejected,
                                      identity, evidence, tag, video, release)):
            totals[key] += value
    if any(totals[key] != aggregate[key] for key in totals if key in aggregate):
        raise ValueError("live stages disagree with final aggregate")
    return {
        **{key: totals[key] for key in ("tag_rejected", "video_rejected", "release_rejected")},
        "unclassified_rejected": totals["rejected"] - totals["identity_rejected"] - totals["evidence_rejected"],
    }


def validate_projections(lines, count):
    """Require one exact identity-preserving projection for every live shard."""
    if len(lines) != count:
        raise ValueError("live projection count missing or duplicated")
    for expected_index, line in enumerate(lines):
        match = PROJECTION_PATTERN.fullmatch(line)
        if match is None:
            raise ValueError("invalid live projection format")
        index, expected, actual, identity_matches = match.groups()
        if (int(index) != expected_index or int(expected) != 1
                or int(actual) != 1 or identity_matches != "true"):
            raise ValueError("live projection identity or cardinality mismatch")
    return len(lines)


def validate_diversity_stages(stage_lines, projection_lines, count, aggregate):
    if len(stage_lines) != count or len(projection_lines) != count:
        raise ValueError("live diversity stage/projection count missing or duplicated")
    totals = dict.fromkeys(
        ("attempts","accepted","unavailable","rejected","identity_rejected",
         "evidence_rejected","tag_rejected","video_rejected","release_rejected",
         "release_group_proofs","distinct_release_groups","distinct_album_groups"),0
    )
    for expected_index,line in enumerate(stage_lines):
        match=DIVERSITY_STAGE_PATTERN.fullmatch(line)
        if match is None:
            raise ValueError("invalid live diversity stage format")
        (index,status,attempts,accepted,unavailable,rejected,distinct_artists,
         group_proofs,distinct_groups,album_groups,floor_reached,oldest_age,identity,evidence,tag,video,release)=match.groups()
        attempts,accepted,unavailable,rejected,distinct_artists,group_proofs,distinct_groups,album_groups,oldest_age,identity,evidence,tag,video,release=map(
            int,(attempts,accepted,unavailable,rejected,distinct_artists,group_proofs,distinct_groups,album_groups,oldest_age,identity,evidence,tag,video,release))
        if (int(index)!=expected_index or accepted!=8 or distinct_artists<8 or floor_reached!="true"
                or group_proofs!=accepted or not 1<=distinct_groups<=group_proofs
                or not 0<=album_groups<=distinct_groups
                or not 8<=attempts<=24 or attempts!=accepted+unavailable+rejected
                or status!=("TARGET_REACHED_WITH_GAPS" if unavailable else "TARGET_REACHED")
                or not 0<=oldest_age<=300 or identity+evidence>rejected
                or tag+video+release!=evidence):
            raise ValueError("live diversity floor, release-group evidence, accounting or freshness inconsistent")
        for key,value in zip(totals,(attempts,accepted,unavailable,rejected,identity,evidence,tag,video,release,
                                      group_proofs,distinct_groups,album_groups)):
            totals[key]+=value
    for expected_index,line in enumerate(projection_lines):
        match=DIVERSITY_PROJECTION_PATTERN.fullmatch(line)
        if match is None:
            raise ValueError("invalid live diversity projection format")
        index,expected,actual,identity_matches=match.groups()
        if int(index)!=expected_index or int(expected)!=8 or int(actual)!=8 or identity_matches!="true":
            raise ValueError("live diversity projection identity or cardinality mismatch")
    if any(totals[key]!=aggregate[key] for key in totals if key in aggregate):
        raise ValueError("live diversity stages disagree with aggregate")
    return {
        "genres":count,"attempts":totals["attempts"],"accepted":totals["accepted"],
        "unavailable":totals["unavailable"],"rejected":totals["rejected"],
        "floor_reached":count,"projections_verified":count,
        "tag_rejected":totals["tag_rejected"],"video_rejected":totals["video_rejected"],
        "release_rejected":totals["release_rejected"],
        "release_group_proofs":totals["release_group_proofs"],
        "distinct_release_groups":totals["distinct_release_groups"],
        "distinct_album_groups":totals["distinct_album_groups"],
    }


def validate(expected_path, result_path, required, require_live=False, required_live=None, required_diversity=0, require_packed=False):
    values = dict(line.split("=", 1) for line in expected_path.read_text(encoding="utf-8").splitlines())
    count = int(values["entries"])
    rows = sum(int(values[f"entry.{i}.rows"]) for i in range(count))
    if count != required:
        raise ValueError("unexpected proof scope")
    root = ET.parse(result_path).getroot()
    cases = root.findall("testcase")
    expected_cases = {
        "everySignedBundleEntryMatchesProducerAggregate",
        "corruptBundleDoesNotAdvanceTheDurableFloor",
    }
    if (len(cases) != 2 or {case.get("name") for case in cases} != expected_cases
            or any(case.find(tag) is not None for case in cases for tag in ("skipped", "failure", "error"))
            or any(int(root.get(name, "0")) != 0 for name in ("skipped", "failures", "errors"))):
        raise ValueError("JVM roundtrip proof missing, skipped or failed")

    output_lines = [
        line.strip()
        for output in root.iter("system-out")
        for line in (output.text or "").splitlines()
    ]
    reader = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_READER ")]
    if reader != [f"MB_ROUNDTRIP_READER entries={count} rows={rows}"]:
        raise ValueError("JVM roundtrip aggregate missing or inconsistent")
    guards = [line for line in output_lines if line.startswith("MB_BUNDLE_CORRUPTION_GUARD ")]
    if guards != ["MB_BUNDLE_CORRUPTION_GUARD rejected_index=1 floor_unchanged=true"]:
        raise ValueError("atomic bundle corruption guard missing or inconsistent")

    integrity = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_INTEGRITY ")]
    if integrity != [INTEGRITY_PATTERN.format(count=count)]:
        raise ValueError("signature, digest or complete-shard integrity proof missing")
    durable = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_DURABLE ")]
    if durable != [DURABLE_PATTERN.format(count=count)]:
        raise ValueError("durable bundle persistence/re-authentication proof missing or inconsistent")
    packed = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_PACKED ")]
    if require_packed and packed != [f"MB_ROUNDTRIP_PACKED entries={count} payload_matches=true"]:
        raise ValueError("packed transport roundtrip proof missing or inconsistent")
    if not require_packed and packed:
        raise ValueError("unexpected packed transport proof")
    authorization = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_AUTHORIZATION ")]
    if len(authorization) != 1:
        raise ValueError("authorization proof missing or duplicated")
    authorization_match = AUTHORIZATION_PATTERN.fullmatch(authorization[0])
    if authorization_match is None or int(authorization_match.group(1)) < 1:
        raise ValueError("authorization denial or revalidation proof inconsistent")

    live = [line for line in output_lines if line.startswith("MB_REAL_INDEX_LIVE ")]
    stages = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_STAGE ")]
    projections = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_PROJECTION ")]
    diversity = [line for line in output_lines if line.startswith("MB_REAL_INDEX_DIVERSITY ")]
    diversity_stages = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_DIVERSITY_STAGE ")]
    diversity_projections = [line for line in output_lines if line.startswith("MB_ROUNDTRIP_DIVERSITY_PROJECTION ")]
    if require_live:
        live_count = required if required_live is None else required_live
        if not 1 <= live_count <= count:
            raise ValueError("invalid live sample size")
        if len(live) != 1:
            raise ValueError("live MusicBrainz proof missing or duplicated")
        match = LIVE_PATTERN.fullmatch(live[0])
        if match is None:
            raise ValueError("live MusicBrainz proof has invalid aggregate format")
        (genres, attempts, accepted, unavailable, rejected, changed_votes,
         identity_rejected, evidence_rejected) = map(int, match.groups())
        if (genres != live_count or not live_count <= attempts <= live_count * 24
                or accepted != live_count or accepted + unavailable + rejected != attempts
                or changed_votes > accepted or identity_rejected > rejected
                or evidence_rejected > rejected
                or identity_rejected + evidence_rejected > rejected):
            raise ValueError("live exact lookup aggregate incomplete or inconsistent")
        live_result = {
            "genres": genres,
            "attempts": attempts,
            "accepted": accepted,
            "unavailable": unavailable,
            "rejected": rejected,
            "changed_votes": changed_votes,
            "identity_rejected": identity_rejected,
            "evidence_rejected": evidence_rejected,
        }
        live_result.update(validate_stages(stages, live_count, live_result))
        live_result["projections_verified"] = validate_projections(projections, live_count)
        if required_diversity:
            if not 1 <= required_diversity <= live_count or len(diversity)!=1:
                raise ValueError("live diversity proof missing or invalid sample size")
            match=DIVERSITY_PATTERN.fullmatch(diversity[0])
            if match is None:
                raise ValueError("live diversity aggregate format invalid")
            (genres,attempts,accepted,unavailable,rejected,floor_reached,group_proofs,
             distinct_groups,album_groups)=map(int,match.groups())
            if (genres!=required_diversity or accepted!=required_diversity*8
                    or floor_reached!=required_diversity or group_proofs!=accepted
                    or not required_diversity<=distinct_groups<=group_proofs
                    or not 0<=album_groups<=distinct_groups
                    or not accepted<=attempts<=required_diversity*24
                    or accepted+unavailable+rejected!=attempts):
                raise ValueError("live diversity aggregate incomplete or inconsistent")
            diversity_result={"attempts":attempts,"accepted":accepted,"unavailable":unavailable,
                              "rejected":rejected,"floor_reached":floor_reached,
                              "release_group_proofs":group_proofs,
                              "distinct_release_groups":distinct_groups,
                              "distinct_album_groups":album_groups}
            diversity_result.update(validate_diversity_stages(
                diversity_stages,diversity_projections,required_diversity,diversity_result))
            live_result["diversity"]=diversity_result
        else:
            if diversity or diversity_stages or diversity_projections:
                raise ValueError("unexpected live diversity proof")
            live_result["diversity"]=None
    else:
        if live or stages or projections or diversity or diversity_stages or diversity_projections:
            raise ValueError("unexpected live proof in synthetic-only validation")
        live_result = None
    return count, rows, live_result

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("expected", type=Path)
    parser.add_argument("result", type=Path)
    parser.add_argument("--count", type=int, required=True)
    parser.add_argument("--require-live", action="store_true")
    parser.add_argument("--require-packed", action="store_true")
    parser.add_argument("--live-count", type=int)
    parser.add_argument("--diversity-count", type=int, default=0)
    args = parser.parse_args()
    count, rows, live = validate(args.expected, args.result, args.count, args.require_live,
                                 args.live_count, args.diversity_count, args.require_packed)
    print(f"MB_ROUNDTRIP_VERIFIED entries={count} rows={rows}")
    if live is not None:
        print(
            "MB_REAL_INDEX_LIVE_VERIFIED "
            f"genres={live['genres']} attempts={live['attempts']} accepted={live['accepted']} "
            f"unavailable={live['unavailable']} rejected={live['rejected']} "
            f"changed_votes={live['changed_votes']} identity_rejected={live['identity_rejected']} "
            f"evidence_rejected={live['evidence_rejected']} "
            f"tag_rejected={live['tag_rejected']} video_rejected={live['video_rejected']} "
            f"release_rejected={live['release_rejected']} "
            f"unclassified_rejected={live['unclassified_rejected']} "
            f"projections_verified={live['projections_verified']}"
        )
        if live["diversity"] is not None:
            diversity=live["diversity"]
            print(
                "MB_REAL_INDEX_DIVERSITY_VERIFIED "
                f"genres={diversity['genres']} attempts={diversity['attempts']} "
                f"accepted={diversity['accepted']} unavailable={diversity['unavailable']} "
                f"rejected={diversity['rejected']} floor_reached={diversity['floor_reached']} "
                f"projections_verified={diversity['projections_verified']}"
            )
