package com.music.aria.download

import android.content.Context
import androidx.room.withTransaction
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.metadata.MusicBrainzClient
import com.music.aria.data.catalog.metadata.ItunesCatalogClient
import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.catalog.metadata.ItunesCatalogResult
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebPolicyTransport
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.ui.canonicalAllExploreGenres
import com.music.aria.ui.canonicalMusicBrainzGenreLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.util.Locale
import java.io.IOException

/** Snapshot of the exact previously admitted catalog slot. No peer metadata. */
@Serializable
internal data class A4CatalogAcquisitionReference(
    val title:String,
    val artist:String,
    val album:String,
    val albumArtist:String,
    val durationMs:Long?,
    val track:Int?,
    val disc:Int?,
    val multiDisc:Boolean,
    val releaseType:String?,
    val releaseDate:String?,
    val artworkUri:String?,
    val genre:String?=null,
    val subgenre:String?=null,
    val genres:List<String> = emptyList(),
    val recordingTitle:String=title,
    val recordingArtist:String=artist,
    val trackArtistMbids:List<String> = emptyList(),
    val albumArtistMbids:List<String> = emptyList(),
    val trackArtistNames:List<String> = emptyList(),
    val albumArtistNames:List<String> = emptyList(),
    val originalReleaseDate:String?=null,
) {
    fun releaseLayout()=A4CatalogStorageLayout.Release(genre,subgenre,albumArtist,
        releaseType,album,multiDisc)
}

internal object A4CatalogAcquisitionReferences {
    suspend fun read(db:CanonicalCatalogDatabase,entry:SoulseekBatchPlan.Entry):A4CatalogAcquisitionReference? =
        db.withTransaction {
            if(!entry.canonicalMetadataMatches())return@withTransaction null
            val prepared=entry.prepared ?:return@withTransaction null
            val intent=prepared.intent
            val ids=intent.ids ?:return@withTransaction null
            val release=ids.releaseMbid ?:return@withTransaction null
            val recording=ids.recordingMbid ?:return@withTransaction null
            val group=ids.releaseGroupMbid ?:return@withTransaction null
            val dao=db.catalogDao()
            val selection=dao.acquisitionTrackSelection(release,recording,prepared.trackMbid)
                ?:return@withTransaction null
            val row=selection.track
            if(selection.groupMbid!=group || row.recordingId!=prepared.catalogRecordingId ||
                row.title!=intent.title || row.mediumNumber!=prepared.mediumNumber ||
                row.trackNumber!=prepared.trackNumber ||
                selection.release.title!=intent.requestedAlbum)return@withTransaction null
            val artist=row.artistDisplay?.takeIf(String::isNotBlank) ?:return@withTransaction null
            if(intent.artistCredits!=listOf(artist))return@withTransaction null
            val base=dao.recordingById(row.recordingId) ?:return@withTransaction null
            val edition=dao.releaseById(row.releaseId) ?:return@withTransaction null
            val groupId=dao.entityIdForExternalIdentity("musicbrainz","release-group",group)
                ?:return@withTransaction null
            val groupRow=dao.catalogReleaseGroup(groupId) ?:return@withTransaction null
            val discs=dao.catalogMusicBrainzTracks(row.releaseId).map { it.mediumNumber }.distinct()
            val recordingCredits=dao.musicBrainzRecordingArtistCredits(row.recordingId)
                .sortedBy { it.position }
            val releaseCredits=dao.musicBrainzReleaseArtistCredits(row.releaseId)
                .sortedBy { it.position }
            A4CatalogAcquisitionReference(
                row.title,artist,checkNotNull(intent.requestedAlbum),
                selection.release.artistDisplay?.takeIf(String::isNotBlank)
                    ?:edition.artistDisplay?.takeIf(String::isNotBlank) ?:artist,
                row.durationMs,row.trackNumber,row.mediumNumber,
                discs.any { it>1 },groupRow.primaryType,selection.release.releaseDate,
                edition.artworkUri,recordingTitle=base.title,recordingArtist=base.artistDisplay,
                trackArtistMbids=recordingCredits.map { it.musicBrainzArtistId },
                albumArtistMbids=releaseCredits.map { it.musicBrainzArtistId },
                trackArtistNames=recordingCredits.map { it.name },
                albumArtistNames=releaseCredits.map { it.name },
                originalReleaseDate=groupRow.firstReleaseDate,
            )
        }

