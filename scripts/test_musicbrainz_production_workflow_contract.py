from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github" / "workflows" / "musicbrainz-index-production.yml"


class MusicBrainzProductionWorkflowContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = WORKFLOW.read_text(encoding="utf-8")

    def test_production_steps_are_unique_and_complete(self):
        expected = (
            "Select fresh official snapshot and skip already published generation",
            "Adaptive exporter and transport regression gates",
            "Obtain and verify matching official snapshots",
            "Generate candidate against exact official snapshot",
            "Authenticate candidate for Kotlin proof with ephemeral key",
            "Kotlin roundtrip; new snapshots require current live evidence",
            "Sign only validated candidate with production key",
            "Publish verified private draft after complete readback",
            "Verify published generation independently with reader credential",
            "Remove ephemeral data",
        )
        positions = []
        for name in expected:
            with self.subTest(step=name):
                self.assertEqual(1, self.text.count(f"- name: {name}"))
                positions.append(self.text.index(f"- name: {name}"))
        self.assertEqual(sorted(positions), positions, "candidate must be authenticated and proven before signing/publishing")
        self.assertNotIn("catalog_musicbrainz_refresh_bundle.py", self.text)

    def test_new_generations_use_adaptive_export_and_packed_transport(self):
        for required in (
            "catalog_musicbrainz_fast_workspace.py prepare",
            "catalog_musicbrainz_editorial_inventory.py",
            "catalog_musicbrainz_editorial_diversity.py",
            "catalog_musicbrainz_editorial_bundle.py",
            "select_musicbrainz_adaptive_live_sample.py",
            'ARIA_MB_SHARD_BUNDLE_COUNT=12',
            '--count "$ARIA_MB_SHARD_BUNDLE_COUNT"',
            "--require-packed --require-live",
            'packed="$RUNNER_TEMP/bundle-$ARIA_MB_SHARD_BUNDLE_COUNT.bin"',
            'publish "${transport[@]}"',
            'transport+=(--packed)',
        ):
            with self.subTest(required=required):
                self.assertIn(required, self.text)
        self.assertNotIn("ARIA_MB_SHARD_BUNDLE_COUNT: '12'", self.text)

    def test_packed_proof_stays_outside_canonical_bundle_before_publish(self):
        packed = 'packed="$RUNNER_TEMP/bundle-$ARIA_MB_SHARD_BUNDLE_COUNT.bin"'
        publisher = 'python3 scripts/aria_index_release.py publish "${transport[@]}"'
        auth = self.text.split("- name: Authenticate candidate for Kotlin proof with ephemeral key", 1)[1].split(
            "- name: Kotlin roundtrip; new snapshots require current live evidence", 1)[0]
        self.assertIn(packed, auth)
        self.assertIn('python3 scripts/aria_index_packed_transport.py --source "$bundle" --destination "$packed" --count "$ARIA_MB_SHARD_BUNDLE_COUNT"', auth)
        self.assertIn(publisher, self.text)
        self.assertLess(self.text.index(packed), self.text.index(publisher))
        self.assertIn('if [ -n "${ARIA_MB_PACKED_PROOF:-}" ]; then rm -f "$ARIA_MB_PACKED_PROOF"; fi', self.text)

    def test_bootstrap_and_adaptive_exporters_are_separated(self):
        generate = self.text.split("- name: Generate candidate against exact official snapshot", 1)[1].split(
            "- name: Authenticate candidate for Kotlin proof with ephemeral key", 1)[0]
        self.assertIn("BOOTSTRAP: ${{ steps.select.outputs.bootstrap }}", generate)
        self.assertIn("ARIA_MB_BZIP2_DECODER:", generate)
        self.assertIn('if [ "$BOOTSTRAP" = true ]; then', generate)
        publish = self.text.split("- name: Publish verified private draft after complete readback", 1)[1].split(
            "- name: Verify published generation independently with reader credential", 1)[0]
        self.assertIn("BOOTSTRAP: ${{ steps.select.outputs.bootstrap }}", publish)
        self.assertIn('if [ "$BOOTSTRAP" != true ]; then transport+=(--packed); fi', publish)
        self.assertIn("ARIA_MB_BZIP2_DECODER: ${{ steps.select.outputs.bootstrap == 'true' && 'bzip2' || 'lbzip2' }}", self.text)
        self.assertIn('echo "EXPORTER_SHA=$(git rev-parse HEAD)" >> "$GITHUB_ENV"', self.text)

    def test_adaptive_packed_publication_waits_for_compatible_apk_rollout(self):
        select = self.text.split("- name: Select fresh official snapshot and skip already published generation", 1)[1].split(
            "- name: Prove publisher draft upload and readback before bulk access", 1)[0]
        self.assertIn("PACKED_TRANSPORT_ENABLED: ${{ vars.ARIA_INDEX_PACKED_TRANSPORT_ENABLED }}", select)
        self.assertIn('if [[ "$action" == generate && "$BOOTSTRAP" != true && "$PACKED_TRANSPORT_ENABLED" != true ]]; then', select)
        self.assertIn("reason=packed_transport_rollout_gate_disabled", select)
        self.assertIn("action=skip", select)

    def test_adaptive_job_is_gated_before_checkout(self):
        job = self.text.split("  publish:\n", 1)[1].split("    steps:", 1)[0]
        self.assertIn("github.event_name == 'push' || inputs.approved_bootstrap == true", job)
        self.assertIn("github.ref == format('refs/heads/{0}', github.event.repository.default_branch)", job)
        self.assertIn("&& vars.ARIA_INDEX_PACKED_TRANSPORT_ENABLED == 'true'", job)
        self.assertLess(job.index("    if:"), job.index("    runs-on:"))

    def test_generation_refresh_cadence_respects_fourteen_day_validity(self):
        self.assertIn("- cron: '17 5 * * 1,4'", self.text)
        self.assertNotIn("- cron: '17 5 1 * *'", self.text)


if __name__ == "__main__":
    unittest.main()
