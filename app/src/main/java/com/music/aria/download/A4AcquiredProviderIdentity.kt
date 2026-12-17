package com.music.aria.download

import com.music.aria.acquisition.a0.A0ItunesNativeEditionProof
import com.music.aria.acquisition.a0.A0AppleMusicNativeEditionProof
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.identity.IsrcNormalizer
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import com.music.aria.ui.screens.CatalogLibraryTrackReference
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Native facts belong to a verified recording observation. Album and UPC
 * are supplied only when an entire edition crosswalk was proven. */
internal data class A4ProviderIdentityObservation(
    val reference:CatalogLibraryTrackReference,
    val albumId:String?=null,
    val artistId:String?=null,
    val upc:String?=null,
)

/** Discovery observations are independent of A3's request identity and peer filenames. */
internal data class A4AcquiredRecordingAnchor(
    val musicBrainzId:String,
    val recording:RecordingEntity,
    val isrc:String?,
    val releaseCandidates:List<String>,
    val musicBrainzArtistIds:List<String>,
) {
    fun reference()=CatalogLibraryTrackReference("musicbrainz",musicBrainzId,
        recording.title,recording.artistDisplay,recording.durationMs,isrc)
}

internal fun acquiredIdentityText(raw:String)=Normalizer.normalize(raw.trim(),Normalizer.Form.NFKC)
    .replace(Regex("\\s+")," ").lowercase(Locale.ROOT)

