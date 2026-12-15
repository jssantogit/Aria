package com.music.aria.download

import android.content.Context
import androidx.room.withTransaction
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.metadata.MusicBrainzClient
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
            A4CatalogAcquisitionReference(
                row.title,artist,checkNotNull(intent.requestedAlbum),
                selection.release.artistDisplay?.takeIf(String::isNotBlank)
                    ?:edition.artistDisplay?.takeIf(String::isNotBlank) ?:artist,
                row.durationMs,row.trackNumber,row.mediumNumber,
                discs.any { it>1 },groupRow.primaryType,selection.release.releaseDate,
                edition.artworkUri,recordingTitle=base.title,recordingArtist=base.artistDisplay,
            )
        }

    /** A group-level classification keeps all tracks of one edition together.
     * Existing taxonomy decides parentage; never infer genre from peer names.
     */
    suspend fun classify(reference:A4CatalogAcquisitionReference,groupMbid:String):A4CatalogAcquisitionReference {
        val raw=try {
            withTimeoutOrNull(8_000L) {
                MusicBrainzClient().getLimited("release-group/$groupMbid",
                    mapOf("fmt" to "json","inc" to "genres"),256_000L,ProviderCapability.IDENTITY)
            }
        }catch(cancelled:CancellationException) { throw cancelled }
        catch(_:Exception) { null } ?:return reference
        return runCatching {
            val objectRow=Json.parseToJsonElement(raw).jsonObject
            if(objectRow["id"]?.jsonPrimitive?.contentOrNull!=groupMbid)return reference
            val observations=(objectRow["genres"] as? JsonArray).orEmpty().mapNotNull {
                val row=it as? JsonObject ?:return@mapNotNull null
                val label=row["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
                    ?:return@mapNotNull null
                val votes=row["count"]?.jsonPrimitive?.intOrNull?.takeIf { it>0 }
                    ?:return@mapNotNull null
                label to votes
            }
            classified(reference,observations)
        }.getOrDefault(reference)
    }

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
    @Synchronized
    fun assigned(context:Context,releaseMbid:String,layout:A4CatalogStorageLayout.Release):List<String> {
        require(Regex("^[0-9a-f-]{36}$").matches(releaseMbid))
        val store=context.applicationContext.getSharedPreferences("aria_acquired_release_folders_v1",Context.MODE_PRIVATE)
        fun decode(raw:String):List<String> = json.decodeFromString<List<String>>(raw).also {
            require(it.size==5 && it.all(A4CatalogStorageLayout::validSegment))
        }
        store.getString(releaseMbid,null)?.let { return decode(it) }
        val candidate=layout.directories()
        val existing=store.all.values.mapNotNull { (it as? String)?.let(::decode) }
        fun key(parts:List<String>)=parts.map { it.lowercase(Locale.ROOT) }
        val assigned=if(existing.any { key(it)==key(candidate) }) candidate.dropLast(1)+
            A4CatalogStorageLayout.segment(candidate.last()+" ["+releaseMbid+"]","Lançamento desconhecido")
        else candidate
        if(existing.any { key(it)==key(assigned) })throw IOException("A4 conflicting catalog edition directory")
        if(!store.edit().putString(releaseMbid,json.encodeToString(assigned)).commit())
            throw IOException("A4 cannot persist release directory")
        return assigned
    }
}
