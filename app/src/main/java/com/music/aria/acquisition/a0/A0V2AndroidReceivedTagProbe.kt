package com.music.aria.acquisition.a0

import android.media.MediaMetadataRetriever
import android.os.Looper
import java.nio.file.Files

/**
 * Local-only tag observation from a closed private staged receipt.
 * No remote artwork, provider calls, network, file mutation or publishing.
 * Caller must run on its existing I/O worker with a private receipt and
 * cancellation guard. Android's blocking native metadata call is not
 * interruptible here; do not treat this as a hard deadline or activate it
 * in production before device instrumentation and a bounded worker design.
 */
internal object A0V2AndroidReceivedTagProbe {
    fun read(receipt:A0VerifiedByteStager.Receipt,
        cancelled:()->Boolean={false}):A0V2ReceivedIdentityGate.Tags? {
        check(Looper.myLooper()!=Looper.getMainLooper())
        fun stopped()=cancelled() || Thread.currentThread().isInterrupted
        val source=receipt.file
        if(stopped() || !source.isFile || Files.isSymbolicLink(source.toPath()) ||
            receipt.byteCount !in 44L..A0ObservedTransferLimits.MAX_AUDIO_BYTES ||
            source.length()!=receipt.byteCount)return null
        val modified=source.lastModified()
        val retriever=MediaMetadataRetriever()
        try {
            retriever.setDataSource(source.absolutePath)
            if(stopped())return null
            val title=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            if(stopped())return null
            val artist=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            if(stopped())return null
            val album=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            if(stopped())return null
            val track=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
            if(stopped())return null
            val disc=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
            if(stopped() || source.length()!=receipt.byteCount ||
                source.lastModified()!=modified || Files.isSymbolicLink(source.toPath()))return null
            return A0V2ReceivedIdentityGate.Tags(title,artist,album,track,disc)
        }catch(_:Exception) {
            return null
        }finally {
            runCatching { retriever.release() }
        }
    }
}
