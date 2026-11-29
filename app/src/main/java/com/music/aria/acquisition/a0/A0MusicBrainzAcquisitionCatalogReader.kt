package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.CanonicalCatalogDao
import com.music.aria.download.SoulseekDownloadRouting
import java.util.Locale

/** Local MusicBrainz graph only. No provider requests, writes or peer data.
 * A cache miss is not proof of a conflicting catalogue relationship.
 * The graph has no complete exclusive release-label inventory; never
 * manufacture alias evidence from a release title or release group.
 */
internal class A0MusicBrainzAcquisitionCatalogReader(
    private val dao:CanonicalCatalogDao,
) {
    suspend fun lookup(ids:A0CanonicalAcquisitionIntent.CanonicalIds):
        A0CanonicalAcquisitionResolver.Lookup {
        val release=ids.releaseMbid?.lowercase(Locale.ROOT)
            ?:return A0CanonicalAcquisitionResolver.Lookup.Missing
        val recording=ids.recordingMbid?.lowercase(Locale.ROOT)
        val rows=dao.acquisitionReleaseEvidence(release,recording.orEmpty())
        if(rows.isEmpty())return A0CanonicalAcquisitionResolver.Lookup.Missing
        if(rows.size!=1 || rows.any { it.ambiguousRelease || it.ambiguousRecording || it.ambiguousGroup })
            return A0CanonicalAcquisitionResolver.Lookup.Ambiguous
        val evidence=rows.single()
        return A0CanonicalAcquisitionResolver.Lookup.Found(
            A0CanonicalAcquisitionResolver.CatalogFacts(
                releaseMbid=release,
                releaseGroupMbid=evidence.groupMbid,
                recordingMbidsOnRelease=if(recording!=null && evidence.recordingLinked)
                    setOf(recording) else emptySet(),
                uniqueReleaseLabels=emptySet(),
            )
        )
    }

    /** A read-only target for the existing explicit download entry point.
     * The actual UI row and its edition context must supply all three MBIDs.
     * Display titles (including track-position prefixes) are not used.
     */
    class PreparedTrack internal constructor(
        val trackMbid:String,
        val query:String,
        val intent:A0CanonicalAcquisitionIntent,
    ) {
        val authorizesTransfer:Boolean get()=false
        override fun toString()="PreparedCatalogTrack(redacted)"
    }

    suspend fun prepareTrack(
        releaseMbid:String,recordingMbid:String,trackMbid:String,
        expectedGroupMbid:String?=null,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedTrack? {
        fun id(value:String)=value.lowercase(Locale.ROOT).takeIf {
            Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$").matches(it)
        }
        val release=id(releaseMbid) ?:return null
        val recording=id(recordingMbid) ?:return null
        val track=id(trackMbid) ?:return null
        val expected=expectedGroupMbid?.let { id(it) ?:return null }
        val selection=dao.acquisitionTrackSelection(release,recording,track)
            ?:return null
        val group=selection.groupMbid?.let { id(it) ?:return null }
        if(expected!=null && expected!=group)return null
        val title=selection.track.title
        // A compilation's album artist is not the track artist.
        val artist=selection.track.artistDisplay?.takeIf(String::isNotBlank)
            ?:return null
        val album=selection.release.title?.takeIf(String::isNotBlank) ?:return null
        if(album.length>120 || SoulseekDownloadRouting.unsafeIdentity(album))return null
        val query=SoulseekDownloadRouting.automaticQuery(artist,title,true)
            ?:return null
        val duration=selection.track.durationMs?.takeIf { it in 15_000L..7_200_000L }
            ?.let { ((it+500L)/1000L).toInt() }
        val intent=runCatching {
            A0CanonicalAcquisitionIntent.confirmedCatalog(
                title=title,artistCredits=listOf(artist),requestedAlbum=album,
                ids=A0CanonicalAcquisitionIntent.CanonicalIds(recording,release,group),
                strictExactRelease=true,expectedDurationSeconds=duration,quality=quality,
            )
        }.getOrNull() ?:return null
        return PreparedTrack(track,query,intent)
    }

    fun resolver()=A0CanonicalAcquisitionResolver(::lookup)
}
