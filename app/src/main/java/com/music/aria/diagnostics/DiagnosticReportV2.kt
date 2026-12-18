package com.music.aria.diagnostics

import java.time.Instant

/** Immutable point-in-time capture. Unknown counters remain unknown rather than zero. */
data class DiagnosticReportV2Input(
    val recentEvents: List<DiagnosticEvent>,
    val flushComplete: Boolean,
    val rejectedWrites: Long,
    val evictedMemoryEvents: Long,
    val ioFailures: Long? = null,
    val captureRotations: Long? = null,
    val captureEvictions: Long? = null,
)

data class DiagnosticReportEvent(
    val sessionId: String,
    val sequence: Long,
    val epochMillis: Long,
    val monotonicNanos: Long,
    val level: DiagnosticLevel,
    val category: DiagnosticCategory,
    val name: String,
    val source: String,
) {
    /** Fixed-field JSON only: no raw message, URL, track ID, exception or metadata. */
    fun toJsonLine(attributes: Map<String, String> = emptyMap()): String = buildString {
        append("{\"schema\":2")
        append(",\"session\":\"").append(jsonToken(sessionId)).append('"')
        append(",\"sequence\":").append(sequence)
        append(",\"utc\":\"").append(Instant.ofEpochMilli(epochMillis)).append('"')
        append(",\"monotonicNanos\":").append(monotonicNanos)
        append(",\"level\":\"").append(level.name.lowercase()).append('"')
        append(",\"category\":\"").append(category.name.lowercase()).append('"')
        append(",\"name\":\"").append(jsonToken(name)).append('"')
        append(",\"origin\":\"").append(source).append('"')
        if (attributes.isNotEmpty()) {
            append(",\"attributes\":{")
            attributes.entries.forEachIndexed { index, (key, value) ->
                if (index != 0) append(',')
                append('"').append(jsonToken(key)).append("\":\"").append(jsonToken(value)).append('"')
            }
            append('}')
        }
        append('}')
    }
}

data class DiagnosticReportV2(
    val events: List<DiagnosticReportEvent>,
    val overlapCount: Int,
    val legacyCaptureLines: Int,
    val integrityStatus: String,
    val rejectedWrites: Long,
    val evictedMemoryEvents: Long,
    val ioFailures: Long?,
    val captureRotations: Long?,
    val captureEvictions: Long? = null,
) {
    val incidentCount: Int get() = events.count { it.level == DiagnosticLevel.WARN || it.level == DiagnosticLevel.ERROR }

    fun toHumanText(): String = buildString {
        appendLine("schema=v2")
        appendLine("integrity=" + integrityStatus)
        appendLine("unique_events=" + events.size)
        appendLine("incident_count=" + incidentCount)
        appendLine("snapshot_capture_overlap=" + overlapCount)
        appendLine("unparsed_legacy_capture_lines=" + legacyCaptureLines)
        appendLine("writer_rejected=" + rejectedWrites)
        appendLine("ring_evictions=" + evictedMemoryEvents)
        appendLine("io_failures=" + (ioFailures?.toString() ?: "unknown"))
        appendLine("capture_rotations=" + (captureRotations?.toString() ?: "unknown"))
        appendLine("capture_evictions=" + (captureEvictions?.toString() ?: "unknown"))
        appendLine("note=historical capture loss before process start is unknown")
    }

    fun toJsonl(): String = events.joinToString("\n", postfix = if (events.isEmpty()) "" else "\n") {
        it.toJsonLine()
    }

    companion object {
        /** Safe only for bounded, already captured snapshots; does not read the filesystem. */
        fun build(input: DiagnosticReportV2Input, captureLines: List<String>): DiagnosticReportV2 {
            val dedup = linkedMapOf<Pair<String, Long>, DiagnosticReportEvent>()
            var overlap = 0
            var legacy = 0
            var unknownSequence = -1L
            captureLines.forEach { line ->
                val parsed = parseCapture(line)
                if (parsed == null) {
                    legacy++
                } else {
                    val key = parsed.sessionId to parsed.sequence
                    if (dedup.containsKey(key)) overlap++ else dedup[key] = parsed
                }
            }
            input.recentEvents.forEach { event ->
                val key = event.sessionId to if (event.sequence > 0L) event.sequence else unknownSequence--
                if (dedup.containsKey(key)) {
                    overlap++
                } else {
                    dedup[key] = DiagnosticReportEvent(
                        sessionId = event.sessionId,
                        sequence = event.sequence,
                        epochMillis = event.epochMillis,
                        monotonicNanos = event.monotonicNanos,
                        level = event.level,
                        category = event.category,
                        name = event.name,
                        source = "memory",
                    )
                }
            }
            return DiagnosticReportV2(
                events = dedup.values.sortedWith(
                    compareBy<DiagnosticReportEvent> { it.sessionId }
                        .thenBy { it.sequence }
                        .thenBy { it.monotonicNanos },
                ),
                overlapCount = overlap,
                legacyCaptureLines = legacy,
                integrityStatus = when {
                    !input.flushComplete -> "partial_flush_timeout"
                    input.rejectedWrites > 0L || input.evictedMemoryEvents > 0L ||
                        (input.ioFailures ?: 0L) > 0L || (input.captureEvictions ?: 0L) > 0L -> "partial_known_losses"
                    else -> "complete"
                },
                rejectedWrites = input.rejectedWrites,
                evictedMemoryEvents = input.evictedMemoryEvents,
                ioFailures = input.ioFailures,
                captureRotations = input.captureRotations,
                captureEvictions = input.captureEvictions,
            )
        }

        private val captureHeader = Regex(
            """^schema=v2 utc=(\S+) seq=(\d+) mono_ns=(\d+) (DEBUG|INFO|WARN|ERROR) (APP|STARTUP|PLAYER|UI|CATALOG|NETWORK|DATABASE|OTHER) (\S+)""",
        )
        private val captureSession = Regex("""(?:^|\s)session=(\S+)""")

        internal fun parseCapture(line: String): DiagnosticReportEvent? {
            val header = captureHeader.find(line) ?: return null
            val session = captureSession.find(line)?.groupValues?.get(1) ?: return null
            val time = runCatching { Instant.parse(header.groupValues[1]).toEpochMilli() }.getOrNull() ?: return null
            val seq = header.groupValues[2].toLongOrNull() ?: return null
            val mono = header.groupValues[3].toLongOrNull() ?: return null
            if (seq <= 0L || mono < 0L) return null
            return DiagnosticReportEvent(
                sessionId = session,
                sequence = seq,
                epochMillis = time,
                monotonicNanos = mono,
                level = DiagnosticLevel.valueOf(header.groupValues[4]),
                category = DiagnosticCategory.valueOf(header.groupValues[5]),
                name = header.groupValues[6],
                source = "capture",
            )
        }
    }
}

