package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.ProviderCapability
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withPermit
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey

/**
 * Dynamic editorial acquisition is deliberately limited to AMS and MusicBrainz.
 * Input is already admitted, ordered discography authority. Do not grant
 * permission, mutate persisted preferences, or change native detail access.
 */
internal fun dynamicCatalogEditorialOrder(admittedDiscography: List<ProviderKey>): List<ProviderKey> =
    admittedDiscography.filter {
        it == BuiltInProviderKeys.APPLE_MUSIC_WEB || it == BuiltInProviderKeys.MUSICBRAINZ
    }.distinct()

/** Decoration is independent of editorial ownership. Only visible category
 * groups are warmed; switching tabs cancels the queue, not its admitted cache. */
@Composable
internal fun rememberDynamicCatalogGenreCovers(
    ordered: List<ProviderKey>,
    ams: AppleMusicWebEditorialUiState,
    session: AppleMusicWebEditorialUiSession,
    discovered: List<CanonicalExploreGenre>,
    active: CanonicalExploreGenre?,
    exploreVisible: Boolean,
    searchQuery: String?,
): Map<String, String> {
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val enabled = BuiltInProviderKeys.APPLE_MUSIC_WEB in dynamicCatalogEditorialOrder(ordered) &&
        ProviderRuntime.gateOrNull()?.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.APPLE_MUSIC_WEB) != null
    val categories = remember(discovered, active, exploreVisible, searchQuery) {
        val cards = when {
            exploreVisible && active != null -> canonicalExploreGenreRelationsShelf(active, discovered)?.items.orEmpty()
            exploreVisible -> canonicalExploreGenreShelf("", emptyMap(), discovered).items
            searchQuery != null -> canonicalExploreGenreSearchHits(searchQuery, discovered = discovered)
            else -> emptyList()
        }
        cards.mapNotNull { canonicalExploreGenreForBrowseId(it.browseId, discovered) }
    }
    LaunchedEffect(enabled, policy, categories) {
        session.purgeRevoked()
        if (enabled && categories.isNotEmpty()) {
            delay(300)
            session.loadGenreArtwork(categories)
        }
    }
    if (!enabled) return emptyMap()
    // Read observable state to recompose when any individual cover arrives.
    val searched = remember(ams.genreArtwork, policy) { session.currentGenreArtwork() }
    val landing = remember(ams.genres) { amsExploreGenreCoverMap(ams.genres) }
    val portraits = remember(ams.genres) { amsExploreGenreCoverMap(ams.genres, artistsOnly = true) }
    return landing + searched + portraits
}


/** Missing MusicBrainz artwork only. Metadata equality is a visual nomination,
 * never a cross-provider identity assertion or a change to item actions. */
internal fun amsSupplementalArtworkKind(card: com.music.aria.data.model.ShelfItem):
    com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind? {
    if (card.videoId != null || !card.thumbnailUrl.isNullOrBlank()) return null
    val route = card.browseId.orEmpty()
    return when {
        route.startsWith("catalog:ARTIST:") -> com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST
        route.startsWith("catalog:RELEASE_GROUP:") || route.startsWith("catalog:RELEASE:") ->
            com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ALBUM
        route.startsWith("catalog:RECORDING:") -> com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.SONG
        else -> null
    }
}

internal fun amsSupplementalArtwork(
    card: com.music.aria.data.model.ShelfItem,
    rows: List<com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem>,
    kind: com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind,
): String? {
    if (amsSupplementalArtworkKind(card) != kind) return null
    fun key(value: String?) = java.text.Normalizer.normalize(value.orEmpty().trim(),
        java.text.Normalizer.Form.NFC).lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ")
    val title = key(card.title)
    val artist = key(card.subtitle)
    val isrc = card.recordingIsrc?.let { com.music.aria.data.catalog.metadata.normalizedRecordingIsrc(it) }
    val matches = rows.filter { row ->
        row.storefront == "br" && row.kind == kind && title.isNotBlank() && key(row.title) == title &&
            (if (kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST)
                AppleMusicWebNativeRoute.parse(row.scopedId)?.kind == kind
            else artist.isNotBlank() && key(row.artistName) == artist &&
                (if (kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.SONG)
                    amsSongStorefront(row.scopedId) == "br" &&
                        (isrc == null || com.music.aria.data.catalog.metadata.normalizedRecordingIsrc(row.isrc.orEmpty()) == isrc)
                else AppleMusicWebNativeRoute.parse(row.scopedId)?.kind == kind))
    }.distinct()
    if (matches.groupBy { it.scopedId }.values.any { it.size != 1 }) return null
    // Homonyms must not get somebody else's portrait. Album editions and
    // recordings may share the same source image, never conflicting images.
    if (kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST && matches.size != 1)
        return null
    return matches.map { com.music.aria.data.catalog.metadata.safeAppleArtwork(
        appleMusicWebArtworkUrl(it.artworkUrl))
    }.distinct().singleOrNull()
}

private val amsSupplementalArtworkWorkers = kotlinx.coroutines.sync.Semaphore(3)

@Composable
internal fun rememberAmsSupplementalShelfArtwork(
    session: AppleMusicWebNativeCatalogSession, active: Boolean,
): @Composable (com.music.aria.data.model.ShelfItem) -> String? {
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val gate = ProviderRuntime.gateOrNull()
    val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
    val editorial = gate?.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, provider)
    val search = gate?.open(ProviderCapability.CATALOG_SEARCH, provider)
    val cache = remember(session, gate, policy) { mutableMapOf<com.music.aria.data.model.ShelfItem, String?>() }
    return { card ->
        if (!active || gate == null || editorial == null || search == null ||
            !gate.accept(editorial) || !gate.accept(search) || amsSupplementalArtworkKind(card) == null) null
        else androidx.compose.runtime.key(card, gate, policy) {
            val image = androidx.compose.runtime.produceState<String?>(cache[card], card) {
                fun authorized() = ProviderRuntime.gateOrNull() === gate && gate.accept(editorial) && gate.accept(search)
                if (!cache.containsKey(card)) {
                    val result = amsSupplementalArtworkWorkers.withPermit {
                        if (!authorized()) com.music.aria.data.providers.ProviderCallResult.Denied
                        else session.supplementalShelfArtwork(card)
                    }
                    if (authorized() && result is com.music.aria.data.providers.ProviderCallResult.Success) {
                        if (cache.size >= 512) cache.remove(cache.keys.first())
                        cache[card] = result.value
                    }
                }
                if (authorized()) value = cache[card]
            }.value
            image
        }
    }
}
