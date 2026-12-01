package com.music.aria.data.listening

/** Trainer-visible history only. No profile labels, hidden utilities or semantic labels. */
internal data class LabCollaborativeHistory(
    val listenerId: String,
    val observations: List<LabObservation>,
    val ratings: List<LabRatingAction>,
)

internal data class LabCollaborativeTrainingCorpus(
    val catalogKey: LabSharedCatalogKey,
    val cutoff: Long,
    val recordingIds: Set<String>,
    val listeners: List<LabCollaborativeHistory>,
) {
    init {
        require(cutoff in SyntheticListeningScenario.START..SyntheticListeningScenario.END)
        require(recordingIds.isNotEmpty() && recordingIds.none { it.isBlank() })
        require(listeners.isNotEmpty() && listeners.map { it.listenerId }.distinct().size == listeners.size)
        require(listeners.all { history ->
            history.listenerId.isNotBlank() &&
                history.observations.all { it.recordingId in recordingIds && it.endedAt < cutoff } &&
                history.ratings.all { it.recordingId in recordingIds && it.at < cutoff }
        })
    }
}

/** The generator alone sees the listener's simulated taste and split. */
internal data class LabCollaborativeListenerSpec(
    val split: LabSplit,
    val ordinal: Int,
    val profile: LabProfile,
    val ratingMode: LabRatingMode,
)

/**
 * Build a training-only corpus on one stable catalog. Validation and holdout
 * listeners cannot be included; their histories are reserved for evaluation.
 * The trainer receives just stable canonical recording IDs and observed events
 * and voluntary rating actions strictly before the common cutoff.
 */
internal fun buildLabCollaborativeTrainingCorpus(
    catalogKey: LabSharedCatalogKey,
    specs: List<LabCollaborativeListenerSpec>,
    cutoff: Long,
): LabCollaborativeTrainingCorpus {
    require(specs.isNotEmpty() && specs.size <= 200)
    require(cutoff in SyntheticListeningScenario.START..SyntheticListeningScenario.END)
    require(specs.all { it.split == LabSplit.CALIBRATION })
    require(specs.map { it.ordinal }.distinct().size == specs.size)
    var recordingIds: Set<String>? = null
    val histories = specs.sortedBy { it.ordinal }.map { spec ->
        val scenario = SyntheticListeningScenario.generateSharedCatalog(
            spec.split, spec.ordinal, spec.profile, catalogKey,
        )
        val ids = scenario.catalog.mapTo(sortedSetOf()) { it.recordingId }
        if (recordingIds == null) recordingIds = ids else require(recordingIds == ids)
        val observed = scenario.observedBefore(cutoff)
        val ratings = mutableListOf<LabRatingAction>()
        observed.forEachIndexed { index, observation ->
            scenario.ratingAfter(observation, observed.subList(0, index), ratings, spec.ratingMode)
                ?.let(ratings::add)
        }
        LabCollaborativeHistory("lab-training-listener-${spec.ordinal}", observed, ratings.toList())
    }
    return LabCollaborativeTrainingCorpus(catalogKey, cutoff, requireNotNull(recordingIds), histories)
}
