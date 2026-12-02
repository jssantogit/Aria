package com.music.aria.acquisition.a0

import android.content.Context
import com.music.aria.download.Downloads
import com.music.aria.download.SoulseekAutoQueueAdmission
import com.music.aria.download.SoulseekBatchPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/**
 * Native-to-existing-V1 queue handoff. The V2 preview is never an executor:
 * this separately requested, one-shot ticket retains the original provider
 * observation and exact ordered Room slots. No queue-list getter, fallback,
 * serialization, P/F or publication authority is minted here.
 */
internal class A0NativeQueueAdmission private constructor(
    private val entries: List<SoulseekBatchPlan.Entry>,
    private val current: () -> Boolean,
    private val refresh: suspend () -> Boolean,
) {
    private enum class State { NEW, ENQUEUED, CHECKING, CLAIMED, REVOKED }
    private val state = AtomicReference(State.NEW)
    val trackCount: Int get() = entries.size
    val authorizesTransfer: Boolean get() = false
    val authorizesPublication: Boolean get() = false

    /** Only the existing devDebug Downloads admission may receive the list. */
    fun enqueue(context: Context): Boolean =
        enqueueThrough { captured, ticket ->
            Downloads.enqueueSoulseekAuto(context, captured, nativeAdmission = ticket)
        }

    // Internal deterministic seam; no direct executor/transport invocation.
    internal fun enqueueThrough(
        queue: (List<SoulseekBatchPlan.Entry>, A0NativeQueueAdmission) -> Boolean,
    ): Boolean {
        if (!state.compareAndSet(State.NEW, State.ENQUEUED)) return false
        if (!valid()) { revoke(); return false }
        return try {
            queue(entries, this).also { if (!it) revoke() }
        } catch (_: Exception) {
            revoke()
            false
        }
    }

    private fun valid(): Boolean {
        if (state.get() == State.REVOKED) return false
        val allowed = try { current() } catch (_: Exception) { false }
        if (!allowed) revoke()
        return allowed && state.get() != State.REVOKED
    }

    private fun matches(candidate: List<SoulseekBatchPlan.Entry>): Boolean =
        candidate.size == entries.size && candidate.zip(entries).all { (a, b) ->
            // A queue copy may copy Entry itself, but cannot reconstruct its
            // PreparedTrack or replace any slot, query, album or quality.
            a == b && a.prepared === b.prepared && a.canonicalMetadataMatches()
        }

    /** Checked at admission, again after account-ticket binding and under
     * the queue's process-local reservation lock. Never refresh on this path. */
    internal fun allowsEnqueue(candidate: List<SoulseekBatchPlan.Entry>): Boolean =
        state.get() == State.ENQUEUED && matches(candidate) && valid()

    /** Worker owns the only fresh provider checkpoint before A3 reservations.
     * A denied, timed-out or cancelled refresh can never be retried by this ticket. */
    internal suspend fun claim(candidate: List<SoulseekBatchPlan.Entry>): Boolean {
        if (!state.compareAndSet(State.ENQUEUED, State.CHECKING)) return false
        return try {
            val accepted = matches(candidate) && valid() &&
                withTimeoutOrNull(45_000L) { refresh() } == true && valid()
            if (!accepted || !state.compareAndSet(State.CHECKING, State.CLAIMED)) {
                revoke()
                false
            } else isCurrent()
        } catch (cancelled: CancellationException) {
            revoke()
            throw cancelled
        } catch (_: Exception) {
            revoke()
            false
        }
    }

    /** Nonblocking lifetime fence consumed by the existing V1 engine and
     * its existing transport/publication guards; not a network refresh. */
    internal fun isCurrent(): Boolean = state.get() == State.CLAIMED && valid()
    internal fun revoke() { state.set(State.REVOKED) }

    override fun toString() = "NativeQueueAdmission(redacted)"

    /** An opaque slot snapshot is created only by the provider Room reader.
     * The source key must match the explicit request exactly. */
    internal class Snapshot(
        private val sourceKey: String,
        entries: List<SoulseekBatchPlan.Entry>,
    ) {
        private val entries = Collections.unmodifiableList(entries.map { it.copy() })
        fun bind(key: String, trackCount: Int,
            quality: A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
            current: () -> Boolean, refresh: suspend () -> Boolean,
        ): A0NativeQueueAdmission? {
            if (key != sourceKey || A0NativeEditionPreparation.parse(key) == null ||
                trackCount != entries.size || entries.any { entry ->
                    entry.prepared?.scope != A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION ||
                        entry.durationSeconds == null || !entry.matchesQuality(quality)
                } || !SoulseekAutoQueueAdmission.allows(entries, true, true, true, true)
            ) return null
            return A0NativeQueueAdmission(entries, current, refresh)
        }
        override fun toString() = "NativeQueueSnapshot(redacted)"
    }
}