private val mbidPattern=Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
private fun String?.mbid()=this?.lowercase(Locale.ROOT)?.takeIf(mbidPattern::matches)
private fun JsonObject.string(key:String)=(get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun acquiredIdentityMetadataMatches(recording:RecordingEntity,title:String?,artist:String?,duration:Long?):Boolean {
    val local=recording.durationMs ?:return false
    return !title.isNullOrBlank() && !artist.isNullOrBlank() &&
        recording.title.isNotBlank() && recording.artistDisplay.isNotBlank() &&
        local>0 && duration!=null && duration>0 &&
        acquiredIdentityText(title)==acquiredIdentityText(recording.title) &&
        acquiredIdentityText(artist)==acquiredIdentityText(recording.artistDisplay) &&
        abs(duration.toDouble()-local.toDouble())<=2000
}

/** Exact native Recording response. Release IDs here are discovery candidates, not edition proof. */
internal fun acquiredRecordingAnchor(
    raw:String, expectedMbid:String, local:RecordingEntity, embeddedIsrc:String?,
    localAlbum:String?,
):A4AcquiredRecordingAnchor? = runCatching {
    val row=Json.parseToJsonElement(raw).jsonObject
    if(row.string("id").mbid()!=expectedMbid ||
        (row["video"] as? JsonPrimitive)?.booleanOrNull!=false)return null
    val credit=row["artist-credit"] as? JsonArray ?:return null
    if(credit.isEmpty() || credit.size>16)return null
    val artists=mutableListOf<String>()
    val artist=buildString {
        for(item in credit) {
            val c=item as? JsonObject ?:return null
            val name=c.string("name")?.takeIf { it.isNotBlank() } ?:return null
            val id=(c["artist"] as? JsonObject)?.string("id").mbid() ?:return null
            artists.add(id)
            append(name);append(c.string("joinphrase").orEmpty())
        }
    }
    val duration=(row["length"] as? JsonPrimitive)?.longOrNull
    if(!acquiredIdentityMetadataMatches(local,row.string("title"),artist,duration))return null
    val codes=(row["isrcs"] as? JsonArray)?.map { value ->
        val text=(value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?:return null
        IsrcNormalizer.normalize(text) ?:return null
    }?.distinct() ?:return null
    val localCode=IsrcNormalizer.normalize(embeddedIsrc)
    if(embeddedIsrc!=null && (localCode==null || localCode !in codes))return null
    val releaseRows=(row["releases"] as? JsonArray).orEmpty()
    val releases=if(localAlbum.isNullOrBlank() || releaseRows.size>100)emptyList() else
        releaseRows.mapNotNull { it as? JsonObject }.filter {
            it.string("status").equals("Official",true) &&
                acquiredIdentityText(it.string("title").orEmpty())==acquiredIdentityText(localAlbum)
        }.mapNotNull { it.string("id").mbid() }.distinct()
    A4AcquiredRecordingAnchor(expectedMbid,local,localCode ?:codes.singleOrNull(),
        releases.takeIf { it.size<=4 }.orEmpty(),artists.distinct())
}.getOrNull()

/** Reuse existing provider adapters and their current capability gates. No audio URL or transfer. */
internal class A4AcquiredProviderIdentity(
    private val mb:MusicBrainzClient=MusicBrainzClient(),
    private val ams:AppleMusicWebCatalog=AppleMusicWebCatalog(AppleMusicWebPolicyTransport()),
    private val itunes:ItunesCatalogClient=ItunesCatalogClient(),
    private val graph:MusicBrainzCatalogGraph=MusicBrainzCatalogGraph(),
    private val editionEvidence:AppleAlbumEditionEvidenceSource=MusicBrainzBarcodeEditionEvidenceSource(),
) {
    /** Resolve additional catalog facts from the known requested identity,
     * not a new recording search based on the peer file. */
    suspend fun catalogMusicBrainz(hint:A4AcquiredRequestHint,local:RecordingEntity,
        observedIsrc:String?):A4AcquiredRecordingAnchor? {
        val reference=hint.catalog ?:return null
        val expected=RecordingEntity(local.id,reference.recordingTitle,reference.recordingArtist,
            reference.durationMs ?:local.durationMs)
        val raw=mb.getLimited("recording/${hint.recordingMbid}",mapOf("fmt" to "json",
            "inc" to "artist-credits+isrcs+releases"),MUSICBRAINZ_BOUNDED_RESPONSE_MAX_BYTES,
            ProviderCapability.IDENTITY)
        val anchor=acquiredRecordingAnchor(raw,hint.recordingMbid,expected,observedIsrc,reference.album)
            ?:return null
        // The original edition is already verified independently of these
        // discovery candidates. Keep it first for cross-provider mapping.
        return anchor.copy(releaseCandidates=(listOf(hint.releaseMbid)+anchor.releaseCandidates)
            .distinct().take(4))
    }

    suspend fun musicBrainz(local:RecordingEntity,embeddedMbid:String?,embeddedIsrc:String?,
        album:String?):A4AcquiredRecordingAnchor? {
        val direct=embeddedMbid.mbid()
        val code=IsrcNormalizer.normalize(embeddedIsrc)
        if((embeddedMbid!=null && direct==null) || (embeddedIsrc!=null && code==null))return null
        val duration=local.durationMs?.takeIf { it>0L } ?:return null
        val resolved=if(code!=null) AmsRecordingIdentityResolver(mb).resolve(
            AmsRecordingIdentityClaim(code,local.title,local.artistDisplay,duration)) else null
        // If both tags exist, do not silently discard a conflicting or ambiguous ISRC.
        if(code!=null && (resolved==null || (direct!=null && direct!=resolved)))return null
        val id=direct ?:resolved ?:return null
        val raw=mb.getLimited("recording/$id",mapOf("fmt" to "json","inc" to "artist-credits+isrcs+releases"),
            MUSICBRAINZ_BOUNDED_RESPONSE_MAX_BYTES,ProviderCapability.IDENTITY)
        return acquiredRecordingAnchor(raw,id,local,code,album)
    }

    suspend fun appleMusic(anchor:A4AcquiredRecordingAnchor,storefront:String,
        hint:A4AcquiredRequestHint?=null,allowEdition:Boolean=false,current:()->Boolean):List<A4ProviderIdentityObservation> {
        if(allowEdition) {
            val exact=appleEdition(anchor,storefront,hint,current)
            if(exact.isNotEmpty() || !current())return exact
        }
        val code=anchor.isrc ?:return emptyList()
        val original=hint?.nativeTrackId("APPLE_MUSIC")
        val originalAlbum=hint?.nativeAlbumId("APPLE_MUSIC")
        if(hint!=null && original!=null && originalAlbum!=null && hint.storefront==storefront && current()) {
            val observation=try { ams.songCollections(original,storefront) }
                catch(cancelled:CancellationException) { throw cancelled }
                catch(_:Exception) { null }
            val row=observation?.song
            if(!current())return emptyList()
            if(observation!=null && row!=null && row.scopedId==hint.sourceSlotKey &&
                originalAlbum in observation.albumIds &&
                IsrcNormalizer.normalize(row.isrc)==code &&
                acquiredIdentityMetadataMatches(anchor.recording,row.title,row.artistName,row.durationMillis)) {
                return listOf(A4ProviderIdentityObservation(CatalogLibraryTrackReference(
                    "apple_music_web",row.scopedId,row.title,row.artistName.orEmpty(),row.durationMillis,code),
                    artistId=row.artistId?.takeIf { it.matches(Regex("^[0-9]+$")) }?.let {
                        "apple_music_web:$storefront:artist:$it"
                    }))
            }
        }
        // Use the existing native search as candidate discovery only. The
        // exact ISRC plus full credit, title and duration are mandatory.
        val query=(anchor.recording.title+" "+anchor.recording.artistDisplay)
            .takeIf { it.length<=120 && it.none(Char::isISOControl) } ?:return emptyList()
        val found=linkedMapOf<String,AppleMusicWebItem>()
        var cursor:String?=null
        for(page in 1..3) {
            if(!current())return emptyList()
            val result=ams.search(AppleMusicWebKind.SONG,query,storefront,page,25,cursor)
            if(!current() || result.unresolvedReferences!=0)return emptyList()
            for(row in result.items) {
                if(row.kind!=AppleMusicWebKind.SONG || row.storefront!=storefront ||
                    IsrcNormalizer.normalize(row.isrc)!=code ||
                    !acquiredIdentityMetadataMatches(anchor.recording,row.title,row.artistName,row.durationMillis))
                    continue
                val old=found.put(row.scopedId,row)
                if(old!=null && old!=row)return emptyList()
            }
            if(!result.hasMore) {
                // A single independently corroborated ID avoids accidental
                // cross-edition or storefront substitution in this first pass.
                val song=found.values.singleOrNull() ?:return emptyList()
                return listOf(A4ProviderIdentityObservation(CatalogLibraryTrackReference(
                    "apple_music_web",song.scopedId,song.title,song.artistName.orEmpty(),song.durationMillis,code),
                    artistId=song.artistId?.takeIf { it.matches(Regex("^[0-9]+$")) }?.let {
                        "apple_music_web:$storefront:artist:$it"
                    }))
            }
            cursor=result.nextCursor ?:return emptyList()
        }
        return emptyList()
    }

    /** If ISRC is absent, prove the exact native album and slot instead of
     * accepting a title-only match. Candidate album IDs are only nominations. */
    private suspend fun appleEdition(anchor:A4AcquiredRecordingAnchor,storefront:String,
        hint:A4AcquiredRequestHint?,current:()->Boolean):List<A4ProviderIdentityObservation> {
        val candidates=linkedSetOf<String>()
        hint?.takeIf { it.storefront==storefront }?.nativeAlbumId("APPLE_MUSIC")?.let(candidates::add)
        for(releaseId in anchor.releaseCandidates) {
            if(!current())return emptyList()
            val detail=(graph.lookupRelease(releaseId) as? MusicBrainzCatalogGraphResult.Success)?.value
                ?:continue
            if(detail.musicBrainzId!=releaseId)continue
            candidates.addAll(detail.linkedAppleAlbumIds.filter { it>0 }.map(Long::toString))
            if(candidates.size>4)return emptyList()
        }
        if(candidates.isEmpty())return emptyList()
        val search=MusicBrainzCatalogSearch(mb,ProviderCapability.EDITORIAL_DISCOGRAPHY)
        val found=linkedMapOf<String,A4ProviderIdentityObservation>()
        for(albumId in candidates) {
            if(!current())return emptyList()
            val session=A0AppleMusicNativeEditionProof.open(ProviderRuntime.gateOrNull(),
                "acquired-identity-v1",current) ?:return emptyList()
            val outcome=ams.albumOutcome(albumId,storefront)
            val album=session.exactAlbum(storefront,albumId,outcome) ?:continue
            val barcode=album.identity.upc ?:continue
            val hits=collectCompleteMusicBrainzEditionCandidates(1,{true},{limit,offset ->
                search.searchReleasesByBarcode(barcode,limit,offset)
            }) ?:continue
            val hit=hits.singleOrNull() ?:continue
            if(hit.musicBrainzId !in anchor.releaseCandidates)continue
            val detail=(graph.lookupRelease(hit.musicBrainzId) as? MusicBrainzCatalogGraphResult.Success)?.value
                ?:continue
            val proof=session.project(storefront,albumId,outcome,listOf(detail),true) ?:continue
            val slot=proof.crosswalk.claims.singleOrNull {
                it.slot.recordingMbid==anchor.musicBrainzId &&
                    it.evidence==com.music.aria.acquisition.a0.A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT
            } ?:continue
            val row=album.tracks.singleOrNull { it.scopedId==slot.sourceKey } ?:continue
            if(!acquiredIdentityMetadataMatches(anchor.recording,row.title,row.artistName,row.durationMillis))continue
            val code=IsrcNormalizer.normalize(row.isrc)
            if(code!=null && anchor.isrc!=null && code!=anchor.isrc)continue
            val observation=A4ProviderIdentityObservation(
                CatalogLibraryTrackReference("apple_music_web",row.scopedId,row.title,
                    row.artistName.orEmpty(),row.durationMillis,code ?:anchor.isrc),
                album.identity.scopedId,row.artistId?.takeIf { it.matches(Regex("^[0-9]+$")) }?.let {
                    "apple_music_web:$storefront:artist:$it"
                },barcode)
            if(!session.isCurrent())return emptyList()
            val old=found.put(row.scopedId,observation)
            if(old!=null && old!=observation)return emptyList()
        }
        return listOfNotNull(found.values.singleOrNull()).takeIf { current() }.orEmpty()
    }

    suspend fun itunes(anchor:A4AcquiredRecordingAnchor,storefront:String,
        hint:A4AcquiredRequestHint?=null,current:()->Boolean):List<A4ProviderIdentityObservation> {
        if(anchor.releaseCandidates.isEmpty())return emptyList()
        val found=linkedMapOf<String,A4ProviderIdentityObservation>()
        val albumIds=linkedSetOf<Long>()
        val original=hint?.takeIf { it.storefront==storefront }?.nativeAlbumId("ITUNES")?.toLongOrNull()
        original?.let(albumIds::add)
        for(releaseId in anchor.releaseCandidates) {
            if(!current())return emptyList()
            val detail=(graph.lookupRelease(releaseId) as? MusicBrainzCatalogGraphResult.Success)?.value
                ?:return emptyList()
            if(detail.musicBrainzId!=releaseId || !detail.status.equals("Official",true) ||
                detail.isVideoOnlyContent==true || !detail.hasCompleteTracklist ||
                !detail.completeness.countsExplicitAndExact || !detail.completeness.positionsExplicitUnique ||
                !detail.completeness.offsetsValid ||
                detail.tracks.count { it.recordingMbid==anchor.musicBrainzId }!=1)continue
            // Direct MB links nominate iTunes candidates, not recording IDs.
            albumIds.addAll(detail.linkedAppleAlbumIds.filter { it>0 })
            if(albumIds.size>4)return emptyList()
            val barcode=detail.barcode?.takeIf { Regex("^[0-9]{8,14}$").matches(it) }
            if(barcode!=null) {
                val lookup=itunes.lookupUpc(barcode,storefront) as? ItunesCatalogResult.Success
                    ?:return emptyList()
                if(lookup.possiblyTruncated)return emptyList()
                albumIds.addAll(lookup.items.filter { it.type==ItunesCatalogItemType.ALBUM &&
                    it.storefront==storefront }.map { it.id })
                if(albumIds.size>4)return emptyList()
            }
        }
        for(albumId in albumIds) {
            if(!current())return emptyList()
            val session=A0ItunesNativeEditionProof.open(ProviderRuntime.gateOrNull(),
                "acquired-identity-v1",current) ?:return emptyList()
            val lookup=itunes.lookupAlbum(albumId,storefront)
            val album=session.exactAlbum(storefront,albumId,lookup) ?:continue
            val candidates=editionEvidence.discover(album) ?:continue
            if(!session.isCurrent())return emptyList()
            val proof=session.project(storefront,albumId,lookup,candidates.editions,true,
                candidates.verifiedAppleUpc) ?:continue
            if(proof.canonical.releaseMbid !in anchor.releaseCandidates)continue
            val slot=proof.crosswalk.claims.singleOrNull {
                it.slot.recordingMbid==anchor.musicBrainzId &&
                    it.evidence==com.music.aria.acquisition.a0.A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT
            } ?:continue
            val row=album.tracks.singleOrNull { it.scopedId==slot.sourceKey } ?:continue
            if(!acquiredIdentityMetadataMatches(anchor.recording,row.title,row.artistName,row.durationMs))continue
            val reference=CatalogLibraryTrackReference("itunes",row.scopedId,row.title,
                row.artistName.orEmpty(),row.durationMs,anchor.isrc)
            val observation=A4ProviderIdentityObservation(reference,
                "itunes:$storefront:album:$albumId",
                row.artistId?.takeIf { it>0 }?.let { "itunes:$storefront:artist:$it" },
                candidates.verifiedAppleUpc ?:album.upc)
            if(original==albumId && hint!=null && hint.sourceSlotKey==reference.externalId &&
                proof.canonical.releaseMbid==hint.releaseMbid && current())return listOf(observation)
            val old=found.put(reference.externalId,observation)
            if(old!=null && old!=observation)return emptyList()
        }
        return listOfNotNull(found.values.singleOrNull()).takeIf { current() }.orEmpty()
    }
}
