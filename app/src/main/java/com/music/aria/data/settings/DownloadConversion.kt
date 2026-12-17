package com.music.aria.data.settings

/** Output encoding is independent from the quality we accept from a source. */
enum class DownloadConversionFormat(
    val id: String,
    val label: String,
    val extension: String,
    val encoderMime: String,
    val defaultBitrateKbps: Int,
    val bitrateChoices: List<Int>,
) {
    MP3("mp3", "MP3", "mp3", "audio/mpeg", 320, listOf(192, 256, 320)),
    AAC_M4A("m4a_aac", "AAC · M4A", "m4a", "audio/mp4a-latm", 256, listOf(160, 192, 256, 320)),
    VORBIS_OGG("vorbis_ogg", "Ogg Vorbis", "ogg", "audio/vorbis", 192, listOf(160, 192, 256, 320)),
    OPUS("opus", "Opus", "opus", "audio/opus", 160, listOf(96, 128, 160, 192, 256)),
    ;

    companion object {
        fun parse(raw: String?): DownloadConversionFormat =
            entries.firstOrNull { it.id == raw } ?: AAC_M4A
    }
}

data class DownloadConversionOptions(
    val enabled: Boolean = false,
    val format: DownloadConversionFormat = DownloadConversionFormat.AAC_M4A,
    val bitrateKbps: Int = format.defaultBitrateKbps,
    val keepOriginal: Boolean = true,
) {
    init {
        require(bitrateKbps in format.bitrateChoices)
    }

    fun withFormat(value: DownloadConversionFormat) = copy(
        format = value,
        bitrateKbps = value.defaultBitrateKbps,
    )
}
