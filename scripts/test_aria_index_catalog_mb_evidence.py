import io
import json
import tarfile
import tempfile
import unittest
from pathlib import Path

from aria_index_catalog_mb_client import MusicBrainzClient, backoff_delay
from aria_index_catalog_mb_evidence import evidence_from_dump, evidence_from_ws, parse_apple_links, resolve_sample
from aria_index_catalog_matching import match_identity, summarize
from aria_index_catalog_reconciliation import improved_row
from catalog_recording_tag_global_eligibility import WIDTHS


def _archive(path: Path, tables: dict[str, list[list[str]]]) -> None:
    with tarfile.open(path, "w:bz2") as out:
        for name, rows in tables.items():
            data = "".join("\t".join(row) + "\n" for row in rows).encode()
            member = tarfile.TarInfo("mbdump/" + name)
            member.size = len(data)
            out.addfile(member, io.BytesIO(data))


def _row(name: str, values: dict[int, object]) -> list[str]:
    result = [r"\N"] * WIDTHS[name]
    for index, value in values.items():
        result[index] = str(value)
    return result


class EvidenceTest(unittest.TestCase):
    def test_apple_links_keep_storefront_and_song_id(self):
        recording = {
            "relations": [{
                "target-type": "url",
                "type": "streaming",
                "url": {"resource": "https://music.apple.com/us/album/rift/1761394682?i=1761394692"},
            }]
        }
        links = parse_apple_links(recording)
        self.assertEqual(links[0]["id"], "1761394692")
        self.assertEqual(links[0]["storefront"], "us")

    def test_release_apple_link_fills_missing_recording_link(self):
        from aria_index_catalog_mb_evidence import merge_apple_links, parse_apple_links
        evidence = {"linked_song_ids": [], "linked_songs": []}
        merge_apple_links(evidence, parse_apple_links({
            "relations": [{
                "target-type": "url",
                "type": "streaming",
                "url": {"resource": "https://music.apple.com/vn/song/1595517354"},
            }]
        }))
        self.assertEqual(evidence["linked_song_ids"], ["1595517354"])
        self.assertEqual(evidence["linked_songs"][0]["storefront"], "vn")

    def test_ws_evidence_extracts_credit_and_isrc(self):
        body = {
            "id": "2bdcd499-64d9-431c-9c67-02b438d10cc9",
            "title": "Rift",
            "length": 200000,
            "isrcs": ["AUABC1234567"],
            "artist-credit": [{"name": "Northlane"}],
            "releases": [{"title": "Node", "status": "Official"}],
            "relations": [],
        }
        evidence = evidence_from_ws(body["id"], body)
        self.assertEqual(evidence["credit"], "Northlane")
        self.assertEqual(evidence["isrcs"], ["AUABC1234567"])

    def test_cache_roundtrip(self):
        with tempfile.TemporaryDirectory() as tmp:
            client = MusicBrainzClient(Path(tmp), min_interval=0)
            client.put_cached("recording/x", {"id": "x"})
            status, body, retries = client.get("recording/x")
            self.assertEqual(status, "cache")
            self.assertEqual(body["id"], "x")
            self.assertEqual(retries, 0)

    def test_backoff_grows_and_caps(self):
        self.assertEqual(backoff_delay(0, 0), 1.0)
        self.assertGreater(backoff_delay(3, 0), backoff_delay(1, 0))
        self.assertEqual(backoff_delay(10, 0), 32.0)

    def test_infra_failure_is_not_inconclusive(self):
        row = improved_row({
            "sample_id": "zzz",
            "route": "djent",
            "tier": "A",
            "mb_http": "http503",
            "title": None,
            "credit": None,
        })
        self.assertEqual(row["identity_status"], "MB_INFRA_FAILURE")
        summary = summarize([row])
        self.assertEqual(summary["tiers"]["ALL"]["infra_failure"], 1)
        self.assertEqual(summary["tiers"]["ALL"]["inconclusive"], 0)
        self.assertEqual(summary["tiers"]["ALL"]["n_rated"], 0)

    def test_dump_parser_uses_recording_gid_and_integer_ids(self):
        # Official core dump columns. recording.gid and track.gid are UUIDs;
        # recording.id, artist_credit, isrc.recording, track.recording and
        # track.medium are integers. The previous crash parsed track.gid as medium.
        gid = "67d6834b-f731-3c0e-89ab-f2d31e40df88"
        recording = "\t".join([
            "18442211", gid, "Rift", "44001", "214000", r"\N", "0",
            "2014-03-18 12:00:00+00", "f",
        ])
        credit = "\t".join(["44001", "0", "90210", "Northlane", ""])
        isrc = "\t".join(["771", "18442211", "AUABC1234567", "0", "0"])
        track = "\t".join([
            "33001", "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "18442211", "55001",
            "1", "1", "Rift", "44001", "214000", "0", r"\N", "f",
        ])
        medium = "\t".join(["55001", "66001", "1", r"\N", r"\N", r"\N", "0", r"\N", "1"])
        release = "\t".join([
            "66001", "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff", "Node", "44001",
            "77001", "1", r"\N", "0", r"\N", r"\N", r"\N", r"\N", r"\N", "1",
        ])
        status = "\t".join(["1", "Official", r"\N", "0", r"\N", r"\N"])
        with tempfile.TemporaryDirectory() as tmp:
            core = Path(tmp) / "core.tar.bz2"
            _archive(core, {
                "recording": [recording.split("\t")],
                "artist_credit_name": [credit.split("\t")],
                "isrc": [isrc.split("\t")],
                "track": [track.split("\t")],
                "medium": [medium.split("\t")],
                "release": [release.split("\t")],
                "release_status": [status.split("\t")],
            })
            by_gid = evidence_from_dump(core, {gid})
            by_integer_id = evidence_from_dump(core, {"18442211"})
        self.assertEqual(set(by_gid), {gid})
        self.assertEqual(by_gid[gid]["title"], "Rift")
        self.assertEqual(by_gid[gid]["credit"], "Northlane")
        self.assertEqual(by_gid[gid]["isrcs"], ["AUABC1234567"])
        self.assertEqual(by_gid[gid]["duration_ms"], 214000)
        self.assertEqual(by_gid[gid]["release_titles"], ["Node"])
        self.assertEqual(by_integer_id, {})

    def test_partial_evidence_survives_dump_parser_failure(self):
        mbid = "67d6834b-f731-3c0e-89ab-f2d31e40df88"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cache = root / "cache"
            client = MusicBrainzClient(cache, min_interval=0)
            client.put_cached(
                f"recording/{mbid}?fmt=json&inc=isrcs+artist-credits+url-rels+releases",
                {
                    "id": mbid,
                    "title": "Rift",
                    "length": 214000,
                    "isrcs": ["AUABC1234567"],
                    "artist-credit": [{"name": "Northlane"}],
                    "releases": [{"title": "Node", "status": "Official"}],
                    "relations": [],
                },
            )
            missing = "2bdcd499-64d9-431c-9c67-02b438d10cc9"
            client.put_cached(
                f"recording/{missing}?fmt=json&inc=isrcs+artist-credits+url-rels+releases",
                {"id": missing, "title": "", "artist-credit": []},
            )
            partial = root / "mb-evidence.partial.json"
            broken = root / "broken.tar.bz2"
            broken.write_bytes(b"not-a-dump")
            with self.assertRaises(Exception):
                resolve_sample(
                    [{"mbid": mbid}, {"mbid": missing}],
                    cache,
                    broken,
                    partial,
                )
            payload = json.loads(partial.read_text(encoding="utf-8"))
        self.assertFalse(payload["complete"])
        self.assertIn(mbid, payload["resolved"])
        self.assertEqual(payload["resolved"][mbid]["title"], "Rift")
        self.assertIn(missing, payload["pending_dump"])

    def test_dump_fallback_uses_track_medium_not_track_gid(self):
        gid = "67d6834b-f731-3c0e-89ab-f2d31e40df88"
        with tempfile.TemporaryDirectory() as tmp:
            core = Path(tmp) / "core.tar.bz2"
            _archive(core, {
                "recording": [_row("recording", {
                    0: 11, 1: gid, 2: "Rift", 3: 7, 4: 200000, 8: "f",
                })],
                "artist_credit_name": [_row("artist_credit_name", {
                    0: 7, 1: 0, 2: 3, 3: "Northlane", 4: "",
                })],
                "isrc": [_row("isrc", {0: 1, 1: 11, 2: "AUABC1234567"})],
                "track": [_row("track", {
                    0: 21, 1: "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                    2: 11, 3: 31, 4: 1, 11: "f",
                })],
                "medium": [_row("medium", {0: 31, 1: 41})],
                "release": [_row("release", {0: 41, 2: "Node", 5: 1})],
                "release_status": [_row("release_status", {0: 1, 1: "Official"})],
            })
            hits = evidence_from_dump(core, {gid})
        self.assertEqual(hits[gid]["title"], "Rift")
        self.assertEqual(hits[gid]["credit"], "Northlane")
        self.assertEqual(hits[gid]["isrcs"], ["AUABC1234567"])
        self.assertEqual(hits[gid]["release_titles"], ["Node"])
        self.assertEqual(hits[gid]["source"], "musicbrainz_dump")

    def test_complete_search_does_not_keep_unresolved_link_inconclusive(self):
        result = match_identity(
            {"title": "Sodomy and Lust", "credit": "Sodom", "isrcs": [], "duration_ms": 200000,
             "release_titles": [], "linked_song_ids": ["999"]},
            [],
            linked_rows=[],
            search_complete=True,
        )
        self.assertEqual(result["identity_status"], "AMS_NO_PROOF")
        self.assertEqual(result["cause"], "ams_link_unresolved")


if __name__ == "__main__":
    unittest.main()
