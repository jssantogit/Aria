package com.music.aria.download

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest

/**
 * A2 bridge from an already completed, private transport receipt to a pending
 * Android audio destination. This class does not initiate a Soulseek download.
 *
 * Source SHA-256 is a byte-integrity observation, NOT independent authenticity
 * or licensing evidence. Header sniffing is a conservative container check,
 * NOT proof that Android can decode the complete content.
 */
internal object A2LocalAudioPublisher {
    private const val MAX_BYTES=com.music.aria.acquisition.a0.A0ObservedTransferLimits.MAX_AUDIO_BYTES
    private val DIGEST=Regex("[0-9a-fA-F]{64}")
    private val BAD_NAME=Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]""")

    data class Published(
        val contentUri:String,
        val byteCount:Long,
        val sha256Hex:String,
        val mimeType:String
    )

    interface DestinationFactory {
        /** Implementations must fail closed on name collisions and unsafe roots. */
        @Throws(IOException::class)
        fun createPending(name:String,mime:String):PendingDestination
    }
    interface PendingDestination {
        /** Initial provider URI for this pending item, available before visibility. */
        fun recoveryUri():String
        /** Best-known identity after a provider operation, even if it throws. */
        fun currentUri():String=recoveryUri()
        fun openStream():OutputStream
        /** Make file visible only when the copy has been checked and closed. */
        fun publish():String
        /** True only when the exact pending item was positively removed. */
        fun abort():Boolean
    }

    /** Deliberate flat layout; any hierarchical path is rejected before writing. */
    fun publish(
        source:File,
        fileName:String,
        expectedBytes:Long,
        observedSha256Hex:String,
        destination:DestinationFactory,
        onDestinationReserved:(String)->Unit={},
        onDestinationIdentityChanged:(String,String)->Unit={_,_->
            throw IOException("A2 changed provider identity requires durable reconciliation")
        },
        onDestinationAborted:(String)->Unit={},
        isCancelled:()->Boolean={false},
    ):Published {
        require(fileName.length in 1..180 && fileName.trim()==fileName &&
            fileName !in setOf(".","..") && !BAD_NAME.containsMatchIn(fileName) &&
            !fileName.endsWith(".part",ignoreCase=true)) {
            "A2 requires a safe flat destination name"
        }
        require(DIGEST.matches(observedSha256Hex)){"A2 requires a complete observed SHA-256"}
        if(expectedBytes !in 44..MAX_BYTES || !source.isFile ||
            Files.isSymbolicLink(source.toPath()) || source.length()!=expectedBytes) {
            throw IOException("A2 private receipt byte count is not valid")
        }
        if(isCancelled())throw IOException("A2 publication cancelled")
        val header=ByteArray(128)
        val count=source.inputStream().use { input ->
            var read=0
            while(read<header.size) {
                val n=input.read(header,read,header.size-read)
                if(n<0)break
                if(n==0)continue
                read+=n
            }
            read
        }
        if(count<16)throw IOException("A2 incomplete audio header")
        val mime=classify(header.copyOf(count),fileName)
            ?: throw IOException("A2 unsupported audio signature or extension")
        val pending=destination.createPending(fileName,mime)
        var published=false
        var reservedUri:String?=null
        try {
            val recoveryUri=pending.recoveryUri()
            if(!recoveryUri.startsWith("content://"))
                throw IOException("A2 pending destination did not expose a recoverable content URI")
            // This durable callback must finish BEFORE any provider-visible
            // publication. MediaStore retains this identity. SAF providers may
            // replace the document ID on rename; if that new URI is observed it
            // is persisted as an alias. A crash before alias persistence remains
            // uncertain and is fenced from retry, never treated as absent.
            onDestinationReserved(recoveryUri)
            reservedUri=recoveryUri
            val digest=MessageDigest.getInstance("SHA-256")
            var total=0L
            source.inputStream().buffered().use { input ->
                pending.openStream().buffered().use { output ->
                    val buffer=ByteArray(8192)
                    while(true) {
                        if(isCancelled() || Thread.currentThread().isInterrupted)
                            throw IOException("A2 publication cancelled")
                        val read=input.read(buffer)
                        if(read<0)break
                        if(read==0)continue
                        total+=read
                        if(total>expectedBytes)throw IOException("A2 receipt grew during publication")
                        output.write(buffer,0,read)
                        digest.update(buffer,0,read)
                    }
                    output.flush()
                }
            }
            if(isCancelled() || Thread.currentThread().isInterrupted)
                throw IOException("A2 publication cancelled")
            if(total!=expectedBytes)throw IOException("A2 short local publication")
            val observedDigest=digest.digest().joinToString("") {
                "%02x".format(it.toInt() and 255)
            }
            if(!observedDigest.equals(observedSha256Hex,ignoreCase=true))
                throw IOException("A2 private receipt SHA-256 mismatch")
            val uri=try {
                pending.publish()
            }catch(error:Exception) {
                val observed=runCatching { pending.currentUri() }.getOrNull()
                if(observed!=null && observed!=recoveryUri && observed.startsWith("content://"))
                    onDestinationIdentityChanged(recoveryUri,observed)
                throw error
            }
            if(!uri.startsWith("content://"))
                throw IOException("A2 published destination did not return a content URI")
            if(uri!=recoveryUri) {
                // SAF providers may replace the document ID on rename. Record
                // the returned identity before refusing AVAILABLE; if this
                // write fails, the original reservation still fences retries.
                onDestinationIdentityChanged(recoveryUri,uri)
                throw IOException("A2 provider changed the reserved destination identity during publication")
            }
            published=true
            return Published(uri,total,observedDigest,mime)
        }finally{
            if(!published) {
                val removed=runCatching { pending.abort() }.getOrDefault(false)
                if(removed)reservedUri?.let { uri ->
                    runCatching { onDestinationAborted(uri) }
                }
            }
        }
    }

    private fun classify(header:ByteArray,name:String):String? {
        val extension=name.substringAfterLast('.',missingDelimiterValue="").lowercase()
        val marker={at:Int,text:String->
            header.copyOfRange(at,at+text.length).contentEquals(text.toByteArray(Charsets.US_ASCII))
        }
        val oggCodec=if(extension in setOf("opus","ogg"))
            com.music.aria.acquisition.a0.A0LocalAudioHeaderEvidence
                .inspect(header)?.codec else null
        return when {
            extension=="opus" &&
                oggCodec==com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent.Codec.OPUS ->
                    "audio/opus"
            extension=="ogg" &&
                oggCodec==com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent.Codec.VORBIS ->
                    "audio/ogg"
            extension=="wav" && marker(0,"RIFF") && marker(8,"WAVE")->"audio/x-wav"
            extension=="flac" && marker(0,"fLaC")->"audio/flac"
            // ISO-BMFF audio container. A0's MediaCodec transcode path has
            // already verified the AAC track before this private receipt enters A2.
            extension=="m4a" && marker(4,"ftyp")->"audio/mp4"
            // ADTS AAC only; this does NOT grant ISO-BMFF .m4a/ALAC support.
            // Validate sync, layer, sample-rate index and 13-bit frame size.
            extension=="aac" && (header[0].toInt() and 255)==0xff &&
                (header[1].toInt() and 0xf6)==0xf0 &&
                (header[2].toInt() and 0x3c)!=0x3c &&
                (((header[3].toInt() and 3) shl 11) or
                    ((header[4].toInt() and 255) shl 3) or
                    ((header[5].toInt() and 0xe0) ushr 5))>=7 -> "audio/aac"
            extension=="mp3" && marker(0,"ID3")->"audio/mpeg"
            // MPEG frame sync: 11 set bits, valid version, layer, bitrate and rate.
            extension=="mp3" && (header[0].toInt() and 255)==0xff &&
                (header[1].toInt() and 0xe0)==0xe0 &&
                (header[1].toInt() and 0x18)!=0x08 &&
                (header[1].toInt() and 0x06)!=0x00 &&
                (header[2].toInt() and 0xf0) !in listOf(0x00,0xf0) &&
                (header[2].toInt() and 0x0c)!=0x0c ->"audio/mpeg"
            else->null
        }
    }
}
