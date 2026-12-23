#!/usr/bin/env python3
"""Resolve frozen sample MBIDs to identity evidence without treating 503 as inconclusive."""
from __future__ import annotations

import argparse
import json
from pathlib import Path
from urllib.parse import urlparse
from uuid import UUID

from aria_index_catalog_matching import normalized_isrc
from aria_index_catalog_mb_client import MusicBrainzClient
from catalog_recording_tag_global_eligibility import open_archive
from catalog_recording_tag_taxonomy_capacity import copy_name

NULL = b"\\N"


def decode_text(raw: bytes) -> str:
    if raw == NULL:
        return ""
    try:
        return copy_name(raw) if b"\\" in raw else raw.decode("utf-8")
    except (ValueError, UnicodeDecodeError):
        return raw.decode("utf-8", "replace")


def parse_apple_links(recording: dict) -> list[dict]:
    links = []
    seen = set()
    for rel in recording.get("relations") or []:
        if rel.get("target-type") != "url" or rel.get("ended") is True:
            continue
        if rel.get("type") not in {"streaming", "free streaming", "purchase for download"}:
            continue
        resource = ((rel.get("url") or {}).get("resource") or "")
        parsed = urlparse(resource)
        if parsed.scheme != "https" or parsed.hostname not in {"music.apple.com", "itunes.apple.com"}:
            continue
        parts = [p for p in parsed.path.split("/") if p]
        storefront = parts[0] if parts and len(parts[0]) == 2 else None
        song_id = None
        query_ids = [item[2:] for item in parsed.query.split("&") if item.startswith("i=")]
        if len(parts) >= 2 and parts[1] == "album" and len(query_ids) == 1:
            song_id = query_ids[0]
        elif len(parts) >= 2 and parts[1] == "song" and not query_ids:
            song_id = parts[-1].removeprefix("id")
        if song_id and song_id.isdigit() and song_id not in seen:
            seen.add(song_id)
            links.append({"id": song_id, "storefront": storefront or "br", "url": resource})
        if len(links) == 4:
            break
    return links


def evidence_from_ws(mbid: str, body: dict) -> dict | None:
    if str(body.get("id") or "").lower() != mbid.lower() or body.get("video") is True:
        return None
    title = (body.get("title") or "").strip()
    credit = "".join(
        ((row.get("name") or ((row.get("artist") or {}).get("name") or "")) + (row.get("joinphrase") or ""))
        for row in body.get("artist-credit") or []
    ).strip()
    if not title or not credit:
        return None
    releases = [row for row in body.get("releases") or [] if str(row.get("status") or "").lower() == "official"]
    links = parse_apple_links(body)
    return {
        "mbid": mbid,
        "title": title,
        "credit": credit,
        "isrcs": [code for code in (normalized_isrc(x) for x in body.get("isrcs") or []) if code],
        "duration_ms": body.get("length") if isinstance(body.get("length"), int) and body.get("length") > 0 else None,
        "release_titles": [row.get("title") for row in releases if row.get("title")],
        "release_ids": [row.get("id") for row in releases if row.get("id")][:2],
        "linked_song_ids": [row["id"] for row in links],
        "linked_songs": links,
        "source": "musicbrainz_ws",
    }


def merge_apple_links(evidence: dict, links: list[dict]) -> None:
    seen = set(evidence.get("linked_song_ids") or [])
    songs = list(evidence.get("linked_songs") or [])
    for link in links:
        if link["id"] in seen:
            continue
        seen.add(link["id"])
        songs.append(link)
        if len(songs) == 4:
            break
    evidence["linked_songs"] = songs
    evidence["linked_song_ids"] = [row["id"] for row in songs]


def enrich_release_links(client: MusicBrainzClient, evidence: dict) -> None:
    if evidence.get("linked_song_ids") and evidence.get("isrcs"):
        return
    for release_id in evidence.get("release_ids") or []:
        status, body, _ = client.get(f"release/{release_id}?fmt=json&inc=url-rels")
        if not body:
            continue
        merge_apple_links(evidence, parse_apple_links(body))
        if evidence.get("linked_song_ids"):
            break


def iter_dump_rows(core: Path, wanted: set[str]):
    from pathlib import PurePosixPath
    seen = set()
    with open_archive(core) as archive:
        for member in archive:
            parts = PurePosixPath(member.name).parts
            name = parts[-1] if parts else ""
            if name not in wanted or parts not in ((name,), ("mbdump", name)):
                continue
            if name in seen or not member.isfile():
                raise ValueError("duplicate or invalid archive table: " + name)
            seen.add(name)
            with archive.extractfile(member) as stream:
                for raw in stream:
                    yield name, raw.rstrip(b"\n").split(b"\t")
    missing = wanted - seen
    if missing:
        raise ValueError("missing archive tables: " + ",".join(sorted(missing)))


