package com.music.aria.download

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.music.aria.data.model.Song
import com.music.aria.data.model.AcquiredCatalogBibliography
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext

/** Shared exact URI mapping for acquisition indexing and identity enrichment. */
internal object A4AcquiredAssetUris {
    fun equivalent(context:Context,raw:String):Set<String> {
        val result=linkedSetOf(raw)
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q) {
            runCatching { MediaStore.getMediaUri(context,Uri.parse(raw)) }
                .getOrNull()?.takeIf { it.authority=="media" }?.toString()?.let(result::add)
        }
        for(candidate in result.toList()) {
            val identity=A4LocalPhysicalIdentity.key(candidate)
            if(identity.startsWith("media:external:")) {
                val id=identity.substringAfterLast(':').toLongOrNull() ?:continue
                if(id>0L)result.add("content://media/external/audio/media/$id")
            }
        }
        return result
    }
}

/** Bibliographic overlay from the selected catalog entity. No audio tag
 * rewriting, transcoding or change to actual technical properties.
 */
internal object A4AcquiredCatalogMetadata {
    suspend fun apply(context:Context,ledger:A3AcquisitionLedger,songs:List<Song>):List<Song> {
        val references=mutableMapOf<String,MutableList<Pair<A3AcquisitionLedger.Entry,A4AcquiredRequestHint>>>()
        for(entry in ledger.all()) {
            currentCoroutineContext().ensureActive()
            if(entry.phase!=A3AcquisitionLedger.Phase.AVAILABLE || entry.publishedByteDigest==null)continue
            val uri=entry.contentUri ?:continue
            val hint=A4AcquiredRequestHints.read(context,ledger,entry) ?:continue
            if(hint.catalog==null)continue
            for(alias in A4AcquiredAssetUris.equivalent(context,uri))
                references.getOrPut(alias) { mutableListOf() }.add(entry to hint)
        }
        return songs.map { song ->
            currentCoroutineContext().ensureActive()
            val uri=song.localUri ?:return@map song
            val (entry,hint)=references[uri]?.distinctBy { it.first.id }?.singleOrNull() ?:return@map song
            val receipt=try {
                A4PublishedAudioReceipt.verify(ledger,entry,indexedUri=uri,
                    samePhysicalSource={ original,indexed -> indexed in A4AcquiredAssetUris.equivalent(context,original) }) {
                    context.contentResolver.openInputStream(Uri.parse(it))
                }
            }catch(cancelled:CancellationException) { throw cancelled }
            catch(_:Exception) { null } ?:return@map song
            // This also supplies a usable fingerprint for SAF documents
            // without modification timestamps. It is recomputed at scan.
            project(song,checkNotNull(hint.catalog),receipt.assetFingerprint,hint)
        }
    }

    internal fun project(song:Song,reference:A4CatalogAcquisitionReference,fingerprint:String,
        hint:A4AcquiredRequestHint?=null):Song =
        song.copy(
            title=reference.title,
            artist=reference.artist,
            albumName=reference.album,
            trackNumber=reference.track ?:song.trackNumber,
            thumbnailUrl=reference.artworkUri ?:song.thumbnailUrl,
            localAcquisitionFingerprint=fingerprint,
            acquiredCatalogBibliography=AcquiredCatalogBibliography(
                recordingMbid=hint?.recordingMbid,releaseMbid=hint?.releaseMbid,
                trackMbid=hint?.trackMbid,groupMbid=hint?.groupMbid,
                albumArtist=reference.albumArtist,discNumber=reference.disc,
                releaseType=reference.releaseType,releaseDate=reference.releaseDate,
                originalReleaseDate=reference.originalReleaseDate,genres=reference.genres,
                trackArtistMbids=reference.trackArtistMbids,albumArtistMbids=reference.albumArtistMbids,
                trackArtistNames=reference.trackArtistNames,albumArtistNames=reference.albumArtistNames,
                sourceProvider=hint?.sourceProvider,sourceAlbumId=hint?.sourceReleaseKey,
                sourceTrackId=hint?.sourceSlotKey,
            ),
        )
}
