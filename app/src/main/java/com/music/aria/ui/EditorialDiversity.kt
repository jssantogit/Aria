package com.music.aria.ui

import java.util.Locale

/**
 * Presentation-only diversity over already admitted, source-ranked candidates.
 * The first candidate stays first. Prefer a different credited artist within
 * a bounded prefix, then fill remaining slots in original order. Credit text
 * is a visual grouping hint, never an identity match or admission criterion.
 * Missing credits do not count as evidence of a distinct artist.
 * Never use for observed charts or strictly chronological release rails.
 */
internal fun <T> editorialDiversePrefix(
    ranked: List<T>,
    limit: Int,
    creditKey: (T) -> String?,
): List<T> {
    if (limit <= 0 || ranked.isEmpty()) return emptyList()
    val count = minOf(limit, ranked.size)
    val window = minOf(ranked.size.toLong(), maxOf(12L, count.toLong() * 3)).toInt()
    val chosen = linkedSetOf(0)
    val credits = hashSetOf<String>()
    creditKey(ranked.first())?.takeIf { it.isNotBlank() }?.let(credits::add)
    for (index in 1 until window) {
        if (chosen.size == count) break
        val key = creditKey(ranked[index])?.takeIf { it.isNotBlank() } ?: continue
        if (credits.add(key)) chosen += index
    }
    for (index in 0 until window) {
        if (chosen.size == count) break
        chosen += index
    }
    return chosen.map(ranked::get)
}

internal fun editorialCreditKey(credit: String?): String? =
    credit?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("\\s+"), " ")
        ?.takeIf { it.isNotBlank() }
