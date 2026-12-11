package com.music.aria.ui

import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process-local exact AMS identities. Failed or cancelled probes consume
 * the same budget as successful probes to prevent retry storms. */
internal class AmsGenreIdentityMemo(
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private data class Attempt(val key: String, val tag: String, val at: Long)
    private data class Proof(val card: ShelfItem, val row: NativeGenreRecordingEvidence,
        val at: Long, val current: () -> Boolean)
    private val attempts = mutableListOf<Attempt>()
    private val proofs = linkedMapOf<String, Proof>()
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()
    private fun fresh(at: Long) = nowMillis() - at in 0L until 6L * 60 * 60 * 1000
    private fun valid(proof: Proof) = fresh(proof.at) && proof.current()

    @Synchronized
    fun reserve(tag: String, cards: List<ShelfItem>, known: Set<String>): ShelfItem? {
        attempts.removeAll { !fresh(it.at) }
        if (attempts.size >= 12 || attempts.count { it.tag == tag } >= 4) return null
        val attempted = attempts.map { it.key }.toSet()
        val card = cards.groupBy { it.browseId }.values.mapNotNull { it.distinct().singleOrNull() }
            .firstOrNull {
                val key = it.browseId
                key != null && amsSongStorefront(key) == "br" && key !in known &&
                    key !in attempted && proofs[key]?.let(::valid) != true &&
                    it.title.isNotBlank() && it.subtitle.isNotBlank() && it.videoId == null
            } ?: return null
        attempts += Attempt(requireNotNull(card.browseId), tag, nowMillis())
        return card
    }

    @Synchronized
    fun record(card: ShelfItem, row: NativeGenreRecordingEvidence, current: () -> Boolean) {
        val key = card.browseId ?: return
        if (!current() || row.provider != BuiltInProviderKeys.APPLE_MUSIC_WEB ||
            row.nativeTrackId != key || row.title != card.title || row.artist != card.subtitle) return
        val old = proofs[key]?.takeIf(::valid)
        if (old != null && old.row != row) {
            proofs.remove(key)
        } else {
            proofs[key] = Proof(card, row, nowMillis(), current)
            while (proofs.size > 64) proofs.remove(proofs.keys.first())
        }
        _revision.value++
    }

    @Synchronized
    fun current(cards: List<ShelfItem>): List<NativeGenreRecordingEvidence> =
        cards.groupBy { it.browseId }.values.mapNotNull { group ->
            val card = group.distinct().singleOrNull() ?: return@mapNotNull null
            proofs[card.browseId]?.takeIf {
                valid(it) && it.card.title == card.title && it.card.subtitle == card.subtitle &&
                    it.card.appleStoreUrl == card.appleStoreUrl
            }?.row
        }

    @Synchronized
    fun purgeRevoked() {
        if (proofs.entries.removeAll { !valid(it.value) }) _revision.value++
    }
}
