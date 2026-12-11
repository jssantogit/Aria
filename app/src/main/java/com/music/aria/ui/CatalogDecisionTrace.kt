package com.music.aria.ui

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import java.util.concurrent.atomic.AtomicLong

/** Runtime-only, opt-in sink. Pure catalog tests do not need Android diagnostics. */
internal object CatalogDecisionTrace {
    internal interface Sink {
        fun enabled(): Boolean
        fun record(fields: Map<String, String>)
    }

    @Volatile var sink: Sink? = null
    private val counter = AtomicLong()
    private val salt by lazy { java.util.UUID.randomUUID().toString() }

    fun enabled(): Boolean = sink?.enabled() == true

    /** Scope is a public genre label, never a user query or raw route in output. */
    fun scopeRef(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest((salt + "|" + value).toByteArray(Charsets.UTF_8))
        .take(12).joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }

    fun recordAggregate(fields: Map<String, String>) {
        val target = sink ?: return
        if (target.enabled()) target.record(fields)
    }

    fun begin(provider: ProviderKey?, surface: CatalogEditorialSurface?, operation: String): Flow? {
        val target = sink ?: return null
        if (!target.enabled()) return null
        val source = when (provider) {
            BuiltInProviderKeys.APPLE_MUSIC_WEB -> "ams"
            BuiltInProviderKeys.MUSICBRAINZ -> "musicbrainz"
            BuiltInProviderKeys.ITUNES -> "itunes"
            BuiltInProviderKeys.DISCOGS -> "discogs"
            null -> "none"
            else -> "other"
        }
        return Flow(target, "catalog_" + counter.incrementAndGet(), source, surface?.name ?: "unspecified", operation)
    }

    internal class Flow(
        private val target: Sink,
        private val id: String,
        private val provider: String,
        private val surface: String,
        private val operation: String,
    ) {
        fun event(stage: String, reason: String, input: Int? = null, output: Int? = null,
                  shelf: HomeShelf? = null, position: Int? = null,
                  counts: Map<String, Int> = emptyMap()) {
            if (!target.enabled()) return
            val fields = linkedMapOf("catalogFlow" to id, "catalogProvider" to provider,
                "surface" to surface, "operation" to operation, "stage" to stage, "reason" to reason)
            input?.let { fields["inputCount"] = it.toString() }
            output?.let { fields["outputCount"] = it.toString() }
            shelf?.let {
                fields["role"] = it.catalogRole?.moduleId ?: "untyped"
                fields["cards"] = it.items.size.toString()
                fields["artworkDeclared"] = it.items.count { card -> !card.thumbnailUrl.isNullOrBlank() }.toString()
                fields["nativeDestination"] = (!it.moreBrowseId.isNullOrBlank()).toString()
            }
            position?.let { fields["position"] = it.toString() }
            counts.forEach { (key, value) -> fields[key] = value.toString() }
            target.record(fields)
        }
    }
}
