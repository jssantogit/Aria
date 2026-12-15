package com.music.aria.download

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.music.aria.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Acquisition-owned reader contributing to the EXISTING Local Music scan.
 *
 * It adds only already-published local content URIs that the scan did not
 * include (especially user-chosen SAF folders). A URI remains a LOCAL
 * MediaAsset candidate via CanonicalLocalLibrary.sync; the peer's title or
 * filename must NEVER be used to link a Navidrome/MusicBrainz recording.
 *
 * No new tab, special player, file copy, or remote source is created.
 */
internal object A4AcquiredLocalSongs {
    suspend fun append(context:Context,scanned:List<Song>):List<Song> =
        withContext(Dispatchers.IO) {
            val resolver=context.contentResolver
            val ledger=runCatching {
                A3AndroidAcquisitionLedger.get(context)
            }.getOrElse { return@withContext scanned }
            val entries=ledger.all()
            val already=scanned.mapNotNull { song ->
                song.localUri ?: song.videoId.takeIf { it.startsWith("content://") }
            }.toSet()
            // The same published song can be exposed as a MediaStore row and
            // a SAF document URI. Keep the scanner's tagged/artwork row; do
            // not append a second, metadata-poor entry for the same bytes.
            val alreadyPaths=scanned.mapNotNull(Song::localPath)
                .map { path ->
                    if(path.startsWith("content://")) A4LocalPhysicalIdentity.key(path)
                    else A4LocalPhysicalIdentity.pathKey(path)
                }.toSet()
            fun mediaAliasKeys(raw:String):Set<String> {
                val uri=Uri.parse(raw)
                val mapped=if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q) {
                    runCatching { MediaStore.getMediaUri(context,uri) }.getOrNull()
                } else null
                val media=mapped ?: uri
                if(media.authority!="media")return emptySet()
                val aliases=mutableSetOf(A4LocalPhysicalIdentity.key(media.toString()))
                // Scanner may identify the exact MediaStore asset by DATA path
                // while the download ledger has only the content URI. Query
                // the trusted provider for its physical path when available.
                runCatching {
                    resolver.query(media,arrayOf(MediaStore.MediaColumns.DATA),
                        null,null,null)?.use { cursor ->
                        if(cursor.moveToFirst()) {
                            val index=cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                            if(index>=0 && !cursor.isNull(index)) {
                                val path=cursor.getString(index)
                                if(path?.startsWith("/")==true)
                                    aliases.add(A4LocalPhysicalIdentity.pathKey(path))
                            }
                        }
                    }
                }
                return aliases
            }
            val uris=A4AvailableLocalUriSelection.choose(
                entries,alreadyScanned=already,alreadyIdentities=alreadyPaths,
                identityOf={ raw ->
                    val original=A4LocalPhysicalIdentity.key(raw)
                    // Android 10+: official provider mapping is the safest
                    // MediaStore ↔ SAF equivalence, even if DATA is unavailable.
                    if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q &&
                        !original.startsWith("media:")) {
                        val equivalent=runCatching {
                            MediaStore.getMediaUri(context,Uri.parse(raw))
                        }.getOrNull()
                        equivalent?.toString()?.let(A4LocalPhysicalIdentity::key) ?: original
                    } else original
                },
                aliasesOf=::mediaAliasKeys
            ) { raw ->
                runCatching {
                    resolver.openFileDescriptor(Uri.parse(raw),"r")?.use { descriptor ->
                        descriptor.statSize!=0L
                    } == true
                }.getOrDefault(false)
            }
            val combined=scanned + uris.mapNotNull { uriString ->
                val uri=Uri.parse(uriString)
                // Treat transcoder/provider failures as transient; never erase
                // durable A3 AVAILABLE entries because of an unreadable URI.
                runCatching {
                    val mime=resolver.getType(uri)
                    // SAF providers sometimes report a generic byte stream
                    // even when the file is valid audio. Trust the actual
                    // MediaMetadataRetriever decode/duration check below.
                    if(mime!=null && !mime.startsWith("audio/") &&
                        mime!="application/octet-stream")return@runCatching null
                    val display=runCatching {
                        resolver.query(
                            uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null
                        )?.use { cursor ->
                            if(cursor.moveToFirst())cursor.getString(0) else null
                        }
                    }.getOrNull()?.takeIf(String::isNotBlank)
                    // The current canonical tag scanner requires a versioned
                    // source fingerprint. SAF documents do not necessarily expose
                    // MediaStore timestamps; only accept real, stable observations.
                    val before = documentObservation(context,uri)
                    val retriever=MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context,uri)
                        val duration=retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_DURATION
                        )?.toLongOrNull()?.takeIf { it>0 }
                            ?:return@runCatching null
                        val title=retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_TITLE
                        )?.takeIf(String::isNotBlank)
                            ?:display?.substringBeforeLast('.')?.takeIf(String::isNotBlank)
                            ?:"Local audio"
                        val artist=retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_ARTIST
                        )?.takeIf { it.isNotBlank() && it!="<unknown>" }
                            ?:"Unknown Artist"
                        val album=retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_ALBUM
                        )?.takeIf { it.isNotBlank() && it!="<unknown>" }
                        val after = documentObservation(context,uri)
                        val stable = stableAcquiredDocumentObservation(before,after)
                        Song(
                            videoId=uriString,
                            title=title,
                            artist=artist,
                            thumbnailUrl=null,
                            fromAutoplay=false,
                            durationText="${duration/60000}:${((duration/1000)%60).toString().padStart(2,'0')}",
                            albumName=album,
                            localUri=uriString,
                            localPath=null,
                            localDateModifiedSeconds=stable?.modifiedSeconds,
                            localSizeBytes=stable?.sizeBytes,
                            localMimeType=mime?.takeIf { it.startsWith("audio/") },
                        )
                    }finally{
                        retriever.release()
                    }
                }.getOrNull()
            }
            A4AcquiredCatalogMetadata.apply(context,ledger,combined)
        }

    /** Missing/unsupported provider columns are unknown, never fabricated. */
    private fun documentObservation(context:Context, uri:Uri):AcquiredDocumentObservation? =
        runCatching {
            if (!DocumentsContract.isDocumentUri(context,uri)) return@runCatching null
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED, OpenableColumns.SIZE),
                null,null,null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val modified = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (modified<0 || size<0 || cursor.isNull(modified) || cursor.isNull(size))
                    return@use null
                acquiredDocumentObservation(cursor.getLong(modified),cursor.getLong(size))
            }
        }.getOrNull()
}

/** Provider-reported facts only; never a cryptographic or musical identity proof. */
internal data class AcquiredDocumentObservation(
    val modifiedEpochMs:Long,
    val sizeBytes:Long,
) {
    val modifiedSeconds:Long get() = modifiedEpochMs/1000L
}

internal fun acquiredDocumentObservation(modifiedEpochMs:Long,sizeBytes:Long):AcquiredDocumentObservation? =
    if (modifiedEpochMs>=1000L && sizeBytes>0L)
        AcquiredDocumentObservation(modifiedEpochMs,sizeBytes) else null

internal fun stableAcquiredDocumentObservation(
    before:AcquiredDocumentObservation?,
    after:AcquiredDocumentObservation?,
):AcquiredDocumentObservation? = before?.takeIf { it==after }
