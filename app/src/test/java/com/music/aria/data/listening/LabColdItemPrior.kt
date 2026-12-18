package com.music.aria.data.listening

/**
 * Test-only cold-item prior. Uses only known-item predictions in the same factor
 * world. Inferred scores are never training samples or independent latent factors.
 */
internal object LabColdItemPrior {
    private data class Token(val field: MusicSemanticField, val label: String)

    fun extend(
        model: LabLatentFactorModel,
        predicted: Map<String, Double>,
        eligible: Set<String>,
        metadata: Map<String, MusicSemanticEvidence>,
    ): Map<String, Double> {
        require(predicted.all { (id, score) ->
            id in model.itemFactors && id in eligible && score.isFinite() && score in -1.0..1.0
        })
        require(metadata.all { (id, row) -> id in eligible && id == row.recordingId })
        if (predicted.isEmpty()) return predicted
        fun tokens(row: MusicSemanticEvidence?): Map<MusicSemanticField, String> =
            row?.labels.orEmpty().mapNotNull { (field, labels) ->
                val value = labels.values.singleOrNull()
                if (labels.coverage == MusicSemanticCoverage.COMPLETE &&
                    value != null && value.isNotBlank() && value.length <= 128) field to value
                else null
            }.toMap()
        val donors = predicted.keys.sorted().associateWith { tokens(metadata[it]) }
        val index = mutableMapOf<Token, MutableList<String>>()
        for ((id, fields) in donors) {
            for ((field, value) in fields) index.getOrPut(Token(field, value)) { mutableListOf() }.add(id)
        }
        val result = predicted.toMutableMap()
        for (id in eligible.sorted()) {
            if (id in model.itemFactors) continue
            val target = tokens(metadata[id])
            if (target.size < 2) continue
            val candidates = target.flatMap { (field, value) -> index[Token(field, value)].orEmpty() }
                .groupingBy { it }.eachCount()
                .filter { (donor, matches) ->
                    matches >= 2 && target.none { (field, value) ->
                        donors.getValue(donor)[field]?.let { it != value } == true
                    }
                }.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(8)
            if (candidates.size < 2) continue
            val mean = candidates.sumOf { (donor, matches) -> predicted.getValue(donor) * matches } /
                candidates.sumOf { it.value }
            // Shrink metadata-derived confidence independently of the trained score.
            result[id] = (0.5 * mean).coerceIn(-0.5, 0.5)
        }
        return result
    }
}
