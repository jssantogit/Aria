package com.music.aria.acquisition.a0

import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Typed read-only bridge to the canonical owner (#178). An injected reader
 * supplies catalogue facts; #177 never queries MusicBrainz independently,
 * writes Room, or considers a peer-supplied MBID authoritative.
 *
 * CONFIRMED_RELATION means only that a known Recording appears on a known
 * Release in the catalogue. It does not verify peer file bytes or master.
 * The #178 DAO adapter will be connected only after its schema stabilizes.
 */
internal class A0CanonicalAcquisitionResolver(
    private val reader: suspend (A0CanonicalAcquisitionIntent.CanonicalIds) -> Lookup,
    private val timeoutMillis: Long = 2_000L,
) {
    init { require(timeoutMillis in 1L..10_000L) }

    class CatalogFacts(
        val releaseMbid: String?,
        val releaseGroupMbid: String?,
        recordingMbidsOnRelease: Set<String>,
        // Only labels the trusted catalogue reader has verified as belonging
        // to this edition, excluding labels shared with competing editions.
        // Empty is the safe default when exclusivity cannot be established.
        uniqueReleaseLabels: Set<String> = emptySet(),
    ) {
        internal val uniqueReleaseLabels: Set<String> =
            Collections.unmodifiableSet(uniqueReleaseLabels.filter {
                it.isNotBlank() && it.length<=120 &&
                    it.none { ch -> ch.isISOControl() || ch in '\u202A'..'\u202E' ||
                        ch in '\u2066'..'\u2069' || ch in '\u200B'..'\u200F' ||
                        ch=='\u2060' || ch=='\uFEFF' }
            }.takeIf { it.size<=32 }?.toSet().orEmpty())
        val recordingMbidsOnRelease: Set<String> =
            Collections.unmodifiableSet(recordingMbidsOnRelease.toSet())
        override fun toString(): String = "CatalogFacts(redacted)"
    }

    sealed interface Lookup {
        class Found(val facts: CatalogFacts) : Lookup
        data object Missing : Lookup
        data object Unavailable : Lookup
        data object Ambiguous : Lookup
    }

    enum class Status {
        /** A Recording-to-specific-Release catalogue relation was confirmed. */
        CONFIRMED_RELATION,
        /** Some catalogue evidence exists, but an edition link is not proven. */
        PARTIAL,
        CONTRADICTED,
        AMBIGUOUS,
        MISSING,
        UNAVAILABLE,
    }

    class Resolution(
        val status: Status,
        private val resolvedFor: A0CanonicalAcquisitionIntent.CanonicalIds? = null,
        releaseLabels: Set<String> = emptySet(),
    ) {
        private val releaseLabels=Collections.unmodifiableSet(releaseLabels.toSet())
        val provesAudioMaster: Boolean get() = false
        val authorizesTransfer: Boolean get() = false
        /**
         * A result for a different Recording/Release/Group cannot grant
         * confidence to this intent, even if both have the same display name.
         */
        fun isFor(intent: A0CanonicalAcquisitionIntent): Boolean {
            val requested = intent.ids ?: return false
            val source = resolvedFor ?: return false
            fun same(a: String?, b: String?): Boolean =
                if (a == null || b == null) a == null && b == null
                else a.equals(b, ignoreCase = true)
            return same(requested.recordingMbid, source.recordingMbid) &&
                same(requested.releaseMbid, source.releaseMbid) &&
                same(requested.releaseGroupMbid, source.releaseGroupMbid)
        }
        /**
         * Read-only bibliographic comparison, not a candidate admission gate.
         * BOTH labels must be grounded by the same verified edition. A
         * release-group match, abbreviated peer folder, or shared recording
         * never creates aliases. Exact-master policy is unchanged.
         */
        fun hasVerifiedAlbumLabel(
            intent:A0CanonicalAcquisitionIntent,observedLabel:String?
        ):Boolean {
            if(status!=Status.CONFIRMED_RELATION || !isFor(intent) ||
                intent.requestedAlbum.isNullOrBlank() ||
                observedLabel.isNullOrBlank() || observedLabel.length>120 ||
                releaseLabels.isEmpty())return false
            // Bibliographic exclusivity is stricter than the peer-folder gate:
            // no punctuation/diacritic folding or edition descriptor removal.
            fun key(label:String):String? {
                if(label.isBlank() || label.length>120 || label.any {
                    it.isISOControl() || it in '\u202A'..'\u202E' ||
                        it in '\u2066'..'\u2069' || it in '\u200B'..'\u200F' ||
                        it=='\u2060' || it=='\uFEFF'
                })return null
                return java.text.Normalizer.normalize(label.trim()
                    .replace(Regex("\\s+")," "),java.text.Normalizer.Form.NFC)
                    .lowercase(java.util.Locale.ROOT)
            }
            val verifiedKeys=releaseLabels.mapNotNull(::key).toSet()
            fun matches(label:String)=key(label)?.let { it in verifiedKeys }==true
            return matches(intent.requestedAlbum) && matches(observedLabel)
        }
        override fun toString(): String = "CanonicalResolution(status=$status)"
    }

    suspend fun resolve(intent: A0CanonicalAcquisitionIntent): Resolution {
        val ids = intent.ids ?: return Resolution(Status.MISSING)
        val lookup = try {
            withTimeoutOrNull(timeoutMillis) { reader(ids) } ?: Lookup.Unavailable
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Lookup.Unavailable
        }

        when (lookup) {
            Lookup.Unavailable -> return Resolution(Status.UNAVAILABLE)
            Lookup.Missing -> return Resolution(Status.MISSING)
            Lookup.Ambiguous -> return Resolution(Status.AMBIGUOUS)
            is Lookup.Found -> {
                val facts = lookup.facts
                // A Group and a particular edition are separate facts.
                if (ids.releaseGroupMbid != null && facts.releaseGroupMbid != null &&
                    !ids.releaseGroupMbid.equals(facts.releaseGroupMbid, ignoreCase = true)) {
                    return Resolution(Status.CONTRADICTED)
                }
                if (ids.releaseMbid != null && facts.releaseMbid != null &&
                    !ids.releaseMbid.equals(facts.releaseMbid, ignoreCase = true)) {
                    return Resolution(Status.CONTRADICTED)
                }
                // A Recording MBID can be shared by many editions. Inability
                // to prove its link to the selected Release is NOT a mismatch.
                val sameRelease = ids.releaseMbid != null &&
                    ids.releaseMbid.equals(facts.releaseMbid, ignoreCase = true)
                val recordingLinked = ids.recordingMbid != null &&
                    facts.recordingMbidsOnRelease.any {
                        it.equals(ids.recordingMbid, ignoreCase = true)
                    }
                val sameGroup = ids.releaseGroupMbid == null || (
                    facts.releaseGroupMbid != null &&
                        ids.releaseGroupMbid.equals(facts.releaseGroupMbid, ignoreCase = true)
                    )
                return Resolution(
                    if (sameRelease && recordingLinked && sameGroup)
                        Status.CONFIRMED_RELATION else Status.PARTIAL,
                    ids,
                    if(sameRelease && recordingLinked && sameGroup)
                        facts.uniqueReleaseLabels else emptySet(),
                )
            }
        }
    }
}
