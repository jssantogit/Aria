package com.music.aria.data.listening

/** Non-personalized community control, fitted on exactly the same observed targets. */
internal data class LabItemMeanModel(
    val catalogKey: LabSharedCatalogKey,
    val trainedBefore: Long,
    val predictions: Map<String, Double>,
    val itemSupport: Map<String, Int>,
) {
    init {
        require(predictions.keys == itemSupport.keys)
        require(predictions.values.all { it.isFinite() && it in -1.0..1.0 })
    }

    fun predict(key: LabSharedCatalogKey, cutoff: Long, eligible: Set<String>): Map<String, Double> {
        require(key == catalogKey && cutoff >= trainedBefore)
        return predictions.filterKeys { it in eligible }
    }

    companion object {
        fun train(corpus: LabCollaborativeTrainingCorpus,
            minimumListeners: Int = LabLatentFactorPolicy().minimumListeners): LabItemMeanModel {
            require(minimumListeners >= 1)
            val byItem = corpus.listeners.sortedBy { it.listenerId }.flatMap {
                labFactorSamples(it, corpus.recordingIds, corpus.cutoff)
            }.groupBy { it.recordingId }
            val support = byItem.mapValues { (_, samples) -> samples.map { it.listenerId }.distinct().size }
                .filterValues { it >= minimumListeners }.toSortedMap()
            // Weighted average, with two neutral pseudoweights to shrink weak evidence.
            // This is a population mean of observed preference, not a play-count popularity score.
            val predictions = support.keys.associateWith { id ->
                val rows = byItem.getValue(id)
                rows.sumOf { it.weight * it.target } / (rows.sumOf { it.weight } + 2.0)
            }
            return LabItemMeanModel(corpus.catalogKey, corpus.cutoff, predictions, support)
        }
    }
}
