package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.ProviderKey

/**
 * A label match is a candidate for review, not authority to redirect a route,
 * merge provider results, or equate the sources' query predicates.
 */
internal data class GenreEquivalenceCandidate(
    val label: String,
    val members: List<NativeGenreObservation>,
)

internal data class InterpretedGenreTaxonomy(
    val observations: List<NativeGenreObservation>,
    val equivalenceCandidates: List<GenreEquivalenceCandidate>,
    val childrenByParent: Map<NativeGenreKey, List<NativeGenreKey>>,
)

/**
 * Build a pure view of admitted observations. Ambiguous labels inside a
 * provider are excluded from cross-provider suggestions, including genre/style
 * collisions and different storefronts. Native routes remain independent.
 * Parent relationships come only from the validated native graph.
 */
internal fun interpretNativeGenres(
    observations: List<NativeGenreObservation>,
    orderedProviders: List<ProviderKey>,
): InterpretedGenreTaxonomy {
    val admitted = dynamicNativeGenres(observations, orderedProviders.toSet())
    val priority = orderedProviders.distinct().withIndex().associate { it.value to it.index }
    val order = compareBy<NativeGenreObservation> { priority.getValue(it.key.provider) }
        .thenBy { it.key.storefront.orEmpty() }
        .thenBy { it.key.nativeId }
        .thenBy { it.key.kind.name }
    val candidates = admitted.groupBy { requireNotNull(nativeGenreLabelKey(it.title)) }
        .toSortedMap()
        .mapNotNull { (label, rows) ->
            val sources = rows.groupBy { it.key.provider }
            if (sources.size < 2 || sources.values.any { it.size != 1 }) return@mapNotNull null
            // A known broad genre and a known style are not interchangeable.
            if (rows.map { it.key.kind }.filter { it != NativeGenreKind.UNSPECIFIED }
                    .distinct().size > 1) return@mapNotNull null
            // Do not suggest equivalence across conflicting explicit markets.
            if (rows.mapNotNull { it.key.storefront }.distinct().size > 1) return@mapNotNull null
            GenreEquivalenceCandidate(label, rows.sortedWith(order))
        }
    val children = admitted.filter { it.parent != null }
        .groupBy { requireNotNull(it.parent) }
        .mapValues { (_, rows) -> rows.sortedWith(order).map { it.key } }
    return InterpretedGenreTaxonomy(admitted, candidates, children)
}
