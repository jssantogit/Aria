package com.music.aria.download

import com.music.aria.data.catalog.LocalRecordingIdentityEvidenceEntity

/** Typed, asset-scoped catalog-derived facts. Never claim a native file tag
 * or overwrite the original canonical artist/edition/track tables.
 */
internal object A4AcquiredBibliographicEvidence {
    private val mbid=Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
    private val date=Regex("^[0-9]{4}(?:-[0-9]{2}(?:-[0-9]{2})?)?$")
    fun providerRows(asset:String,fingerprint:String,observation:A4ProviderIdentityObservation):
        List<LocalRecordingIdentityEvidenceEntity> {
        val ref=observation.reference
        val provider=ref.providerKey.takeIf { it in setOf("musicbrainz","apple_music_web","itunes") }
            ?:return emptyList()
        val values=linkedSetOf<Pair<String,String>>()
        fun add(kind:String,value:String?) {
            if(value!=null && value.length in 1..512 && !value.any(Char::isISOControl))values.add(kind to value)
        }
        add("$provider:track",ref.externalId)
        add("$provider:album",observation.albumId)
        add("$provider:artist",observation.artistId)
        add("$provider:upc",observation.upc?.takeIf { it.matches(Regex("^[0-9]{8,14}$")) })
        add("$provider:isrc",com.music.aria.data.catalog.identity.IsrcNormalizer.normalize(ref.isrc))
        return values.map { (kind,value) ->
            LocalRecordingIdentityEvidenceEntity(asset,"acquired-bibliography:$kind",value,fingerprint)
        }
    }

    fun nativeRows(asset:String,fingerprint:String,hint:A4AcquiredNativeRequestHint):
        List<LocalRecordingIdentityEvidenceEntity> {
        val ref=hint.catalog
        val values=linkedSetOf<Pair<String,String>>()
        fun add(kind:String,value:String?) {
            if(value!=null && value.length in 1..512 && !value.any(Char::isISOControl))
                values.add(kind to value)
        }
        add("release-native",hint.albumKey)
        add("apple_music_web:album",hint.albumKey)
        add("apple_music_web:track",hint.slotKey)
        add("apple_music_web:isrc",com.music.aria.data.catalog.identity.IsrcNormalizer.normalize(hint.isrc))
        add("release-type",ref.releaseType?.takeIf { it in setOf("Album","EP","Single") })
        add("release-date",ref.releaseDate?.takeIf(date::matches))
        add("disc",hint.disc.toString())
        add("track",hint.track.toString())
        add("album-artist",ref.albumArtist)
        ref.genres.take(32).forEach { add("genre",it) }
        return values.map { (kind,value) ->
            LocalRecordingIdentityEvidenceEntity(asset,"acquired-bibliography:$kind",value,fingerprint)
        }
    }

    fun rows(asset:String,fingerprint:String,hint:A4AcquiredRequestHint):
        List<LocalRecordingIdentityEvidenceEntity> {
        val ref=hint.catalog ?:return emptyList()
        val values=linkedSetOf<Pair<String,String>>()
        fun add(kind:String,value:String?) {
            if(value!=null && value.length in 1..512 && !value.any(Char::isISOControl))
                values.add(kind to value)
        }
        fun id(kind:String,value:String?)=add(kind,value?.takeIf(mbid::matches))
        id("recording-mbid",hint.recordingMbid)
        id("release-mbid",hint.releaseMbid)
        id("track-mbid",hint.trackMbid)
        id("group-mbid",hint.groupMbid)
        ref.trackArtistMbids.take(32).forEach { id("track-artist-mbid",it) }
        ref.albumArtistMbids.take(32).forEach { id("album-artist-mbid",it) }
        add("release-type",ref.releaseType?.takeIf { it in setOf("Album","EP","Single","Broadcast","Other") })
        add("release-date",ref.releaseDate?.takeIf(date::matches))
        add("original-release-date",ref.originalReleaseDate?.takeIf(date::matches))
        add("disc",ref.disc?.takeIf { it in 1..999 }?.toString())
        add("track",ref.track?.takeIf { it in 1..9999 }?.toString())
        add("album-artist",ref.albumArtist)
        ref.genres.take(32).forEach { add("genre",it) }
        val source=when(hint.sourceProvider) {
            "APPLE_MUSIC" -> "apple_music_web"
            "ITUNES" -> "itunes"
            else -> null
        }
        if(source!=null && hint.nativeTrackId(checkNotNull(hint.sourceProvider))!=null) {
            add("$source:album",hint.sourceReleaseKey)
            add("$source:track",hint.sourceSlotKey)
        }
        return values.map { (kind,value) ->
            LocalRecordingIdentityEvidenceEntity(asset,"acquired-bibliography:$kind",value,fingerprint)
        }
    }
}
