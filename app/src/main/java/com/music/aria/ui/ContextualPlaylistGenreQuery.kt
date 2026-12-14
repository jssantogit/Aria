package com.music.aria.ui

import com.music.aria.data.catalog.metadata.nativeGenreLabelKey
import com.music.aria.data.catalog.metadata.nativeGenreRouteProvider
import com.music.aria.data.providers.ProviderKey

/** Community playlist search is a label query, not a provider identity
 * crosswalk. Native labels must come from the current admitted route list.
 */
internal fun contextualPlaylistGenreQuery(
    tag: String?,
    discovered: List<CanonicalExploreGenre>,
    ordered: List<ProviderKey>,
): String? {
    if (tag == null) return null
    val known = canonicalAllExploreGenres.firstOrNull { it.tag == tag }
    if (known != null) return nativeGenreLabelKey(known.tag)
    val owner = nativeGenreRouteProvider(tag) ?: return null
    if (owner !in ordered) return null
    return discovered.singleOrNull { it.tag == tag }?.title?.let(::nativeGenreLabelKey)
}
