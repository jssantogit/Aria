package com.music.aria.data.listening

/** Observable synthetic catalog labels. The latent utility and relevance oracle never cross this seam.
 *  This clean fixture is deliberately idealized; missing/noisy catalog metadata needs its own evaluation.
 */
internal fun labSemanticEvidence(track: LabTrack): MusicSemanticEvidence {
    val (genre, style, mood) = when (track.style) {
        0 -> Triple("pop", "dance-pop", "upbeat")
        1 -> Triple("ambient", "dark-ambient", "introspective")
        2 -> Triple("jazz", "jazz-fusion", "relaxed")
        else -> Triple("alternative-rock", "post-punk", "melancholic")
    }
    fun channel(value: String) = MusicSemanticLabels(setOf(value), MusicSemanticCoverage.COMPLETE)
    return MusicSemanticEvidence(
        recordingId = track.recordingId,
        labels = mapOf(
            MusicSemanticField.GENRE to channel(genre),
            MusicSemanticField.STYLE to channel(style),
            MusicSemanticField.MOOD to channel(mood),
        ),
        tempo = MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN),
    )
}


/**
 * Synthetic overlapping taxonomy: a darkwave-like bridge shares style and mood
 * channels with observed ambient music while remaining a distinct latent style.
 */
internal fun labOverlappingSemanticEvidence(track: LabTrack): MusicSemanticEvidence {
    val (genre, style, mood) = when (track.style) {
        0 -> Triple(
            setOf("pop", "electronic", "dance"),
            setOf("dance-pop", "synth-pop", "indie-pop"),
            setOf("upbeat", "energetic", "optimistic"),
        )
        1 -> Triple(
            setOf("ambient", "electronic", "experimental"),
            setOf("dark-ambient", "drone", "post-rock"),
            setOf("introspective", "calm", "melancholic"),
        )
        2 -> Triple(
            setOf("jazz", "experimental", "instrumental"),
            setOf("jazz-fusion", "nu-jazz", "post-rock"),
            setOf("relaxed", "complex", "calm"),
        )
        else -> Triple(
            setOf("rock", "alternative", "electronic"),
            setOf("dark-ambient", "post-punk", "post-rock"),
            setOf("introspective", "calm", "melancholic"),
        )
    }
    fun channel(values: Set<String>) =
        MusicSemanticLabels(values, MusicSemanticCoverage.COMPLETE)
    return MusicSemanticEvidence(
        recordingId = track.recordingId,
        labels = mapOf(
            MusicSemanticField.GENRE to channel(genre),
            MusicSemanticField.STYLE to channel(style),
            MusicSemanticField.MOOD to channel(mood),
        ),
        tempo = MusicSemanticTempo(emptySet(), MusicSemanticCoverage.UNKNOWN),
    )
}

internal enum class LabMetadataCondition { CLEAN, SPARSE, NOISY, RANDOMIZED_NOISY, ABSENT }

/** Fixture-only corruption; independent of the user's preference, ratings and outcomes. */
internal fun labCatalogMetadata(
    tracks: List<LabTrack>,
    seed: Long,
    condition: LabMetadataCondition,
    copyOrdinal: Int = 0,
    overlappingTaxonomy: Boolean = false,
): Map<String, MusicSemanticEvidence> {
    require(tracks.map { it.recordingId }.distinct().size == tracks.size)
    require(copyOrdinal in 0..1)
    require(!overlappingTaxonomy || condition == LabMetadataCondition.RANDOMIZED_NOISY)
    fun draw(id: String, field: MusicSemanticField): Int {
        // Domain-separated hash avoids correlated adjacent Java Random seeds.
        // Keep the existing simulator's streams frozen for historical comparisons.
        // Preserve the historical fixture for copy zero; independent stream for second copy.
        val domain = if (copyOrdinal == 0) "aria-lab-metadata-v1" else "aria-lab-metadata-copy2-v1"
        val bytes = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$domain|$seed|${field.name}|$id".toByteArray(Charsets.UTF_8))
        val draw = java.nio.ByteBuffer.wrap(bytes).int.toLong() and 0xffffffffL
        return (draw % 100L).toInt()
    }
    fun drawWrongStyle(id: String, field: MusicSemanticField): Int {
        // Independent domain: one deterministic alternative style per field.
        val domain = if (copyOrdinal == 0) "aria-lab-random-wrong-v1"
            else "aria-lab-random-wrong-copy2-v1"
        val bytes = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$domain|$seed|${field.name}|$id".toByteArray(Charsets.UTF_8))
        val draw = java.nio.ByteBuffer.wrap(bytes).int.toLong() and 0xffffffffL
        return (draw % 3L).toInt() + 1
    }
    return tracks.associate { track ->
        val clean = if (overlappingTaxonomy) labOverlappingSemanticEvidence(track) else labSemanticEvidence(track)
        val wrong = if (overlappingTaxonomy) {
            labOverlappingSemanticEvidence(track.copy(style = (track.style + 1) % 4))
        } else {
            labSemanticEvidence(track.copy(style = (track.style + 1) % 4))
        }
        val fields = MusicSemanticField.values().associateWith { field ->
            val value = clean.labels.getValue(field)
            val other = wrong.labels.getValue(field)
            val unknown = MusicSemanticLabels(emptySet(), MusicSemanticCoverage.UNKNOWN)
            val observed = draw(track.recordingId, field)
            when (condition) {
                LabMetadataCondition.CLEAN -> value
                LabMetadataCondition.ABSENT -> unknown
                LabMetadataCondition.SPARSE -> if (observed < 60) unknown else value
                LabMetadataCondition.NOISY -> when {
                    observed < 25 -> unknown
                    observed < 45 -> other
                    observed < 60 -> MusicSemanticLabels(value.values + other.values, MusicSemanticCoverage.COMPLETE)
                    else -> value
                }
                LabMetadataCondition.RANDOMIZED_NOISY -> {
                    val offset = drawWrongStyle(track.recordingId, field)
                    val randomOther = (if (overlappingTaxonomy) {
                        labOverlappingSemanticEvidence(track.copy(style = (track.style + offset) % 4))
                    } else {
                        labSemanticEvidence(track.copy(style = (track.style + offset) % 4))
                    }).labels.getValue(field)
                    when {
                        observed < 25 -> unknown
                        observed < 45 -> randomOther
                        observed < 60 -> MusicSemanticLabels(
                            value.values + randomOther.values, MusicSemanticCoverage.COMPLETE,
                        )
                        else -> value
                    }
                }
            }
        }
        track.recordingId to clean.copy(labels = fields)
    }
}
