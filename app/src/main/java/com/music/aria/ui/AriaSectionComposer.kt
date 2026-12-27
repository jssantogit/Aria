package com.music.aria.ui

/**
 * Pure, provider-neutral section composition. A channel is an admitted source
 * family, not a provider's UI name: the signed Index is one contribution even
 * when it holds many datasets, and each live provider can contribute independent
 * typed streams. Upstream owners remain responsible for capability tickets,
 * scope, evidence and cursor validation. This layer never invents identities.
 */
internal enum class AriaContributionChannel { INDEX, LIVE }
internal data class AriaSectionContribution<T>(
    val family: String,
    val channel: AriaContributionChannel,
    val items: List<T>,
) {
    init { require(family.isNotBlank()) }
}

internal object AriaSectionComposer {
    // Stable section semantics, not a global provider ranking. The optional
    // spatial-audio role is an existing verified catalog extension.
    val genreOrder = listOf(
        "launch", "artists", "albums", "singles", "essentials", "playlists",
        "stations", "spatial", "tracks", "discover", "compilations",
        "live", "remixes", "reissues", "upcoming",
    )

    fun preferredChannel(section: String): AriaContributionChannel = when (section) {
        "artists", "albums", "singles", "essentials", "playlists", "compilations", "live", "remixes", "reissues" ->
            AriaContributionChannel.INDEX
        else -> AriaContributionChannel.LIVE
    }

    /**
     * Fairness is between source families, not the number of shelves they
     * happened to return. Preserve each physical stream's order. An empty
     * preferred family is not a blocker, and the item itself is never rewritten.
     * Only an explicitly scoped identity key may deduplicate across streams;
     * verified cross-source reconciliation remains a separate layer.
     */
    fun <T> compose(
        section: String,
        contributions: List<AriaSectionContribution<T>>,
        identity: (T) -> String,
    ): List<T> {
        val familyStreams = contributions.filter { it.items.isNotEmpty() }
            .groupBy { it.channel to it.family }
            .entries.sortedBy { (key, _) -> if (key.first == preferredChannel(section)) 0 else 1 }
            .map { (_, streams) ->
                weave(streams.map { it.items }).distinctBy(identity)
            }
        return weave(familyStreams).distinctBy(identity)
    }

    private fun <T> weave(streams: List<List<T>>): List<T> {
        val count = streams.maxOfOrNull { it.size } ?: 0
        return buildList {
            for (i in 0 until count) for (stream in streams) {
                if (i < stream.size) add(stream[i])
            }
        }
    }
}
