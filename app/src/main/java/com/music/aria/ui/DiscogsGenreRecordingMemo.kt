package com.music.aria.ui

import com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Bounded release-scoped discovery, shared across genre navigation.
 * Recording proofs are internal metadata, never a playable native song ID. */
internal class DiscogsGenreRecordingMemo(
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private data class Attempt(val tag: String, val releaseId: Long, val at: Long)
    private data class Entry(
        val candidate: DiscogsEditorialCandidate,
        val proof: List<DiscogsGenreRecordingProof>,
        val at: Long,
        val current: () -> Boolean,
    )
    private val attempts = mutableListOf<Attempt>()
    private val entries = linkedMapOf<Long, Entry>()
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()
    private fun fresh(at: Long) = nowMillis() - at in 0L until 6L * 60 * 60 * 1000
    private fun valid(entry: Entry) = fresh(entry.at) && entry.current()

    @Synchronized
    fun reserve(tag: String, candidates: List<DiscogsEditorialCandidate>): DiscogsEditorialCandidate? {
        attempts.removeAll { !fresh(it.at) }
        if (attempts.size >= 8 || attempts.count { it.tag == tag } >= 2) return null
        val attempted = attempts.map { it.releaseId }.toSet()
        val candidate = candidates.groupBy { it.releaseId }.values
            .mapNotNull { it.distinct().singleOrNull() }.firstOrNull {
                it.releaseId > 0 && it.masterId > 0 && it.title.isNotBlank() &&
                    it.artist.isNotBlank() && it.releaseId !in attempted &&
                    entries[it.releaseId]?.let(::valid) != true
            } ?: return null
        attempts += Attempt(tag, candidate.releaseId, nowMillis())
        return candidate
    }

    @Synchronized
    fun record(
        candidate: DiscogsEditorialCandidate,
        proof: List<DiscogsGenreRecordingProof>,
        current: () -> Boolean,
    ) {
        if (!current() || proof.isEmpty() || proof.size > 24 ||
            proof.any { it.releaseId != candidate.releaseId || it.title.isBlank() || it.artist.isBlank() } ||
            proof.map { it.position }.distinct().size != proof.size) return
        val prior = entries[candidate.releaseId]?.takeIf(::valid)
        if (prior != null && (prior.candidate != candidate || prior.proof != proof)) {
            entries.remove(candidate.releaseId)
        } else {
            entries[candidate.releaseId] = Entry(candidate, proof.toList(), nowMillis(), current)
            while (entries.size > 32) entries.remove(entries.keys.first())
        }
        _revision.value++
    }

    @Synchronized
    fun current(candidates: List<DiscogsEditorialCandidate>): List<DiscogsGenreRecordingProof> =
        candidates.groupBy { it.releaseId }.values.mapNotNull { rows ->
            val candidate = rows.distinct().singleOrNull() ?: return@mapNotNull null
            entries[candidate.releaseId]?.takeIf { it.candidate == candidate && valid(it) }?.proof
        }.flatten()

    @Synchronized
    fun purgeRevoked() {
        if (entries.entries.removeAll { !valid(it.value) }) _revision.value++
    }
}
