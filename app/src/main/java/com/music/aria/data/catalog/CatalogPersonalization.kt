package com.music.aria.data.catalog

/**
 * Recommendation V2 (#245) is still isolated. Account settings and session
 * consent alone cannot activate personal catalog surfaces. Keep this closed
 * until the production ranking pipeline has been explicitly integrated.
 */
internal object CatalogPersonalization {
    val enabled: Boolean get() = false

    fun allows(requested: Boolean): Boolean = enabled && requested
}
