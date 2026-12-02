package com.music.aria.data.listening

/**
 * One synthetic listener and one deliberately sparse personal library.
 * This is a positive-control stress fixture, not a population or satisfaction model.
 */
internal data class LabPersonalSparseLibraryFixture(
    val version: Int,
    val tracks: List<LabTrack>,
    val credits: Map<String, String>,
    val metadata: Map<String, MusicSemanticEvidence>,
    val history: List<LabObservation>,
    val ratings: List<LabRatingAction>,
    val replayStart: Long,
    val replayEndExclusive: Long,
    val seedRecordingIds: Set<String>,
    val targetRecordingIds: Set<String>,
)

internal fun labPersonalSparseLibraryFixtureV1(): LabPersonalSparseLibraryFixture {
    val positiveDonors = listOf(
        "a-positive-old-1", "a-positive-old-2",
        "a-positive-recent-1", "a-positive-recent-2",
    )
    val negativeDonors = listOf(
        "b-negative-old-1", "b-negative-old-2",
        "b-negative-recent-1", "b-negative-recent-2",
    )
    val targets = (0 until 4).map { "z-target-${it.toString().padStart(4, '0')}" }
    val negativeControls = (0 until 128).map { "n-negative-${it.toString().padStart(4, '0')}" }
    val knownIds = (positiveDonors + negativeDonors + targets + negativeControls).toSet()
    val unknownIds = (0 until (4096 - knownIds.size)).map {
        "m-unknown-${it.toString().padStart(4, '0')}"
    }
    val positiveIds = (positiveDonors + targets).toSet()
    val negativeIds = (negativeDonors + negativeControls).toSet()
    val tracks = (knownIds.toList() + unknownIds).map { id ->
        val style = when {
            id in positiveIds -> 0
            id in negativeIds -> 1
            else -> 2
        }
        LabTrack(id, "artist:$id", style, "release:$id")
    }
    val credits = tracks.associate { it.recordingId to it.artistId }
    val metadata = tracks.filter { it.recordingId in knownIds }
        .associate { it.recordingId to labSemanticEvidence(it) }

    val day = SyntheticListeningScenario.DAY
    val replayStart = SyntheticListeningScenario.END + 14 * day
    val seedRows = listOf(
        Triple(positiveDonors[0], replayStart - 20 * day, 5.0),
        Triple(positiveDonors[1], replayStart - 19 * day, 5.0),
        Triple(negativeDonors[0], replayStart - 18 * day, 1.0),
        Triple(negativeDonors[1], replayStart - 17 * day, 1.0),
        Triple(positiveDonors[2], replayStart - 3 * day, 5.0),
        Triple(positiveDonors[3], replayStart - 2 * day, 5.0),
        Triple(negativeDonors[2], replayStart - day, 1.0),
        Triple(negativeDonors[3], replayStart - day / 2, 1.0),
    )
    val seedHistory = seedRows.map { (id, endedAt, _) ->
        LabObservation(id, endedAt - 180_000L, endedAt, manual = false, LabOutcome.COMPLETED)
    }
    val targetHistory = targets.mapIndexed { index, id ->
        val startedAt = replayStart + index * 12L * 60L * 60L * 1_000L
        LabObservation(id, startedAt, startedAt + 180_000L, manual = true, LabOutcome.COMPLETED)
    }
    return LabPersonalSparseLibraryFixture(
        version = 1,
        tracks = tracks,
        credits = credits,
        metadata = metadata,
        history = seedHistory + targetHistory,
        ratings = seedRows.map { (id, endedAt, stars) -> LabRatingAction(id, endedAt, stars) },
        replayStart = replayStart,
        replayEndExclusive = replayStart + 3 * day,
        seedRecordingIds = (positiveDonors + negativeDonors).toSet(),
        targetRecordingIds = targets.toSet(),
    )
}
