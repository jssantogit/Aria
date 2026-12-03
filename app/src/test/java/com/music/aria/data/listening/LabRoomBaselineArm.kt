package com.music.aria.data.listening

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.music.aria.data.catalog.ArtistEntity
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLibraryAvailabilityRepository
import com.music.aria.data.catalog.CanonicalLibraryProviderConfigurationReader
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.catalog.CanonicalRecordingArtistGroupingRepository
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.MediaAssetTagsEntity
import org.json.JSONArray
import com.music.aria.data.catalog.RecordingArtistCreditEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.ReleaseEntity
import com.music.aria.data.catalog.ReleaseTrackEntity
import com.music.aria.data.catalog.RoomCanonicalLibraryAvailabilityStore
import com.music.aria.data.catalog.RoomCanonicalRecordingArtistGroupingStore

internal enum class LabRoomPolicy { PRODUCTION_BASELINE, NATIVE_STARS, NATIVE_STARS_WITH_RELATIONSHIPS, NATIVE_STARS_WITH_TASTE_PROFILES, PRODUCTION_WITH_TASTE_PROFILES, PRODUCTION_WITH_INDEPENDENT_TASTE_PROFILES, PRODUCTION_WITH_STREAMING_TASTE_PROFILES, PRODUCTION_WITH_CORROBORATED_TASTE_PROFILES, PRODUCTION_WITH_CONSENSUS_TASTE_PROFILES, PRODUCTION_WITH_COLLABORATIVE_FACTORS, PRODUCTION_WITH_TEMPORAL_FACTORS, PRODUCTION_WITH_SUPPORT_WEIGHTED_TEMPORAL_FACTORS, PRODUCTION_WITH_COLD_ITEM_PRIOR, PRODUCTION_WITH_PERSONAL_CONTENT, PRODUCTION_WITH_PERSONAL_AGGREGATES }

/**
 * One independent, disposable production baseline arm. Only observable catalog
 * identities/credits, optional observable synthetic metadata and historical actions enter Room; no latent oracle.
 */
