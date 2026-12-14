package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys

/** Only link routes already admitted by the existing provider adapters.
 * No label-based crosswalk or speculative parent. An unavailable parent leaves
 * the child at the root, so partial discovery never makes a genre unreachable.
 */
internal fun projectNativeGenreRelations(
    discovered: List<CanonicalExploreGenre>,
    taxonomy: InterpretedGenreTaxonomy,
): List<CanonicalExploreGenre> {
    fun route(row: NativeGenreObservation): String? = when (row.key.provider) {
        BuiltInProviderKeys.ITUNES -> itunesNativeGenreTag(row)
        BuiltInProviderKeys.APPLE_MUSIC_WEB -> AMS_NATIVE_GENRE_PREFIX + row.key.nativeId
        BuiltInProviderKeys.DISCOGS -> discogsNativeGenreTag(row)
        BuiltInProviderKeys.MUSICBRAINZ -> musicBrainzNativeGenreTag(row)
        else -> null
    }
    val routes = taxonomy.observations.mapNotNull { row ->
        route(row)?.let { it to row.key }
    }.groupBy { it.first }.mapNotNull { (tag, rows) ->
        rows.singleOrNull()?.let { tag to it.second }
    }.toMap()
    val available = discovered.map { it.tag }.toSet()
    val editorialAvailable = available + canonicalAllExploreGenres.map { it.tag }
    val tagsByKey = routes.filterKeys { it in available }.entries.associate { it.value to it.key }
    val parentByChild = taxonomy.childrenByParent.entries.flatMap { (parent, children) ->
        children.map { it to parent }
    }.toMap()
    return discovered.distinctBy { it.tag }.map { genre ->
        val parent = routes[genre.tag]?.let(parentByChild::get)?.let(tagsByKey::get)
        // Existing editorial edges are navigation only; native relationships
        // take precedence and an unavailable editorial destination is dropped.
        val editorialParent = genre.parentTag?.takeIf { it in editorialAvailable && it != genre.tag }
        genre.copy(parentTag = parent?.takeIf { it != genre.tag } ?: editorialParent)
    }
}
