package com.music.aria.data.settings

/**
 * One user-facing preference for downloads from every source.
 *
 * Providers apply the best supported rendition, never fabricate a codec,
 * perform an implicit conversion or claim that a lossy M4A is ALAC.
 */
enum class DownloadQualityProfile(val label:String,val explanation:String) {
    HI_RES("Hi-Res", "Sem perdas: FLAC/WAV, pelo menos 24 bits e acima de 48 kHz"),
    LOSSLESS("Sem perdas", "FLAC/WAV sem perdas, sem resolução mínima"),
    HIGH_QUALITY("Alta qualidade", "MP3 320, AAC 256, Opus ≥160 ou Ogg Vorbis ≥192 kbps, conforme suporte real da fonte"),
    CUSTOM("Personalizado", "Escolher formato, bitrate, frequência em kHz e profundidade em bits"),
    ;
    companion object {
        fun parse(raw:String?):DownloadQualityProfile =
            entries.firstOrNull { it.name==raw } ?: LOSSLESS
        fun fromLegacy(legacy:DownloadQuality):DownloadQualityProfile=when(legacy) {
            DownloadQuality.STANDARD,DownloadQuality.HIGH->HIGH_QUALITY
            DownloadQuality.LOSSLESS->LOSSLESS
        }
    }

    /** Adapter only for providers still consuming the historic three-rung enum. */
    fun legacyQuality(custom:DownloadCustomOptions):DownloadQuality=when(this) {
        HI_RES,LOSSLESS->DownloadQuality.LOSSLESS
        HIGH_QUALITY->DownloadQuality.HIGH
        CUSTOM->if(custom.format in setOf("flac","wav","alac"))
            DownloadQuality.LOSSLESS else DownloadQuality.HIGH
    }
}

data class DownloadCustomOptions(
    val format:String="mp3",
    val bitrateKbps:Int?=320,
    val sampleRateHz:Int?=null,
    val bitDepth:Int?=null,
) {
    init {
        require(format in setOf("mp3","flac","wav","aac","opus","ogg","m4a"))
        require(bitrateKbps==null || bitrateKbps in 32..1536)
        require(sampleRateHz==null || sampleRateHz in 8000..384000)
        require(bitDepth==null || bitDepth in 8..32)
    }
    companion object {
        val supportedFormats = listOf("mp3", "aac", "opus", "ogg", "flac", "wav")
        fun bitratesFor(format: String): List<Int> = when (format) {
            "mp3" -> listOf(128, 160, 192, 224, 256, 320)
            "aac" -> listOf(128, 160, 192, 256, 320)
            "opus" -> listOf(96, 128, 160, 192, 256, 320)
            "ogg" -> listOf(128, 160, 192, 256, 320)
            else -> emptyList()
        }
        fun forFormat(format: String): DownloadCustomOptions {
            require(format in supportedFormats)
            return DownloadCustomOptions(format = format, bitrateKbps = when (format) {
                "mp3" -> 320
                "aac" -> 256
                "opus" -> 160
                "ogg" -> 192
                else -> null
            })
        }
    }
    val isCurrentlySupportedForSoulseek:Boolean get() = format in supportedFormats
    val description:String get() = buildString {
        append(format.uppercase())
        if(format in setOf("mp3","aac","opus","ogg","m4a"))
            bitrateKbps?.let { append(" · $it kbps") }
        else {
            sampleRateHz?.let { hz ->
                val whole=hz/1000
                val fraction=(hz%1000).toString().padStart(3,'0').trimEnd('0')
                append(" · $whole" + (if(fraction.isNotEmpty()) ",$fraction" else "") + " kHz")
            }
            bitDepth?.let { append(" · $it bits") }
        }
    }
}
