package com.music.aria.playback

import com.music.aria.data.model.ArtistRef
import com.music.aria.data.model.PlaybackSourceType
import com.music.aria.data.model.QueueTier
import com.music.aria.data.model.Song
import kotlinx.serialization.Serializable

/** Legacy compatibility rows only. Canonical identity rows MUST use the
 * locator-free metadata schema in CanonicalQueueSnapshotCodec. V1 omits
 * fields introduced in V2; nullable defaults preserve its JSON shape. */
@Serializable
internal data class LegacyQueueSongSnapshot(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val durationText: String? = null,
    val artistId: String? = null,
    val artists: List<LegacyQueueArtistSnapshot> = emptyList(),
    val albumId: String? = null,
    val albumName: String? = null,
    val isVideo: Boolean = false,
    val isVideoOrigin: Boolean = false,
    val setVideoId: String? = null,
    val queueTier: String = QueueTier.CONTEXT.name,
    val queueEntryId: String? = null,
    val radioName: String? = null,
    val localUri: String? = null,
    val downloadFormat: String? = null,
    val localPath: String? = null,
    val localDateAddedSeconds: Long? = null,
    val localDateModifiedSeconds: Long? = null,
    val sourceQuality: String? = null,
    val isExplicit: Boolean? = null,
    val playbackSource: String? = null,
    val playbackSourceType: String? = null,
    val playbackSourceId: String? = null,
    val catalogRecordingSourceId: String? = null,
    val isAudioPreview: Boolean? = null,
) {
    fun toSong(includeExtendedMetadata: Boolean = true): Song? {
        if (videoId.isBlank()) return null
        val tier = runCatching { QueueTier.valueOf(queueTier) }.getOrNull() ?: return null
        val sourceType = playbackSourceType?.let {
            runCatching { PlaybackSourceType.valueOf(it) }.getOrNull()
        }
        if (playbackSourceType != null && sourceType == null) return null
        return Song(
            videoId = videoId,
            title = title,
            artist = artist,
            thumbnailUrl = thumbnailUrl,
            durationText = durationText,
            artistId = artistId,
            artists = artists.map { ArtistRef(it.name, it.browseId) },
            albumId = albumId,
            albumName = albumName,
            isVideo = isVideo,
            isVideoOrigin = isVideoOrigin,
            setVideoId = setVideoId,
            queueTier = tier,
            queueEntryId = queueEntryId,
            radioName = radioName,
            localUri = localUri,
            downloadFormat = downloadFormat,
            localPath = localPath,
            localDateAddedSeconds = localDateAddedSeconds,
            localDateModifiedSeconds = localDateModifiedSeconds,
            sourceQuality = sourceQuality,
            isExplicit = isExplicit,
            playbackSource = playbackSource,
            playbackSourceType = sourceType,
            playbackSourceId = playbackSourceId,
            catalogRecordingSourceId = catalogRecordingSourceId.takeIf { includeExtendedMetadata },
            isAudioPreview = includeExtendedMetadata && isAudioPreview == true,
        )
    }

    companion object {
        fun from(song: Song, includeExtendedMetadata: Boolean = true) = LegacyQueueSongSnapshot(
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            thumbnailUrl = song.thumbnailUrl,
            durationText = song.durationText,
            artistId = song.artistId,
            artists = song.artists.map { LegacyQueueArtistSnapshot(it.name, it.browseId) },
            albumId = song.albumId,
            albumName = song.albumName,
            isVideo = song.isVideo,
            isVideoOrigin = song.isVideoOrigin,
            setVideoId = song.setVideoId,
            queueTier = song.queueTier.name,
            queueEntryId = song.queueEntryId,
            radioName = song.radioName,
            localUri = song.localUri,
            downloadFormat = song.downloadFormat,
            localPath = song.localPath,
            localDateAddedSeconds = song.localDateAddedSeconds,
            localDateModifiedSeconds = song.localDateModifiedSeconds,
            sourceQuality = song.sourceQuality,
            isExplicit = song.isExplicit,
            playbackSource = song.playbackSource,
            playbackSourceType = song.playbackSourceType?.name,
            playbackSourceId = song.playbackSourceId,
            catalogRecordingSourceId = song.catalogRecordingSourceId.takeIf { includeExtendedMetadata },
            isAudioPreview = song.isAudioPreview.takeIf { includeExtendedMetadata },
        )
    }
}

@Serializable
internal data class LegacyQueueArtistSnapshot(val name: String, val browseId: String?)