    /** A group-level classification keeps all tracks of one edition together.
     * Existing taxonomy decides parentage; never infer genre from peer names.
     */
    suspend fun classify(reference:A4CatalogAcquisitionReference,
        hint:A4AcquiredRequestHint):A4CatalogAcquisitionReference {
        val raw=optional {
            MusicBrainzClient().getLimited("release-group/${hint.groupMbid}",
                mapOf("fmt" to "json","inc" to "genres"),256_000L,ProviderCapability.IDENTITY)
        }
        val mb=raw?.let {
            runCatching {
                val row=Json.parseToJsonElement(it).jsonObject
                if(row["id"]?.jsonPrimitive?.contentOrNull!=hint.groupMbid)return@runCatching emptyList()
                (row["genres"] as? JsonArray).orEmpty().mapNotNull { item ->
                    val genre=item as? JsonObject ?:return@mapNotNull null
                    val label=genre["name"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?.takeIf(String::isNotBlank) ?:return@mapNotNull null
                    val votes=genre["count"]?.jsonPrimitive?.intOrNull?.takeIf { n -> n>0 }
                        ?:return@mapNotNull null
                    label to votes
                }
            }.getOrNull()
        }.orEmpty()
        val base=classified(reference,mb)
        if(base.genre!=null && base.subgenre!=null)return base
        // Source-native release evidence is already tied to the admitted
        // catalog edition. Never infer a taxonomy match from a search result.
        val native=optional { nativeGenres(hint) }.orEmpty()
        val alternative=classified(reference,native.map { it to 1 })
        val all=(base.genres+alternative.genres).distinct().take(32)
        return when {
            base.genre==null -> alternative.copy(genres=all)
            base.genre.equals(alternative.genre,true) && alternative.subgenre!=null ->
                base.copy(subgenre=alternative.subgenre,genres=all)
            else -> base.copy(genres=all)
        }
    }

    private suspend fun nativeGenres(hint:A4AcquiredRequestHint):List<String> {
        val country=hint.storefront ?:return emptyList()
        val provider=hint.sourceProvider ?:return emptyList()
        val id=hint.nativeAlbumId(provider) ?:return emptyList()
        return when(provider) {
            "APPLE_MUSIC" -> {
                val ams=AppleMusicWebCatalog(AppleMusicWebPolicyTransport())
                val outcome=ams.albumOutcome(id,country) as? AppleMusicWebOutcome.Complete<com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum> ?:return emptyList()
                val album=outcome.value
                if(album.identity.scopedId!=hint.sourceReleaseKey ||
                    album.tracks.none { it.scopedId==hint.sourceSlotKey })return emptyList()
                album.identity.genreNames
            }
            "ITUNES" -> {
                val response=ItunesCatalogClient().lookupAlbum(id.toLong(),country)
                    as? ItunesCatalogResult.Success ?:return emptyList()
                if(response.possiblyTruncated || response.items.none { it.scopedId==hint.sourceSlotKey })
                    return emptyList()
                listOfNotNull(response.items.singleOrNull {
                    it.type==ItunesCatalogItemType.ALBUM && it.scopedId==hint.sourceReleaseKey
                }?.genre)
            }
            else -> emptyList()
        }.filter { !it.equals("music",true) && !it.equals("música",true) }.distinct()
    }

    private suspend fun <T> optional(block:suspend ()->T):T?=try {
        withTimeoutOrNull(8_000L) { block() }
    }catch(cancelled:CancellationException) { throw cancelled }
    catch(_:Exception) { null }

    internal fun classified(reference:A4CatalogAcquisitionReference,
        observations:List<Pair<String,Int>>):A4CatalogAcquisitionReference {
        val rows=canonicalAllExploreGenres.distinctBy { it.tag }
        val byTag=rows.associateBy { it.tag }
        val ranked=observations.filter { it.second>0 }.sortedWith(
            compareByDescending<Pair<String,Int>> { it.second }.thenBy { it.first.lowercase(Locale.ROOT) })
        for((label,_) in ranked) {
            val genre=rows.singleOrNull { row ->
                canonicalMusicBrainzGenreLabel(row.tag)?.equals(label,true)==true ||
                    row.title.equals(label,true) || row.tag.equals(label,true)
            } ?:continue
            val chain=mutableListOf(genre)
            val seen=hashSetOf(genre.tag)
            var parent=genre.parentTag
            while(parent!=null) {
                val next=byTag[parent] ?:break
                if(!seen.add(next.tag))break
                chain.add(next);parent=next.parentTag
            }
            if(parent!=null)continue
            // If a broad parent won by votes, use the highest positively
            // evidenced descendant; never pick a child just by taxonomy.
            val root=chain.last()
            val child=if(chain.size>1)genre else ranked.firstNotNullOfOrNull { (name,_) ->
                val candidate=rows.singleOrNull {
                    it.tag.equals(name,true) || it.title.equals(name,true) ||
                        canonicalMusicBrainzGenreLabel(it.tag)?.equals(name,true)==true
                } ?:return@firstNotNullOfOrNull null
                var ancestor=candidate.parentTag
                val visited=hashSetOf(candidate.tag)
                while(ancestor!=null && visited.add(ancestor)) {
                    if(ancestor==root.tag)return@firstNotNullOfOrNull candidate
                    ancestor=byTag[ancestor]?.parentTag
                }
                null
            }
            return reference.copy(genre=root.title,subgenre=child?.title,
                genres=ranked.map { it.first }.distinct().take(32))
        }
        return reference.copy(genres=ranked.map { it.first }.distinct().take(32))
    }
}

/** Store a release's selected classification before the first publication.
 * The next track uses exactly the same directory even if source tags change.
 * Distinct catalog editions that claim the same directory never silently mix.
 */
internal object A4CatalogReleaseFolders {
    private val json=Json
    @Serializable
    data class Assignment(
        val directories:List<String>,val genre:String?,val subgenre:String?,
        val genres:List<String>,val multiDisc:Boolean,
    ) {
        init { require(directories.size==5 && directories.all(A4CatalogStorageLayout::validSegment)) }
        fun applyTo(reference:A4CatalogAcquisitionReference)=reference.copy(
            genre=genre,subgenre=subgenre,genres=genres,multiDisc=multiDisc)
    }
    private fun prefs(context:Context)=context.applicationContext.getSharedPreferences(
        "aria_acquired_release_folders_v2",Context.MODE_PRIVATE)
    @Synchronized
    fun existing(context:Context,releaseMbid:String):Assignment? =
        prefs(context).getString(releaseMbid,null)?.let { json.decodeFromString<Assignment>(it) }

