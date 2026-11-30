package com.music.aria.data.catalog.metadata

/** Process-local anonymous resolution evidence, separate from CDN/Coil. */
internal object AppleArtworkResolutionTelemetry {
    enum class Stage {
        GROUP_REQUEST, GROUP_POLICY_DENIED, GROUP_SOURCE_UNAVAILABLE,
        GROUP_NO_UNIQUE_EDITION, GROUP_EDITION_REJECTED, GROUP_VERIFIED,
        EDITION_REQUEST, EDITION_POLICY_DENIED, EDITION_SOURCE_UNAVAILABLE,
        EDITION_IDENTITY_REJECTED, EDITION_NO_LINK_OR_BARCODE,
        EDITION_LINK_VERIFIED, EDITION_BARCODE_REJECTED, EDITION_BARCODE_VERIFIED,
    }
    private val counts = java.util.concurrent.atomic.AtomicLongArray(Stage.entries.size)
    fun record(stage: Stage) { counts.incrementAndGet(stage.ordinal) }
    fun lines(): List<String> = Stage.entries.map {
        "apple_artwork_resolution_" + it.name.lowercase(java.util.Locale.ROOT) +
            "=" + counts.get(it.ordinal)
    }
}
