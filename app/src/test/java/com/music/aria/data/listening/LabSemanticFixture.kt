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