def evidence_from_dump(core: Path, mbids: set[str]) -> dict[str, dict]:
    wanted_gids = {gid.lower() for gid in mbids}
    recordings = {}
    credits_needed = set()
    for name, parts in iter_dump_rows(core, {"recording"}):
        if len(parts) < 9:
            continue
        gid = parts[1].decode("ascii", "ignore").lower()
        if gid not in wanted_gids:
            continue
        if parts[8] == b"t":
            continue
        rid = int(parts[0])
        length = None if parts[4] == NULL else int(parts[4])
        recordings[rid] = {
            "mbid": gid,
            "title": decode_text(parts[2]),
            "artist_credit": int(parts[3]),
            "duration_ms": length if length and length > 0 else None,
            "credit_parts": [],
            "isrcs": [],
            "release_titles": set(),
        }
        credits_needed.add(int(parts[3]))
    if not recordings:
        return {}
    credit_rows: dict[int, list[tuple[int, str, str]]] = {cid: [] for cid in credits_needed}
    recording_ids = set(recordings)
    isrcs: dict[int, list[str]] = {rid: [] for rid in recording_ids}
    tracks: dict[int, set[int]] = {rid: set() for rid in recording_ids}
    for name, parts in iter_dump_rows(core, {"artist_credit_name", "isrc", "track"}):
        if name == "artist_credit_name" and len(parts) >= 5:
            cid = int(parts[0])
            if cid in credit_rows:
                credit_rows[cid].append((int(parts[1]), decode_text(parts[3]), decode_text(parts[4])))
        elif name == "isrc" and len(parts) >= 3:
            rid = int(parts[1])
            code = normalized_isrc(parts[2].decode("ascii", "ignore"))
            if rid in isrcs and code:
                isrcs[rid].append(code)
        elif name == "track" and len(parts) >= 4:
            # Dump columns: id, gid, recording, medium, ...
            rid = int(parts[2])
            if rid in tracks:
                tracks[rid].add(int(parts[3]))
    needed_mediums = {medium for mediums in tracks.values() for medium in mediums}
    medium_release: dict[int, int] = {}
    for name, parts in iter_dump_rows(core, {"medium"}):
        if name == "medium" and len(parts) >= 2 and int(parts[0]) in needed_mediums:
            medium_release[int(parts[0])] = int(parts[1])
    needed_releases = set(medium_release.values())
    release_meta: dict[int, tuple[str, int | None]] = {}
    official_status = set()
    for name, parts in iter_dump_rows(core, {"release", "release_status"}):
        if name == "release" and len(parts) >= 6 and int(parts[0]) in needed_releases:
            status = None if parts[5] == NULL else int(parts[5])
            release_meta[int(parts[0])] = (decode_text(parts[2]), status)
        elif name == "release_status" and len(parts) >= 2 and parts[1] == b"Official":
            official_status.add(int(parts[0]))
    out = {}
    for rid, row in recordings.items():
        pieces = []
        for _, name, join in sorted(credit_rows.get(row["artist_credit"], [])):
            pieces.append(name + join)
        credit = "".join(pieces).strip()
        titles = set()
        for medium in tracks[rid]:
            release_id = medium_release.get(medium)
            if not release_id or release_id not in release_meta:
                continue
            title, status = release_meta[release_id]
            if status in official_status and title:
                titles.add(title)
        if not row["title"] or not credit:
            continue
        out[row["mbid"]] = {
            "mbid": row["mbid"],
            "title": row["title"],
            "credit": credit,
            "isrcs": sorted(set(isrcs[rid])),
            "duration_ms": row["duration_ms"],
            "release_titles": sorted(titles),
            "linked_song_ids": [],
            "linked_songs": [],
            "source": "musicbrainz_dump",
        }
    return out


def evidence_snapshot(resolved: dict, infra: list[dict], dump_fallback: int, complete: bool) -> dict:
    unresolved = [item for item in infra if item["mbid"] not in resolved]
    return {
        "resolved": resolved,
        "infra_failures": unresolved,
        "dump_fallback": dump_fallback,
        "cache_or_live": sum(1 for row in resolved.values() if row.get("source") == "musicbrainz_ws"),
        "complete": complete,
        "pending_dump": [item["mbid"] for item in unresolved],
    }


def write_evidence(path: Path, payload: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    tmp.replace(path)


def resolve_sample(
    sample: list[dict],
    cache_dir: Path,
    core: Path | None,
    partial_path: Path | None = None,
) -> dict:
    client = MusicBrainzClient(cache_dir)
    resolved = {}
    missing = []
    infra = []

    def persist(complete: bool, dump_fallback: int = 0) -> dict:
        snapshot = evidence_snapshot(resolved, infra, dump_fallback, complete)
        if partial_path is not None:
            write_evidence(partial_path, snapshot)
        return snapshot

    for row in sample:
        mbid = str(UUID(row["mbid"]))
        path = f"recording/{mbid}?fmt=json&inc=isrcs+artist-credits+url-rels+releases"
        status, body, retries = client.get(path)
        evidence = evidence_from_ws(mbid, body) if body else None
        if evidence:
            evidence["mb_http"] = "http200" if status != "cache" else "cache"
            evidence["mb_retries"] = retries
            resolved[mbid] = evidence
        else:
            missing.append(mbid)
            infra.append({"mbid": mbid, "mb_http": status, "mb_retries": retries})
        persist(False)
    dump_hits = {}
    if missing and core is not None:
        try:
            dump_hits = evidence_from_dump(core, set(missing))
        except Exception:
            persist(False)
            raise
        for mbid, evidence in dump_hits.items():
            evidence["mb_http"] = "dump"
            evidence["mb_retries"] = 0
            resolved[mbid] = evidence
    for evidence in resolved.values():
        if evidence.get("source") == "musicbrainz_ws":
            enrich_release_links(client, evidence)
    return persist(True, len(dump_hits))


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--sample", type=Path, required=True)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--core", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--partial", type=Path)
    args = parser.parse_args()
    corpus = json.loads(args.sample.read_text(encoding="utf-8"))
    if corpus.get("snapshot") != "20261216-002810":
        raise SystemExit("unfrozen corpus")
    partial = args.partial or args.output.with_name(args.output.stem + ".partial.json")
    result = resolve_sample(corpus["sample"], args.cache, args.core, partial)
    write_evidence(args.output, result)
    print(
        f"MB evidence resolved={len(result['resolved'])} "
        f"dump_fallback={result['dump_fallback']} infra={len(result['infra_failures'])}"
    )
    if result["infra_failures"]:
        raise SystemExit("unresolved MusicBrainz infrastructure failures")


if __name__ == "__main__":
    main()
