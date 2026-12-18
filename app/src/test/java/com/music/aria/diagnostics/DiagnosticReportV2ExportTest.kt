package com.music.aria.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipInputStream

class DiagnosticReportV2ExportTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun realFileStoreKeepsLegacyTxtAndAddsDeduplicatedV2OptionalJsonl() {
        val event = DiagnosticEvent(
            epochMillis = 1_700_000_000_000L,
            monotonicNanos = 123L,
            sessionId = "s1",
            level = DiagnosticLevel.ERROR,
            category = DiagnosticCategory.NETWORK,
            name = "failure_recovery",
            message = "https://private.invalid/?token=secret",
            threadName = "test",
            durationNanos = null,
            metadata = emptyMap(),
            error = null,
            sequence = 1,
        )
        val store = DiagnosticFileStore(temp.newFolder(), 1024L)
        store.appendCapture(DiagnosticFormatter.format(event))
        val export = store.createExport(
            metadataLines = listOf("build=dev"),
            recentEventLines = listOf(DiagnosticFormatter.format(event)),
            fileName = "test.txt",
            reportV2Input = DiagnosticReportV2Input(
                recentEvents = listOf(event),
                flushComplete = true,
                rejectedWrites = 0,
                evictedMemoryEvents = 0,
                ioFailures = 0,
                captureRotations = 0,
            ),
            includeJsonl = true,
        ).readText()
        assertTrue(export.contains("[metadata]"))
        assertTrue(export.contains("[persisted-capture]"))
        assertTrue(export.contains("[last-crash]"))
        assertTrue(export.contains("[report-v2]"))
        assertTrue(export.contains("unique_events=1"))
        assertTrue(export.contains("snapshot_capture_overlap=1"))
        assertTrue(export.contains("[events-jsonl-v2]"))
        assertEquals(1, export.substringAfter("[events-jsonl-v2]").lineSequence()
            .count { it.startsWith("{") })
        assertFalse(export.contains("private.invalid"))
        assertFalse(export.contains("secret"))
    }

    @Test fun realCaptureRotationCounterReflectsKnownEventsOnly() {
        val store = DiagnosticFileStore(temp.newFolder(), 10L)
        store.appendCapture("first")
        store.appendCapture("second")
        assertEquals(1L, store.captureRotationsSinceOpen)
        assertEquals(2, store.captureFiles().size)
    }

    @Test fun catalogDecisionZipPreservesOpaqueCandidateAndCoverageCounters() {
        val event = DiagnosticEvent(
            epochMillis = 1_700_000_000_000L,
            monotonicNanos = 456L,
            sessionId = "s-catalog",
            level = DiagnosticLevel.INFO,
            category = DiagnosticCategory.CATALOG,
            name = "catalog_decision_v1",
            message = null,
            threadName = "test",
            durationNanos = null,
            metadata = mapOf(
                "catalogProvider" to "ams",
                "surface" to "GENRE",
                "operation" to "style_acquisition",
                "stage" to "final-coverage",
                "reason" to "underfilled",
                "genreRef" to "opaque-genre-3",
                "candidateRef" to "opaque-candidate-7",
                "roomRef" to "opaque-room-3",
                "cursorRef" to "opaque-cursor-2",
                "nextCursorRef" to "opaque-cursor-3",
                "count_albums" to "7",
                "count_missingAlbums" to "5",
                "count_no_exact_genre" to "4",
                "count_source_rows" to "25",
                "count_excluded_rows" to "2",
                "count_parsed_rows" to "23",
                "count_new_albums" to "2",
                "count_consecutive_empty" to "2",
                "count_has_next" to "true",
                "count_songs" to "10",
            ),
            error = null,
            sequence = 7,
        )
        val line = DiagnosticFormatter.format(event)
        val store = DiagnosticFileStore(temp.newFolder(), 4096L)
        store.appendCapture(line)
        val zip = store.createZipExport(
            metadataLines = emptyList(),
            recentEventLines = listOf(line),
            fileName = "catalog.zip",
            reportV2Input = DiagnosticReportV2Input(
                recentEvents = listOf(event),
                flushComplete = true,
                rejectedWrites = 0L,
                evictedMemoryEvents = 0L,
                ioFailures = 0L,
                captureRotations = 0L,
            ),
        )
        val jsonl = ZipInputStream(zip.inputStream()).use { input ->
            var entry = input.nextEntry
            var events = ""
            while (entry != null) {
                if (entry.name == "events.jsonl") events = input.readBytes().toString(Charsets.UTF_8)
                input.closeEntry()
                entry = input.nextEntry
            }
            events
        }
        assertTrue(jsonl.contains("\"candidateRef\":\"opaque-candidate-7\""))
        assertTrue(jsonl.contains("\"roomRef\":\"opaque-room-3\""))
        assertTrue(jsonl.contains("\"cursorRef\":\"opaque-cursor-2\""))
        assertTrue(jsonl.contains("\"nextCursorRef\":\"opaque-cursor-3\""))
        assertTrue(jsonl.contains("\"count_albums\":\"7\""))
        assertTrue(jsonl.contains("\"count_missingAlbums\":\"5\""))
        assertTrue(jsonl.contains("\"count_no_exact_genre\":\"4\""))
        assertTrue(jsonl.contains("\"count_source_rows\":\"25\""))
        assertTrue(jsonl.contains("\"count_excluded_rows\":\"2\""))
        assertTrue(jsonl.contains("\"count_parsed_rows\":\"23\""))
        assertTrue(jsonl.contains("\"count_new_albums\":\"2\""))
        assertTrue(jsonl.contains("\"count_consecutive_empty\":\"2\""))
        assertTrue(jsonl.contains("\"count_has_next\":\"true\""))
        assertFalse(jsonl.contains("pl.018ddac105ed408187a8f1297570a08d"))
        assertFalse(jsonl.contains("room-456"))
    }

    @Test fun indexDiagnosticFieldsRetainOnlyTypedValues() {
        val line = "catalogProvider=musicbrainz stage=index_package entryCount=12 generation=1796170953 " +
            "packageBytes=4096 reusedShardCount=4 shardIndex=2 shardCount=12 localGeneration=none " +
            "remoteGeneration=1796170953 lastSuccessfulCheck=1800000000 " +
            "fallbackAvailable=true fallbackReason=shard_missing privatePath=/private/index.bin"
        val fields = catalogDecisionAttributes(line, "catalog_decision_v1")
        assertEquals("12", fields["entryCount"])
        assertEquals("1796170953", fields["generation"])
        assertEquals("4096", fields["packageBytes"])
        assertEquals("4", fields["reusedShardCount"])
        assertEquals("2", fields["shardIndex"])
        assertEquals("12", fields["shardCount"])
        assertEquals("none", fields["localGeneration"])
        assertEquals("1796170953", fields["remoteGeneration"])
        assertEquals("1800000000", fields["lastSuccessfulCheck"])
        assertEquals("true", fields["fallbackAvailable"])
        assertEquals("shard_missing", fields["fallbackReason"])
        assertFalse(fields.containsKey("privatePath"))
        val invalid = catalogDecisionAttributes(
            "entryCount=-1 generation=private-id fallbackAvailable=maybe fallbackReason=/private/index.bin",
            "catalog_decision_v1",
        )
        assertTrue(invalid.isEmpty())
        assertFalse(catalogDecisionAttributes(line, "metadata_http").containsKey("entryCount"))
    }

    @Test fun playlistDiscoveryOnlyExportsBoundedTypedAggregateCounts() {
        val fields = catalogDecisionAttributes(
            "publicTracks=110 completeAlbums=2 promotedRatings=8 protectedRatings=-1 " +
                "nominatedAlbums=invalid secret=private recordingId=302 score=5",
            "smart_playlist_ams_rating_discovery_v1",
        )
        assertEquals(mapOf("publicTracks" to "110", "completeAlbums" to "2", "promotedRatings" to "8"), fields)
        assertEquals(mapOf("nativeRatingRows" to "3"), catalogDecisionAttributes(
            "nativeRatingRows=3 recordingId=302 identityChecks=negative",
            "smart_playlist_ams_preview_v1",
        ))
    }

    @Test fun restoresAndZeroCandidatePlaylistOnlyExportControlledStatesAndCounts() {
        assertEquals(mapOf("stage" to "catalog_link", "catalogReason" to "no_verified_album_inventory",
            "catalogPending" to "556"), catalogDecisionAttributes(
            "stage=catalog_link catalogReason=no_verified_album_inventory catalogPending=556 artist=secret file=/private/input",
            "ratings_backup_v1",
        ))
        assertEquals(mapOf("state" to "no_candidates", "nativeRatingInputs" to "0", "matchedTracks" to "0"),
            catalogDecisionAttributes("state=no_candidates nativeRatingInputs=0 matchedTracks=0 genre=private",
                "smart_playlist_ams_preview_v1"))
        assertTrue(catalogDecisionAttributes("stage=secret catalogReason=unknown catalogPending=-1",
            "ratings_backup_v1").isEmpty())
    }

    @Test fun legacyCaptureAndCrashCannotLeakPreSanitizerSecretsInSharedTxt() {
        val store = DiagnosticFileStore(temp.newFolder(), 4096L)
        val privateId = "dd51b6f2-2a2a-4f7b-aa8f-a8aa0136a70e"
        val rawUrl = "https://private.example.test/rest/stream?token=super-private"
        store.appendCapture("legacy provider failed: $rawUrl recordingId=$privateId")
        store.writeLastCrash("fatal: Authorization: Bearer older-secret $rawUrl")
        val report = store.createExport(
            metadataLines = listOf("lastEndpoint=$rawUrl"),
            recentEventLines = listOf("legacy audio id=$privateId"),
            fileName = "privacy.txt",
            reportV2Input = DiagnosticReportV2Input(
                recentEvents = emptyList(),
                flushComplete = true,
                rejectedWrites = 0L,
                evictedMemoryEvents = 0L,
            ),
            includeJsonl = true,
        ).readText()
        assertTrue(report.contains("[persisted-capture]"))
        assertTrue(report.contains("[last-crash]"))
        assertTrue(report.contains("[report-v2]"))
        listOf("private.example.test", "super-private", privateId, "older-secret")
            .forEach { assertFalse("export leaked $it", report.contains(it)) }
        assertTrue(report.contains("<uri>"))
        assertTrue(report.contains("unparsed_legacy_capture_lines="))
    }

}
