package com.music.aria.data.catalog.provider.youtubemusic

import com.music.aria.data.providers.ProviderCapability

internal object YouTubeMusicBrowseIds {
    const val HOME = "FEmusic_home"
    const val MOODS_AND_GENRES = "FEmusic_moods_and_genres"
    const val MOOD_CATEGORY = "FEmusic_moods_and_genres_category"
    const val CHARTS = "FEmusic_charts"
    const val NEW_RELEASES = "FEmusic_new_releases"
}

/**
 * Auditable allowlist of InnerTube public catalog operations permitted for
 * the YouTube Music provider. Playback (`/player`), account/library mutations,
 * uploads, and downloads are unconditionally rejected.
 */
internal object YouTubeMusicOperationRegistry {
    const val SEARCH_PATH = "/youtubei/v1/search"
    const val SEARCH_SUGGESTIONS_PATH = "/youtubei/v1/music/get_search_suggestions"
    const val BROWSE_PATH = "/youtubei/v1/browse"
    const val NEXT_PATH = "/youtubei/v1/next"

    private val SAFE_BROWSE_ID = Regex("^[A-Za-z0-9_-]{2,128}$")
    private val FORBIDDEN_PREFIXES = listOf(
        "FEmusic_liked",
        "FEmusic_library",
        "FEmusic_history",
        "FEmusic_privately",
        "LM",
        "SE",
    )

    fun isSafePublicBrowseId(browseId: String?): Boolean {
        if (browseId.isNullOrBlank() || !SAFE_BROWSE_ID.matches(browseId)) return false
        return FORBIDDEN_PREFIXES.none { browseId.startsWith(it) }
    }

    fun allows(
        capability: ProviderCapability,
        path: String,
        browseId: String? = null,
    ): Boolean {
        if (path.length > 256 || !path.startsWith("/") || path.contains("//") ||
            path.contains("..") || path.any(Char::isISOControl) ||
            '?' in path || '#' in path || '%' in path
        ) return false

        return when (capability) {
            ProviderCapability.CATALOG_SEARCH ->
                (path == SEARCH_PATH || path == SEARCH_SUGGESTIONS_PATH) && browseId == null
            ProviderCapability.CHART_MOST_PLAYED ->
                path == BROWSE_PATH && browseId == YouTubeMusicBrowseIds.CHARTS
            ProviderCapability.EDITORIAL_DISCOGRAPHY -> when (path) {
                BROWSE_PATH -> browseId == null || (isSafePublicBrowseId(browseId) &&
                    browseId != YouTubeMusicBrowseIds.CHARTS)
                NEXT_PATH -> browseId == null || isSafePublicBrowseId(browseId)
                else -> false
            }
            else -> false
        }
    }
}
