package com.music.aria.data.catalog.metadata

import kotlinx.coroutines.CancellationException
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.BuiltInProviderKeys
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun interface AppleGroupCardEditionSource {
    suspend fun browse(groupMbid: String): MusicBrainzCatalogGraphResult<MusicBrainzCatalogPage<MusicBrainzReleaseHit>>
}

internal fun interface AppleGroupCardArtworkSource {
    suspend fun resolve(releaseMbid: String, storefront: String): AppleVerifiedEditionArtwork?
}

/**
 * A ReleaseGroup shelf is work-scoped, not edition-scoped. It may use Apple
 * artwork only when a complete group browse proves exactly ONE eligible
 * Official audio MB edition. Additional bootleg/promo editions are not
 * candidates, and the first-ranked edition is never sufficient evidence.
 *
 * The returned MB Release is only a candidate. The independent UPC + complete
 * tracklist + competing-edition check must still certify the Apple product.
 * No title-based Apple search, synthesized artwork sizes or Apple playback.
 */
internal fun uniqueAppleGroupCardEdition(
    requestedGroupMbid: String,
    page: MusicBrainzCatalogPage<MusicBrainzReleaseHit>,
    groupTitle: String? = null,
): String? {
    // A partial browse can hide another competing Official edition. Fail
    // closed on incomplete, malformed, duplicated or huge result sets.
    if (page.offset != 0 || page.total !in 1..100 ||
        page.consumedCount != page.total || page.items.size != page.total ||
        page.items.map { it.musicBrainzId.lowercase() }.distinct().size != page.total
    ) return null
    if (page.items.any {
        !it.releaseGroupMbid.equals(requestedGroupMbid, ignoreCase = true) ||
            it.artistDisplay.isNullOrBlank()
    }) return null
    val officialAudio = page.items.filter {
        it.status.equals("Official", ignoreCase = true) &&
            it.isVideoOnlyMedia != true && it.isVideoOnlyContent != true
    }
    val eligible = officialAudio.filter(::isCuratedMusicBrainzRelease)
    // A non-curated Official variant may still be picked by an independent
    // group-detail page. It must not silently disappear from ambiguity checks.
    if (officialAudio.size == 1 && eligible.size == 1)
        return eligible.single().musicBrainzId
    // When multiple Official audio Releases exist, a selected exact-title
    // edition can represent the default Group cover ONLY if all competing
    // Official editions declare a clear alternate package. Do not guess
    // between two exact-name regional editions, or an unspecified "(Japan)".
    val title = groupTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val primary = eligible.filter { it.title.trim().equals(title, ignoreCase = true) }
        .singleOrNull() ?: return null
    val alternate = Regex(
        """(?i)\b(?:deluxe|version|ver\.?|limited|collector|reissue|remaster|remix|instrumental|karaoke|live|vinyl|photobook|jewel\s*case|photocard|digipack|nemo|poca|platform|kit\s+album|sped\s+up|slowed|signed)\b""",
    )
    if (officialAudio.any { edition ->
        edition.musicBrainzId != primary.musicBrainzId &&
            (!edition.title.startsWith(title, ignoreCase = true) ||
                !alternate.containsMatchIn(edition.title.substring(title.length)))
    }) return null
    return primary.musicBrainzId
}

internal class AppleVerifiedGroupCardArtworkResolver(
    private val groups: AppleGroupCardEditionSource = AppleGroupCardEditionSource { group ->
        retryTransientArtistDiscography(fetch = {
            MusicBrainzCatalogGraph().browseGroupReleases(group, limit = 100)
        })
    },
    private val editions: AppleGroupCardArtworkSource = run {
        val resolver = AppleVerifiedEditionArtworkResolver()
        AppleGroupCardArtworkSource { release, storefront ->
            resolver.resolve(release, storefront)
        }
    },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val artworkGate: (() -> ProviderPolicyGate?)? = null,
) {
    private data class Cached(
        val proof: AppleVerifiedEditionArtwork?,
        val expiresAtMs: Long,
    )
    private val cache = linkedMapOf<String, Cached>()
    private val locks = Array(32) { Mutex() }

    suspend fun resolve(
        groupMbid: String,
        storefront: String = "br",
        groupTitle: String? = null,
    ): AppleVerifiedEditionArtwork? {
        if (!Regex("^[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$")
                .matches(groupMbid) ||
            !Regex("^[a-z]{2}$").matches(storefront)
        ) return null
        val gate = artworkGate?.invoke()
        val ticket = gate?.open(ProviderCapability.RELEASE_ARTWORK, BuiltInProviderKeys.ITUNES)
        AppleArtworkResolutionTelemetry.record(AppleArtworkResolutionTelemetry.Stage.GROUP_REQUEST)
        if (artworkGate != null && ticket == null) {
            AppleArtworkResolutionTelemetry.record(AppleArtworkResolutionTelemetry.Stage.GROUP_POLICY_DENIED)
            return null
        }
        fun current(): Boolean = artworkGate == null ||
            (gate != null && ticket != null && artworkGate.invoke() === gate && gate.accept(ticket))
        val key = "${groupMbid.lowercase()}:${storefront}:${groupTitle?.trim()?.lowercase().orEmpty()}" + "|artwork:" + (ticket?.revision ?: 0L) + ":" + System.identityHashCode(gate)
        val stripe = (key.hashCode() and Int.MAX_VALUE) % locks.size
        return locks[stripe].withLock {
            if (!current()) return@withLock null
            val now = clockMs()
            synchronized(cache) {
                cache[key]?.takeIf { it.expiresAtMs > now }
            }?.let { return@withLock it.proof.takeIf { current() } }
            val page = try {
                when (val result = groups.browse(groupMbid)) {
                    is MusicBrainzCatalogGraphResult.Success -> result.value
                    is MusicBrainzCatalogGraphResult.Failure -> null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            // No response is not evidence that an edition is absent.
            // Do not poison a later visit's negative selection cache.
            if (page == null) {
                AppleArtworkResolutionTelemetry.record(AppleArtworkResolutionTelemetry.Stage.GROUP_SOURCE_UNAVAILABLE)
                return@withLock null
            }
            val editionId = page.let {
                uniqueAppleGroupCardEdition(groupMbid, it, groupTitle)
            }
            if (editionId == null)
                AppleArtworkResolutionTelemetry.record(AppleArtworkResolutionTelemetry.Stage.GROUP_NO_UNIQUE_EDITION)
            val candidate = if (editionId != null) try {
                editions.resolve(editionId, storefront)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null } else null
            val proof = verifiedAppleArtworkForDisplayedGroupEdition(
                candidate, groupMbid, editionId,
            )?.takeIf { exactAppleArtworkProductScope(it) == storefront }
            if (!current()) return@withLock null
            if (proof != null)
                AppleArtworkResolutionTelemetry.record(AppleArtworkResolutionTelemetry.Stage.GROUP_VERIFIED)
            else if (editionId != null)
                AppleArtworkResolutionTelemetry.record(AppleArtworkResolutionTelemetry.Stage.GROUP_EDITION_REJECTED)
            synchronized(cache) {
                if (cache.size >= 96 && !cache.containsKey(key))
                    cache.remove(cache.keys.first())
                cache[key] = Cached(
                    proof,
                    clockMs() + when {
                        proof != null -> 6 * 60 * 60_000L
                        editionId == null -> 15 * 60_000L
                        else -> 30_000L // exact edition resolution may have failed transiently
                    },
                )
            }
            proof
        }
    }
}