internal class LabRoomBaselineArm private constructor(
    private val catalog: CanonicalCatalogDatabase,
    private val listening: ListeningEventDatabase,
    private val policyMode: LabRoomPolicy,
    private val catalogProvider: String,
    private val hasSecondaryCopies: Boolean,
    private val factorModel: LabLatentFactorModel?,
    private val projectedFactors: Map<String, List<Double>>,
    private val rotateExposureArtist: Boolean,
    private val supplementManualCompletion: Boolean,
    private val recoverPersonalSession: Boolean,
    private val captureDiscoveryLane: Boolean,
    private val useManualContext: Boolean,
    private val personalReservePerPolarity: Int,
    private val onPersonalMetadataBatch: (List<String>) -> Unit,
    private val excludedDiscoveryIds: () -> Set<String> = { emptySet() },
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
        CanonicalLibraryProviderConfigurationReader {
            if (hasSecondaryCopies) setOf(catalogProvider, "opensubsonic:lab-secondary") else setOf(catalogProvider)
        },
    )
    private val observed = mutableListOf<LabObservation>()
    private val ratingActions = mutableListOf<LabRatingAction>()
    private val pipeline = LibraryRecommendationPipeline(
        LibraryRecommendationCandidateSource(availability),
        PersonalRanker(events, ratings, nowEpochMs = { now }),
        SessionContextReranker(events, nowEpochMs = { now }),
        ArtistAwareDiversityReranker(
            CanonicalRecordingArtistGroupingRepository(RoomCanonicalRecordingArtistGroupingStore(dao)),
        ),
        experimentalPersonalReranker = when (policyMode) {
            LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES -> LabPersonalAggregateReranker(
                readPlan = { ids, cutoff -> LabPersonalAggregateReader(listening,
                    reservePerPolarity = personalReservePerPolarity,
                    artistIds = { credits.toMap() }).read(ids, cutoff) },
                now = { now },
                contextHistory = if (useManualContext) ({ observed.toList() }) else null,
                onContextDiagnostics = { metrics ->
                    if (metrics.supportedCandidates > 0) personalContextSupportedDecisions++
                    if (metrics.scoreChangedCandidates > 0) personalContextScoreChangedDecisions++
                    if (metrics.rankingChanged) personalContextOrderChangedDecisions++
                },
                artistIds = { credits.toMap() },
                openScope = {
                    MusicSemanticEvidenceReader(availability).openReadScope(conservativeCopies = true)?.let { delegate ->
                        object : MusicSemanticReadScope {
                            override fun isCurrent() = delegate.isCurrent()
                            override suspend fun read(recordingIds: List<String>): Map<String, MusicSemanticEvidence> {
                                val rows = delegate.read(recordingIds)
                                onPersonalMetadataBatch(recordingIds.toList())
                                return rows
                            }
                        }
                    }
                },
            )
            LabRoomPolicy.PRODUCTION_WITH_PERSONAL_CONTENT -> LabPersonalContentReranker(
                history = { observed.toList() to ratingActions.toList() }, now = { now },
                openScope = { MusicSemanticEvidenceReader(availability).openReadScope(conservativeCopies = true) },
                artistIds = { credits.toMap() },
            )
            LabRoomPolicy.PRODUCTION_WITH_TASTE_PROFILES,
            LabRoomPolicy.PRODUCTION_WITH_INDEPENDENT_TASTE_PROFILES ->
                ExperimentalMusicTasteReranker(readSnapshot = { ids ->
                    RoomMusicTasteSnapshotReader(listening, MusicSemanticEvidenceReader(availability)).read(ids, now)
                }, excludeOwnContribution = policyMode == LabRoomPolicy.PRODUCTION_WITH_INDEPENDENT_TASTE_PROFILES)
            LabRoomPolicy.PRODUCTION_WITH_STREAMING_TASTE_PROFILES,
            LabRoomPolicy.PRODUCTION_WITH_CORROBORATED_TASTE_PROFILES,
            LabRoomPolicy.PRODUCTION_WITH_CONSENSUS_TASTE_PROFILES ->
                StreamingMusicTasteReranker(
                    readPlan = { ids -> RoomMusicTasteSeedPlanReader(listening).read(ids, now) },
                    openScope = { MusicSemanticEvidenceReader(availability).openReadScope(
                        conservativeCopies = policyMode == LabRoomPolicy.PRODUCTION_WITH_CONSENSUS_TASTE_PROFILES) },
                    guard = if (policyMode == LabRoomPolicy.PRODUCTION_WITH_CORROBORATED_TASTE_PROFILES)
                        MusicTasteMatchGuard(2, 2) else MusicTasteMatchGuard(),
                )
            LabRoomPolicy.PRODUCTION_WITH_COLLABORATIVE_FACTORS,
            LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS,
            LabRoomPolicy.PRODUCTION_WITH_SUPPORT_WEIGHTED_TEMPORAL_FACTORS,
            LabRoomPolicy.PRODUCTION_WITH_COLD_ITEM_PRIOR -> LabCollaborativeReranker(
                requireNotNull(factorModel), policyMode != LabRoomPolicy.PRODUCTION_WITH_COLLABORATIVE_FACTORS,
                history = { LabCollaborativeHistory("evaluation", observed.toList(), ratingActions.toList()) },
                now = { now },
                temporalPolicy = LabTemporalFactorPolicy(supportWeighted =
                    policyMode == LabRoomPolicy.PRODUCTION_WITH_SUPPORT_WEIGHTED_TEMPORAL_FACTORS,
                    supplementManualCompletion = supplementManualCompletion),
                openColdScope = if (policyMode == LabRoomPolicy.PRODUCTION_WITH_COLD_ITEM_PRIOR)
                    ({ MusicSemanticEvidenceReader(availability).openReadScope(conservativeCopies = true) }) else null,
                projectedFactors = projectedFactors,
            )
            else -> null
        },
    )
    private val entityActions = mutableListOf<LabEntityRatingAction>()
    private val entityDao = listening.canonicalEntityRatingDao()
    private var credits = emptyMap<String, String>()
    private var releases = emptyMap<String, String>()
    private var eligible = emptySet<String>()
    private var lastCutoff: Long? = null
    var personalContextSupportedDecisions: Int = 0
        private set
    var personalContextScoreChangedDecisions: Int = 0
        private set
    var personalContextOrderChangedDecisions: Int = 0
        private set
    var personalRecoveryPromotions: Int = 0
        private set
    var personalDiscoveryLane: List<String> = emptyList()
        private set
    var personalDiscoveryPriority: List<String> = emptyList()
        private set
    var personalDiscoveryOpportunity: LabPersonalOpportunity? = null
        private set

    suspend fun rank(request: LabDecisionRequest): List<String> {
        require(request.eligible == eligible)
        require(request.cutoff >= now && (lastCutoff?.let { request.cutoff >= it } ?: true))
        require(request.observed.take(observed.size) == observed && request.observed.size >= observed.size)
        require(request.ratingActions.take(ratingActions.size) == ratingActions &&
            request.ratingActions.size >= ratingActions.size)
        require(request.entityRatingActions.size >= entityActions.size &&
            request.entityRatingActions.take(entityActions.size) == entityActions)
        val newEntities = request.entityRatingActions.drop(entityActions.size)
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
        require(newEntities.zipWithNext().all { (a, b) -> a.at <= b.at })
        require(newEntities.map { Triple(it.kind, it.entityId, it.at) }.distinct().size == newEntities.size)
        require(newEntities.all { action ->
            val member = if (action.kind == LabEntityKind.ARTIST) credits[action.recordingId]
                else releases[action.recordingId]
            member == action.entityId && newEvents.any {
                it.recordingId == action.recordingId && it.endedAt == action.at
            }
        })
        val entitiesByTime = newEntities.groupBy { it.at }
        val byTime = newRatings.groupBy { it.at }
        for (observation in newEvents) {
            ingest(observation)
            for (action in byTime[observation.endedAt].orEmpty()) {
                if (action.value == null) ratings.clearRecordingRating(action.recordingId)
                else ratings.setRecordingRating(action.recordingId, action.value)
            }
            for (action in entitiesByTime[observation.endedAt].orEmpty()) {
                if (action.value == null) entityDao.clear(action.kind.name, action.entityId)
                else entityDao.upsert(CanonicalEntityRatingEntity(action.kind.name, action.entityId, action.value, now))
            }
        }
        observed.addAll(newEvents)
        ratingActions.addAll(newRatings)
        entityActions.addAll(newEntities)
        now = request.cutoff
        lastCutoff = request.cutoff
        val expected = ratingActions.associate { it.recordingId to it.value }.filterValues { it != null }
        check(ratings.ratedRecordings().associate { it.recordingId to it.value } == expected)
        val before = ratingActions.map { it.recordingId }.distinct().associateWith { ratings.ratingHistory(it) }
        val entityState = entityActions.associate { (it.kind to it.entityId) to it }
        suspend fun verifyEntityState() {
            for ((key, action) in entityState) {
                val expectedRow = action.value?.let { CanonicalEntityRatingEntity(key.first.name, key.second, it, action.at) }
                check(entityDao.current(key.first.name, key.second) == expectedRow)
            }
        }
        verifyEntityState()
        val output = when (policyMode) {
            LabRoomPolicy.PRODUCTION_BASELINE, LabRoomPolicy.PRODUCTION_WITH_TASTE_PROFILES,
            LabRoomPolicy.PRODUCTION_WITH_INDEPENDENT_TASTE_PROFILES,
            LabRoomPolicy.PRODUCTION_WITH_STREAMING_TASTE_PROFILES,
            LabRoomPolicy.PRODUCTION_WITH_CORROBORATED_TASTE_PROFILES,
            LabRoomPolicy.PRODUCTION_WITH_CONSENSUS_TASTE_PROFILES,
            LabRoomPolicy.PRODUCTION_WITH_COLLABORATIVE_FACTORS,
            LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS,
            LabRoomPolicy.PRODUCTION_WITH_SUPPORT_WEIGHTED_TEMPORAL_FACTORS,
            LabRoomPolicy.PRODUCTION_WITH_COLD_ITEM_PRIOR,
            LabRoomPolicy.PRODUCTION_WITH_PERSONAL_CONTENT,
            LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES ->
                pipeline.rank().let { ranked ->
                    if (captureDiscoveryLane) {
                        val discoveryCandidates = ranked.map { row ->
                        val base = row.base.base
                        val behavior = base.features.behaviorSummary
                        LabPersonalDiscoveryCandidate(base.recordingId, behavior.starts > 0L ||
                            behavior.completions > 0L || behavior.earlySkips > 0L || behavior.lateSkips > 0L ||
                            behavior.interruptions > 0L, base.features.explicitRating, base.components.tasteProfileAdjustment)
                        }
                        personalDiscoveryLane = labPersonalDiscoveryLane(discoveryCandidates)
                        personalDiscoveryPriority = labPersonalDiscoveryPriority(discoveryCandidates)
                        personalDiscoveryOpportunity = labPersonalDiscoveryOpportunity(
                            ranked.zip(discoveryCandidates).map { (row, candidate) ->
                                LabPersonalOpportunityCandidate(candidate.recordingId, candidate.observed,
                                    candidate.stars, candidate.personalAdjustment, row.finalScore)
                            },
                            excludedRecordingIds = excludedDiscoveryIds(),
                        )
                    }
                    if (recoverPersonalSession) LabPersonalRecovery.reorder(ranked.map { candidate ->
                        val base = candidate.base.base
                        val behavior = base.features.behaviorSummary
                        LabPersonalRecoveryCandidate(base.recordingId, candidate.finalScore, base.features.explicitRating,
                            behavior.earlySkips > behavior.lateSkips + behavior.completions)
                    }, credits, observed, now).also { reordered ->
                        if (reordered != ranked.map { it.base.base.recordingId }) personalRecoveryPromotions++
                    }
                    else if (!rotateExposureArtist) ranked.map { it.base.base.recordingId }
                    else LabExposureRotation.reorder(ranked.map { candidate ->
                        val base = candidate.base.base
                        val behavior = base.features.behaviorSummary
                        LabExposureRotationCandidate(base.recordingId, candidate.finalScore, base.features.explicitRating,
                            behavior.earlySkips > behavior.lateSkips + behavior.completions)
                    }, credits, observed, now)
                }
            LabRoomPolicy.NATIVE_STARS, LabRoomPolicy.NATIVE_STARS_WITH_RELATIONSHIPS -> rankNativeStars()
            LabRoomPolicy.NATIVE_STARS_WITH_TASTE_PROFILES -> rankWithTasteProfiles(request.cutoff)
        }
        verifyEntityState()
        check(output.size == eligible.size && output.toSet() == eligible)
        check(before == before.keys.associateWith { ratings.ratingHistory(it) })
        return output
    }

    /** Isolated ablation: same direct star policy, with or without relationship evidence. */
    private suspend fun rankNativeStars(): List<String> {
        val ids = eligible.sorted()
        val evidence = RoomRecommendationEvidenceReader(listening).read(ids, recentEventLimit = 1)
        val signals = evidence.mapValues { it.value.rating }
        val ratingPolicy = PersonalRankerPolicy()
        if (policyMode == LabRoomPolicy.NATIVE_STARS) return ids.sortedWith(
            compareByDescending<String> { ratingPolicy.explicitPreference(signals[it]?.currentRating) }.thenBy { it },
        )
        val identity = RoomMusicIdentityEvidenceReader(catalog).read(ids)
        check(identity.keys == eligible)
        val related = RoomMusicEntityPreferenceReader(listening).read(identity.values.flatMap { it.keys() }.toSet())
        val neighbors = MusicIdentityNeighborhood(identity, signals)
        val prior = MusicRelationshipPrior(ratingPolicy)
        val scores = ids.associateWith { id ->
            val row = identity.getValue(id)
            val signal = signals.getValue(id)
            val extra = prior.score(row.attachPreferences(signal, related), neighbors.evidence(row))
            ratingPolicy.explicitPreference(signal.currentRating) + extra.adjustment
        }
        return ids.sortedWith(compareByDescending<String> { scores.getValue(it) }.thenBy { it })
    }

    private suspend fun rankWithTasteProfiles(cutoff: Long): List<String> {
        val ids = eligible.sorted()
        val snapshot = RoomMusicTasteSnapshotReader(listening, MusicSemanticEvidenceReader(availability))
            .read(ids, cutoff)
        val builder = MusicTasteProfileBuilder()
        val scorer = MusicTasteProfileScorer()
        val policy = PersonalRankerPolicy()
        val scores = ids.associateWith { id ->
            val direct = snapshot.directRatings[id]?.stars
            val affinity = builder.match(snapshot.semanticEvidence.getValue(id), snapshot.profiles.profiles)
            policy.explicitPreference(direct) + scorer.score(affinity, direct).adjustment
        }
        return ids.sortedWith(compareByDescending<String> { scores.getValue(it) }.thenBy { it })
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
        suspend fun open(
            context: Context,
            credits: Map<String, String>,
            releases: Map<String, String> = emptyMap(),
            policyMode: LabRoomPolicy = LabRoomPolicy.PRODUCTION_BASELINE,
            metadata: Map<String, MusicSemanticEvidence> = emptyMap(),
            secondaryMetadata: Map<String, MusicSemanticEvidence> = emptyMap(),
            factorModel: LabLatentFactorModel? = null,
            projectedFactors: Map<String, List<Double>> = emptyMap(),
            rotateExposureArtist: Boolean = false,
            supplementManualCompletion: Boolean = false,
            recoverPersonalSession: Boolean = false,
            captureDiscoveryLane: Boolean = false,
            useManualContext: Boolean = false,
            personalReservePerPolarity: Int = 0,
            onPersonalMetadataBatch: (List<String>) -> Unit = {},
            excludedDiscoveryIds: () -> Set<String> = { emptySet() },
        ): LabRoomBaselineArm {
            require(credits.isNotEmpty() && credits.all { it.key.isNotBlank() && it.value.isNotBlank() })
            require(releases.all { it.key in credits && it.value.isNotBlank() })
            require(metadata.all { (id, value) -> id in credits && value.recordingId == id })
            require(secondaryMetadata.all { (id, value) -> id in credits && value.recordingId == id })
            require(secondaryMetadata.isEmpty() || metadata.isNotEmpty())
            val needsFactors = policyMode == LabRoomPolicy.PRODUCTION_WITH_COLLABORATIVE_FACTORS ||
                policyMode == LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS ||
                policyMode == LabRoomPolicy.PRODUCTION_WITH_SUPPORT_WEIGHTED_TEMPORAL_FACTORS ||
                policyMode == LabRoomPolicy.PRODUCTION_WITH_COLD_ITEM_PRIOR
            require(needsFactors == (factorModel != null))
            require(factorModel == null || factorModel.itemFactors.keys.all { it in credits })
            require(projectedFactors.isEmpty() || (policyMode == LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS &&
                factorModel != null && projectedFactors.keys.all { it in credits && it !in factorModel.itemFactors }))
            require(!rotateExposureArtist || (policyMode == LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS && projectedFactors.isEmpty()))
            require(!supplementManualCompletion || (policyMode == LabRoomPolicy.PRODUCTION_WITH_TEMPORAL_FACTORS &&
                !rotateExposureArtist && projectedFactors.isEmpty()))
            require(!recoverPersonalSession || (policyMode == LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES &&
                !rotateExposureArtist && !supplementManualCompletion && projectedFactors.isEmpty()))
            require(!captureDiscoveryLane || (policyMode == LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES && !recoverPersonalSession))
            require(!useManualContext || (policyMode == LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES &&
                !recoverPersonalSession && !captureDiscoveryLane))
            require(personalReservePerPolarity in 0..2)
            require(personalReservePerPolarity == 0 || (policyMode == LabRoomPolicy.PRODUCTION_WITH_PERSONAL_AGGREGATES &&
                !recoverPersonalSession && !captureDiscoveryLane && !useManualContext))
            val provider = if (metadata.isEmpty()) CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER
                else "opensubsonic:lab"
            val catalog = Room.inMemoryDatabaseBuilder(context, CanonicalCatalogDatabase::class.java)
                .allowMainThreadQueries().build()
            try {
                val listening = Room.inMemoryDatabaseBuilder(context, ListeningEventDatabase::class.java)
                    .allowMainThreadQueries().build()
                val arm = LabRoomBaselineArm(catalog, listening, policyMode, provider, secondaryMetadata.isNotEmpty(), factorModel,
                    projectedFactors.mapValues { it.value.toList() }, rotateExposureArtist, supplementManualCompletion,
                    recoverPersonalSession, captureDiscoveryLane, useManualContext, personalReservePerPolarity,
                    onPersonalMetadataBatch, excludedDiscoveryIds)
                try {
                    arm.seed(credits, releases, metadata, secondaryMetadata)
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

    private suspend fun seed(credits: Map<String, String>, releases: Map<String, String>,
        metadata: Map<String, MusicSemanticEvidence>, secondaryMetadata: Map<String, MusicSemanticEvidence>) {
        catalog.withTransaction {
            for (artist in credits.values.distinct().sorted()) dao.upsertArtist(ArtistEntity(artist, artist))
            for ((id, artist) in credits.toSortedMap()) {
                dao.upsertRecording(RecordingEntity(id, id, artist, 180_000L))
                dao.upsertMediaAsset(MediaAssetEntity(
                    id = "asset:$id", recordingId = id,
                    provider = catalogProvider,
                    sourceKey = if (metadata.isEmpty()) "content://media/external/audio/$id" else id,
                    uri = if (metadata.isEmpty()) "content://media/external/audio/$id" else "opensubsonic://lab/$id",
                    path = null, dateAddedSeconds = null, dateModifiedSeconds = null, artworkUri = null,
                ))
                suspend fun writeTags(assetId: String, semantic: MusicSemanticEvidence) {
                    fun tags(field: MusicSemanticField): String? {
                        val labels = semantic.labels[field] ?: return null
                        require(labels.coverage != MusicSemanticCoverage.PARTIAL) {
                            "Lab fixture cannot encode partial evidence as complete asset tags"
                        }
                        return if (labels.coverage == MusicSemanticCoverage.UNKNOWN) null
                        else JSONArray(labels.values.sorted()).toString()
                    }
                    require(semantic.tempo.coverage != MusicSemanticCoverage.PARTIAL)
                    dao.upsertMediaAssetTags(MediaAssetTagsEntity(
                        mediaAssetId = assetId,
                        genresJson = tags(MusicSemanticField.GENRE),
                        moodsJson = tags(MusicSemanticField.MOOD),
                        stylesJson = tags(MusicSemanticField.STYLE),
                        bpmsJson = if (semantic.tempo.coverage == MusicSemanticCoverage.COMPLETE)
                            JSONArray(semantic.tempo.reportedBpms.sorted()).toString() else null,
                    ))
                }
                metadata[id]?.let { writeTags("asset:$id", it) }
                val second = secondaryMetadata[id]
                if (second != null) {
                    dao.upsertMediaAsset(MediaAssetEntity(
                        id = "secondary:$id", recordingId = id, provider = "opensubsonic:lab-secondary",
                        sourceKey = id, uri = "opensubsonic://lab-secondary/$id", path = null,
                        dateAddedSeconds = null, dateModifiedSeconds = null, artworkUri = null,
                    ))
                    writeTags("secondary:$id", second)
                }
            }
            dao.upsertRecordingArtistCredits(credits.toSortedMap().map { (id, artist) ->
                RecordingArtistCreditEntity(id, 0, artist)
            })
            for (release in releases.values.distinct().sorted()) dao.upsertRelease(ReleaseEntity(release, release, null, null))
            for ((id, release) in releases.toSortedMap()) dao.upsertReleaseTrack(ReleaseTrackEntity(release, id, null))
            this.credits = credits.toMap()
            this.releases = releases.toMap()
            eligible = credits.keys.toSet()
        }
    }
}