/** Keep JSONL token fields finite and printable; never emit arbitrary log payloads. */
private fun jsonToken(value: String): String = DiagnosticSanitizer.freeText(value.take(256))
    .filter { it.code in 32..126 }
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

/** Only the typed catalog diagnostic contract is projected; never parse arbitrary legacy fields. */
private val catalogAttributeKeys = setOf("catalogFlow", "catalogProvider", "surface", "operation", "stage",
        "reason", "inputCount", "outputCount", "role", "cards", "artworkDeclared", "genreLabel",
        "nativeDestination", "position", "genreRef", "imageRef", "durationMs",
        "dataSource", "unavailableLookups", "rejectedEvidence", "cardRef", "shelfRef",
        "cardOccurrences", "expanded", "loadingMore", "candidateRef", "snapshotCandidates", "lookupBudget", "targetCount",
        "parentCatalogFlow", "snapshotRef", "moduleCount", "pendingCount", "rejectedCount", "pageCount",
        "declaredImageRef", "imageRequestRef", "roomRef", "cursorRef", "nextCursorRef", "layout", "limit", "offset", "sourceTotal", "nextOffset", "hasNext",
        "parsedRows", "selectedRows", "attempts", "roomKind", "unresolvedReferences", "distinctCandidates", "roomFailures", "range", "fromCache", "evidenceKnown", "evidenceUnknown", "httpStatus", "count_requested")
// These fields are emitted by the installed-index package/manifest trace.
// Keep numeric fields typed and bounded; never project raw file paths or IDs.
private val indexNumericKeys = setOf("entryCount", "generation", "packageBytes",
    "reusedShardCount", "shardIndex", "shardCount", "localGeneration",
    "remoteGeneration", "lastSuccessfulCheck")
private val indexFallbackReasons = setOf("manifest_missing_or_unreadable", "signature_missing_or_unreadable",
    "signature_manifest_or_floor_rejected", "generation_mismatch", "entry_count_mismatch",
    "package_size_limit", "shard_missing", "shard_size_mismatch")