    @Synchronized
    fun assigned(context:Context,releaseMbid:String,reference:A4CatalogAcquisitionReference):Assignment {
        require(Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$").matches(releaseMbid) ||
            Regex("^apple_music_web:[a-z]{2}:album:[1-9][0-9]{0,11}$").matches(releaseMbid))
        val store=prefs(context)
        existing(context,releaseMbid)?.let { old ->
            // Do not scatter a previously filed release after a catalog change.
            if(!old.multiDisc && reference.multiDisc)
                throw IOException("A4 existing release directory needs multidisc reconciliation")
            return old
        }
        val candidate=reference.releaseLayout().directories()
        val existing=store.all.values.mapNotNull { (it as? String)?.let {
            json.decodeFromString<Assignment>(it).directories
        } }
        val assigned=uniqueEditionDirectories(candidate,releaseMbid,existing)
        val row=Assignment(assigned,reference.genre,reference.subgenre,reference.genres,reference.multiDisc)
        if(!store.edit().putString(releaseMbid,json.encodeToString(row)).commit())
            throw IOException("A4 cannot persist release directory")
        return row
    }

    internal fun uniqueEditionDirectories(candidate:List<String>,releaseMbid:String,
        existing:List<List<String>>):List<String> {
        fun key(parts:List<String>)=parts.map { it.lowercase(Locale.ROOT) }
        val assigned=if(existing.any { key(it)==key(candidate) }) candidate.dropLast(1)+
            A4CatalogStorageLayout.segment(candidate.last()+" ["+releaseMbid+"]","Lançamento desconhecido")
        else candidate
        if(existing.any { key(it)==key(assigned) })throw IOException("A4 conflicting catalog edition directory")
        return assigned
    }
}
