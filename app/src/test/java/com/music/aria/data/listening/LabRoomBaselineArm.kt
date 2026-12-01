package com.music.aria.data.listening

import android.content.Context
import androidx.room.Room
import com.music.aria.data.catalog.ArtistEntity
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityRepository
import com.music.aria.data.catalog.CanonicalLibraryProviderConfigurationReader
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.catalog.CanonicalRecordingArtistGroupingRepository
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.RecordingArtistCreditEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.RoomCanonicalLibraryAvailabilityStore
import com.music.aria.data.catalog.RoomCanonicalRecordingArtistGroupingStore

/**
 * One independent, disposable production baseline arm. Only observable catalog
 * identities/credits and historical actions enter Room; no synthetic oracle or style labels.
 */
internal class LabRoomBaselineArm private constructor(
    private val catalog: CanonicalCatalogDatabase,
    private val listening: ListeningEventDatabase,
) : AutoCloseable {
    private var now = SyntheticListeningScenario.START - 1
    private var sequence = 0
    private val events = RoomListeningEventStore(
        listening.listeningEventDao(),
        clock = object : ListeningClock { override fun nowEpochMs() = now },
        idGenerator = object : ListeningIdGenerator {
            override fun nextId() = "lab-arm-${++sequence}"
        },
    )
    private val ratings = RoomRecordingRatingStore(listening.recordingRatingDao(), nowEpochMs = { now })
    private val dao = catalog.catalogDao()
    private val availability = CanonicalLibraryAvailabilityRepository(
        RoomCanonicalLibraryAvailabilityStore(dao),
        CanonicalLibraryProviderConfigurationReader { setOf(CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER) },
    )
    private val pipeline = LibraryRecommendationPipeline(
        LibraryRecommendationCandidateSource(availability),
        PersonalRanker(events, ratings, nowEpochMs = { now }),
        SessionContextReranker(events, nowEpochMs = { now }),
        ArtistAwareDiversityReranker(
            CanonicalRecordingArtistGroupingRepository(RoomCanonicalRecordingArtistGroupingStore(dao)),
        ),
    )
    private val observed = mutableListOf<LabObservation>()
    private val ratingActions = mutableListOf<LabRatingAction>()
    private var eligible = emptySet<String>()
    private var lastCutoff: Long? = null

    suspend fun rank(request: LabDecisionRequest): List<String> {
        require(request.eligible == eligible)
        require(request.cutoff >= now && (lastCutoff?.let { request.cutoff >= it } ?: true))
        require(request.observed.take(observed.size) == observed && request.observed.size >= observed.size)
        require(request.ratingActions.take(ratingActions.size) == ratingActions &&
            request.ratingActions.size >= ratingActions.size)
        val newEvents = request.observed.drop(observed.size)
        val newRatings = request.ratingActions.drop(ratingActions.size)
        require(newEvents.all {
            it.recordingId in eligible && it.startedAt >= now &&
                it.endedAt > it.startedAt && it.endedAt < request.cutoff
        })
        require(newEvents.zipWithNext().all { (a, b) -> a.endedAt < b.startedAt })
        require(newRatings.zipWithNext().all { (a, b) -> a.at <= b.at })
        require(newRatings.map { it.recordingId to it.at }.distinct().size == newRatings.size)
        require(newRatings.all { action ->
            newEvents.any { it.recordingId == action.recordingId && it.endedAt == action.at }
        })
        val byTime = newRatings.groupBy { it.at }
        for (observation in newEvents) {
            ingest(observation)
            for (action in byTime[observation.endedAt].orEmpty()) {
                if (action.value == null) ratings.clearRecordingRating(action.recordingId)
                else ratings.setRecordingRating(action.recordingId, action.value)
            }
        }
        observed.addAll(newEvents)
        ratingActions.addAll(newRatings)
        now = request.cutoff
        lastCutoff = request.cutoff
        val expected = ratingActions.associate { it.recordingId to it.value }.filterValues { it != null }
        check(ratings.ratedRecordings().associate { it.recordingId to it.value } == expected)
        val before = ratingActions.map { it.recordingId }.distinct().associateWith { ratings.ratingHistory(it) }
        val output = pipeline.rank().map { it.base.base.recordingId }
        check(output.size == eligible.size && output.toSet() == eligible)
        check(before == before.keys.associateWith { ratings.ratingHistory(it) })
        return output
    }

    private suspend fun ingest(observation: LabObservation) {
        now = observation.startedAt
        events.recordPlaybackStarted(
            PlaybackStart(
                recordingId = observation.recordingId,
                selectionIntent = if (observation.manual) SelectionIntent.MANUAL else SelectionIntent.AUTOMATIC,
                selectionOrigin = SelectionOrigin.LIBRARY,
            ),
        )
        now = observation.endedAt
        val cause = when (observation.outcome) {
            LabOutcome.COMPLETED -> PlaybackEndCause.ENDED
            LabOutcome.EARLY_SKIP, LabOutcome.LATE_SKIP -> PlaybackEndCause.NEXT
            LabOutcome.INTERRUPTED -> PlaybackEndCause.STOPPED
        }
        val end = events.recordPlaybackEnded(
            PlaybackEnd(
                recordingId = observation.recordingId,
                listenedDurationMs = observation.endedAt - observation.startedAt,
                recordingDurationMs = 180_000L,
                endCause = cause,
            ),
        )
        val expected = when (observation.outcome) {
            LabOutcome.COMPLETED -> ListeningEventType.PLAYBACK_COMPLETED
            LabOutcome.EARLY_SKIP -> ListeningEventType.PLAYBACK_SKIPPED_EARLY
            LabOutcome.LATE_SKIP -> ListeningEventType.PLAYBACK_SKIPPED_LATE
            LabOutcome.INTERRUPTED -> ListeningEventType.PLAYBACK_INTERRUPTED
        }
        check(end.type == expected && end.occurredAtEpochMs == now)
    }

    override fun close() {
        try { listening.close() } finally { catalog.close() }
    }

    companion object {
        suspend fun open(context: Context, credits: Map<String, String>): LabRoomBaselineArm {
            require(credits.isNotEmpty() && credits.all { it.key.isNotBlank() && it.value.isNotBlank() })
            val catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java)
                .allowMainThreadQueries().build()
            try {
                val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java)
                    .allowMainThreadQueries().build()
                val arm = LabRoomBaselineArm(catalog, listening)
                try {
                    arm.seed(credits)
                    return arm
                } catch (failure: Throwable) {
                    listening.close()
                    throw failure
                }
            } catch (failure: Throwable) {
                catalog.close()
                throw failure
            }
        }
    }

    private suspend fun seed(credits: Map<String, String>) {
        for (artist in credits.values.distinct().sorted()) dao.upsertArtist(ArtistEntity(artist, artist))
        for ((id, artist) in credits.toSortedMap()) {
            dao.upsertRecording(RecordingEntity(id, id, artist, 180_000L))
            dao.upsertMediaAsset(MediaAssetEntity(
                id = "asset:$id", recordingId = id,
                provider = CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER,
                sourceKey = "content://media/external/audio/$id",
                uri = "content://media/external/audio/$id",
                path = null, dateAddedSeconds = null, dateModifiedSeconds = null, artworkUri = null,
            ))
        }
        dao.upsertRecordingArtistCredits(credits.toSortedMap().map { (id, artist) ->
            RecordingArtistCreditEntity(id, 0, artist)
        })
        eligible = credits.keys.toSet()
    }
}