private val httpAttributeKeys = setOf("provider", "endpoint", "outcome", "httpStatus", "failureKind", "duration", "catalogFlow", "parentCatalogFlow", "genreRef", "genreLabel")
private val frameAttributeKeys = setOf("context", "frames", "overBudget", "overBudgetPercent", "p50Ms", "p90Ms", "p95Ms", "p99Ms", "maxMs", "over33Ms", "over50Ms", "over100Ms", "over250Ms", "over500Ms", "refreshRateHz", "frameBudgetMs")
private val stallAttributeKeys = setOf("severity", "duration")
private const val AMS_RATING_PROJECTION_EVENT = "ams_prepared_rating_projection_v1"
private val amsRatingProjectionSurfaces = setOf("search", "detail", "artist", "album", "player")
private val amsRatingProjectionStates = setOf(
    "projection_started", "projection_complete", "prepared_query_failed", "explicit_query_failed",
    "identity_resolution_failed",
)
private val amsRatingProjectionCounts = setOf(
    "inputRows", "distinctReferences", "localResolved", "preparedCandidates", "projectedStarRows",
    "preparedMatched", "conflictingReference", "nonAmsReference", "missingArtist", "missingAlbum",
    "invalidMetadata", "noPreparedTriplet", "trackPositionConflict", "discPositionConflict",
    "ambiguousSourcePaths", "ambiguousCatalogRows", "identityUnavailable", "identityConflict",
    "explicitRatingOrClear", "verifiedReleaseAliases", "releaseAliasFolders", "releaseAliasReady",
    "releaseAliasEligible", "releaseAliasQueryFailed", "albumProofClaims", "albumProofConsidered", "albumProofVerified",
    "releaseAliasVocalFolders", "releaseAliasVocalStars", "releaseAliasIndividualStars",
)
private val amsPlaylistRatingCounts = mapOf(
    "smart_playlist_ams_rating_discovery_v1" to setOf(
        "publicTracks", "nominatedAlbums", "completeAlbums", "promotedRatings", "protectedRatings",
    ),
    "smart_playlist_ams_preview_v1" to setOf("cachedTracks", "identityChecks", "nativeRatingRows",
        "nativeRatingInputs", "metadataRequested", "metadataReturned", "matchedTracks"),
    "ratings_backup_v1" to setOf("catalogLinked", "catalogProtected", "catalogPending",
        "catalogPreviouslyResolved", "admittedAlbums", "ratingsCatalogLinked", "ratingsCatalogProtected",
        "ratingsCatalogPending", "ratingsCatalogPreviouslyResolved", "catalogGroupsSearched",
        "catalogGroupsChecked", "catalogGroupsTotal"),
)
private val amsPlaylistEvaluationStates = setOf("started", "no_candidates", "no_matches", "evaluated", "source",
    "budget", "cross_source_reference", "listening_sort")
private val amsRestoreCatalogReasons = setOf("already_processed", "no_pending_in_restore",
    "restore_evidence_limit", "source_not_admitted", "source_changed", "catalog_evidence_limit",
    "no_verified_album_inventory", "linked", "protected", "no_unique_verified_match", "proof_unavailable")

private val amsOnlineRestoreReasons = setOf("no_verified_album_hints", "restore_evidence_limit",
    "source_not_admitted", "source_changed", "catalog_evidence_limit", "already_processed",
    "provider_stopped", "session_timeout", "session_budget", "completed", "proof_unavailable", "user_stopped",
    "offline", "rate_limited", "exchange_budget")
private val amsRatingProjectionRef = Regex("run_[0-9a-f]{12}")

private val typedAttributePattern = Regex("""(?:^|\s)([A-Za-z][A-Za-z0-9_]{0,40})=([A-Za-z0-9_./:-]{1,128})(?=\s|$)""")
internal fun catalogDecisionAttributes(line: String, eventName: String): Map<String, String> {
    amsPlaylistRatingCounts[eventName]?.let { keys ->
        return typedAttributePattern.findAll(line).mapNotNull { field ->
            val key = field.groupValues[1]
            val value = field.groupValues[2]
            val allowed = (key in keys && value.toIntOrNull()?.let { it >= 0 } == true) ||
                (eventName == "smart_playlist_ams_preview_v1" && key == "state" && value in amsPlaylistEvaluationStates) ||
                (eventName == "ratings_backup_v1" && ((key == "catalogReason" && value in amsRestoreCatalogReasons) ||
                    (key == "onlineReason" && value in amsOnlineRestoreReasons) ||
                    (key == "stage" && value in setOf("catalog_link", "catalog_online_link", "restore_complete"))))
            if (allowed) key to value else null
        }.toMap()
    }
    if (eventName == AMS_RATING_PROJECTION_EVENT) {
        // Keep only exact metric names and finite controlled values. Neither
        // the catalog key nor the private backup evidence is exportable here.
        return typedAttributePattern.findAll(line).mapNotNull { field ->
            val key = field.groupValues[1]
            val value = field.groupValues[2]
            val allowed = when (key) {
                "projectionRef" -> amsRatingProjectionRef.matches(value)
                "surface" -> value in amsRatingProjectionSurfaces
                "state" -> value in amsRatingProjectionStates
                in amsRatingProjectionCounts -> value.toIntOrNull()?.let { it >= 0 } == true
                else -> false
            }
            if (allowed) key to value else null
        }.toMap()
    }
    val keys = when (eventName) {
        "catalog_decision_v1" -> catalogAttributeKeys
        "metadata_http" -> httpAttributeKeys
        "runtime_frame_window" -> frameAttributeKeys
        "main_thread_stall" -> stallAttributeKeys
        else -> return emptyMap()
    }
    return typedAttributePattern.findAll(line).mapNotNull { match ->
            val key = match.groupValues[1]
            val value = match.groupValues[2]
            val indexField = eventName == "catalog_decision_v1" && when {
                key in indexNumericKeys -> value.toLongOrNull()?.let { it >= 0L } == true ||
                    (key in setOf("localGeneration", "remoteGeneration") && value == "none")
                key == "fallbackAvailable" -> value == "true" || value == "false"
                key == "fallbackReason" -> value in indexFallbackReasons
                else -> false
            }
            if (key in keys || indexField || (eventName == "catalog_decision_v1" && key.startsWith("count_") &&
                (value.toLongOrNull() != null || value == "true" || value == "false" || key == "count_reason" || key == "count_read"))) key to value else null
        }.toMap()
}
