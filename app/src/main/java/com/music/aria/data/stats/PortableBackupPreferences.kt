package com.music.aria.data.stats

import com.music.aria.data.settings.AudioQuality
import com.music.aria.data.settings.AutomixPerformanceMode
import com.music.aria.data.settings.DownloadQuality
import com.music.aria.data.settings.LibraryViewType
import com.music.aria.data.settings.LocalMusicSort
import com.music.aria.data.settings.OutputPcmMode
import com.music.aria.data.settings.ThemeMode
import com.music.aria.ui.components.CompactRatingStyle

/** Positive allowlist: device locations, account selections, tokens, and downloaded media never cross here. */
internal object PortableBackupPreferences {
    private val keys = mapOf(
        BackupComponent.APPEARANCE to mapOf(
            "theme_mode" to "string", "compact_rating_style" to "string",
            "reduce_animation" to "bool", "reduce_dynamic_blur" to "bool", "liquid_glass" to "bool",
            "show_nerd_stats" to "bool", "hide_volume_bar" to "bool",
            "hide_status_bar_in_player" to "bool", "hide_song_status" to "bool",
            "show_queue_history" to "bool", "lyrics_blur" to "bool",
            "animated_canvas" to "bool", "full_bleed_artwork" to "bool", "legacy_mesh_gradient" to "bool",
            "local_music_view_type" to "string", "home_recents_view_type" to "string",
        ),
        BackupComponent.PLAYBACK to mapOf(
            "audio_quality_wifi" to "string", "audio_quality_cellular" to "string",
            "crossfade_seconds" to "int", "pause_resume_fade_ms" to "int", "smart_fade_enabled" to "bool",
            "automix_performance_mode" to "string", "skip_silence" to "bool", "output_pcm_mode" to "string",
            "prefer_usb_dac" to "bool", "playback_speed" to "float",
            "autoplay" to "bool", "shuffle_enabled" to "bool", "repeat_mode" to "int",
            "stop_on_task_removed" to "bool", "swipe_to_play_next" to "bool",
            "dont_repeat_suggestions" to "bool", "prefer_music_only" to "bool", "smart_version_alignment" to "bool",
            "upgrade_length_slack_seconds" to "int", "lyrics_offset_ms" to "int", "synced_lyrics" to "bool",
            "prioritize_syllable_sync" to "bool",
        ),
        BackupComponent.DOWNLOADS to mapOf(
            "audio_quality_download" to "string", "wifi_only_downloads" to "bool", "export_downloads" to "bool",
            "downloaded_music_sort" to "string", "downloaded_music_view_type" to "string",
        ),
    )

    private val stringValues: Map<String, Set<String>> = mapOf(
        "theme_mode" to ThemeMode.entries.map { it.name }.toSet(),
        "compact_rating_style" to CompactRatingStyle.entries.map { it.name }.toSet(),
        "local_music_view_type" to LibraryViewType.entries.map { it.name }.toSet(),
        "home_recents_view_type" to LibraryViewType.entries.map { it.name }.toSet(),
        "audio_quality_wifi" to AudioQuality.entries.map { it.name }.toSet(),
        "audio_quality_cellular" to AudioQuality.entries.map { it.name }.toSet(),
        "automix_performance_mode" to AutomixPerformanceMode.entries.map { it.name }.toSet(),
        "output_pcm_mode" to OutputPcmMode.entries.map { it.name }.toSet(),
        "audio_quality_download" to DownloadQuality.entries.map { it.name }.toSet(),
        "downloaded_music_sort" to LocalMusicSort.entries.map { it.name }.toSet(),
        "downloaded_music_view_type" to LibraryViewType.entries.map { it.name }.toSet(),
    )

    private fun valid(key: String, type: String, value: Backup.PrefValue): Boolean =
        type == value.type && when (val decoded = value.decoded()) {
            is String -> decoded in stringValues.getValue(key)
            is Float -> key == "playback_speed" && decoded in 0.25f..4.0f
            is Int -> when (key) {
                "crossfade_seconds" -> decoded in 0..12
                "pause_resume_fade_ms" -> decoded in 0..600
                "repeat_mode" -> decoded in 0..2
                "upgrade_length_slack_seconds" -> decoded in 0..10
                "lyrics_offset_ms" -> decoded in -5_000..5_000
                else -> false
            }
            is Boolean -> true
            else -> false
        }

    fun validate(component: BackupComponent, values: Map<String, Backup.PrefValue>) {
        val allowed = keys.getValue(component)
        require(values.all { (key, value) -> allowed[key]?.let { valid(key, it, value) } == true }) {
            "Invalid portable preference"
        }
    }

    fun fromLegacy(values: Map<String, Backup.PrefValue>): Map<BackupComponent, Map<String, Backup.PrefValue>> {
        require(values.values.all { it.decoded() != null }) { "Invalid backup preference" }
        val migrated = values.toMutableMap()
        values["audio_quality"]?.let { old ->
            for (key in listOf("audio_quality_wifi", "audio_quality_cellular")) {
                if (valid(key, "string", old)) migrated.putIfAbsent(key, old)
            }
        }
        return keys.mapValues { (_, allowed) ->
            migrated.filter { (key, value) -> allowed[key]?.let { valid(key, it, value) } == true }
        }.filterValues { it.isNotEmpty() }
    }

    fun snapshot(component: BackupComponent, values: Map<String, Any?>): Map<String, Backup.PrefValue> =
        keys.getValue(component).mapNotNull { (key, type) ->
            Backup.PrefValue.of(values[key])?.takeIf { valid(key, type, it) }?.let { key to it }
        }.toMap()
}
