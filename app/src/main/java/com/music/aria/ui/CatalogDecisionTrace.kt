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

    fun begin(provider: ProviderKey?, surface: CatalogEditorialSurface?, operation: String): Flow? {
        val target = sink ?: return null
        if (!target.enabled()) return null
        val source = when (provider) {
            BuiltInProviderKeys.APPLE_MUSIC_WEB -> "ams"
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
                  shelf: HomeShelf? = null, position: Int? = null) {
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
            target.record(fields)
        }
    }
}
