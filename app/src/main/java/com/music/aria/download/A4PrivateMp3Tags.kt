package com.music.aria.download

import com.music.aria.acquisition.a0.A0ObservedTransferLimits
import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * ID3v2.3/2.4 metadata-only derivative. Never changes encoded MPEG frames.
 * Unsupported tag-wide flags/versions, ambiguous layouts and unsupported
 * flags on replaced frames retain the original bytes instead of guessing.
 * Unknown frames (including pictures and existing identity tags) are copied
 * byte-for-byte in their original version. No new identity IDs are invented.
 */
internal object A4PrivateMp3Tags {
    private const val MAX_TAG = 8 * 1024 * 1024
    private val frameId = Regex("[A-Z0-9]{4}")
    private class Unsupported : Exception()

    fun prepare(
        source: A0VerifiedByteStager.Receipt,
        extension: String,
        reference: A4CatalogAcquisitionReference,
        artwork: ByteArray? = null,
        artworkMime: String? = null,
        lyrics: LyricsTag.Embeddable? = null,
        isCancelled: () -> Boolean = { false },
    ): A4PrivateFlacTags.Prepared? {
        if (!extension.equals("mp3",true)) return null
        if (!source.file.isFile || Files.isSymbolicLink(source.file.toPath()) ||
            source.file.length()!=source.byteCount ||
            source.byteCount !in A0ObservedTransferLimits.MIN_AUDIO_BYTES..
                A0ObservedTransferLimits.MAX_AUDIO_BYTES) throw IOException("A4 invalid transport receipt")
        fun active() {
            if(isCancelled() || Thread.currentThread().isInterrupted)
                throw IOException("A4 private tag preparation cancelled")
        }
        val incoming=MessageDigest.getInstance("SHA-256")
        val outgoing=MessageDigest.getInstance("SHA-256")
        var temp:File?=null
        var keep=false
        try {
            DataInputStream(DigestInputStream(source.file.inputStream().buffered(),incoming)).use { input ->
                active()
                val header=ByteArray(10).also(input::readFully)
                val hasTag=header.copyOfRange(0,3).contentEquals(byteArrayOf(73,68,51))
                val version=if(hasTag) header[3].toInt() and 255 else 3
                if(version !in 3..4 || (hasTag && (header[4].toInt()!=0 || header[5].toInt()!=0)))
                    throw Unsupported()
                val oldSize=if(hasTag) syncSafe(header,6) else 0
                if(oldSize>MAX_TAG || oldSize.toLong()+10>=source.byteCount) throw Unsupported()
                val old=if(hasTag) ByteArray(oldSize).also(input::readFully) else ByteArray(0)
                // Require an MPEG frame at the exact audio boundary. An
                // unknown leading blob, stacked tag, or tag-only file is not rewritten.
                val audioStart=if(hasTag) ByteArray(10).also(input::readFully) else header
                if(!mpegHeader(audioStart)) throw Unsupported()
                val fields=linkedMapOf<String,String>()
                fun add(id:String,value:String?) {
                    if(value!=null && value.isNotBlank() && value.length<=512 &&
                        !value.any(Char::isISOControl)) fields[id]=value
                }
                add("TIT2",reference.title)
                add("TPE1",reference.artist)
                add("TALB",reference.album)
                add("TPE2",reference.albumArtist)
                add("TRCK",reference.track?.takeIf { it>0 }?.toString())
                add("TPOS",reference.disc?.takeIf { it>0 }?.toString())
                add("TCON",reference.genres.take(32).joinToString("; "))
                if(version==4) {
                    add("TDRC",reference.releaseDate)
                    add("TDOR",reference.originalReleaseDate)
                } else {
                    add("TYER",reference.releaseDate?.take(4)?.takeIf { it.matches(Regex("[0-9]{4}")) })
                    add("TORY",reference.originalReleaseDate?.take(4)?.takeIf { it.matches(Regex("[0-9]{4}")) })
                    val date=reference.releaseDate
                    if(date!=null && date.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
                        add("TDAT",date.substring(8,10)+date.substring(5,7))
                }
                if(!fields.keys.containsAll(listOf("TIT2","TPE1","TALB","TPE2"))) throw Unsupported()
                val replace=fields.keys.toMutableSet()
                if (artwork != null && artwork.isNotEmpty() && artwork.size <= 2 * 1024 * 1024)
                    replace.add("APIC")
                if (lyrics?.plain?.isNotBlank() == true) replace.add("USLT")
                if(version==3 && "TYER" in fields) replace.addAll(listOf("TDAT","TIME","TRDA"))
                val frames=ByteArrayOutputStream()
                var at=0
                var count=0
                while(at<old.size) {
                    active()
                    if(old[at].toInt()==0) {
                        if((at until old.size).any { old[it].toInt()!=0 }) throw Unsupported()
                        break
                    }
                    if(old.size-at<10 || ++count>8192) throw Unsupported()
                    val id=String(old,at,4,Charsets.US_ASCII)
                    if(!frameId.matches(id)) throw Unsupported()
                    val size=if(version==4) syncSafe(old,at+4) else uintSize(old,at+4)
                    if(size<=0 || size>old.size-at-10) throw Unsupported()
                    // Any nonzero status or format flag may require a
                    // frame to be discarded on tag alteration, or may carry
                    // encryption, unsynchronisation or a read-only contract.
                    // Retain the entire original rather than interpreting it.
                    if(old[at+8].toInt()!=0 || old[at+9].toInt()!=0) throw Unsupported()
                    if(id !in replace) {
                        // Do not silently preserve alternative legacy date fields
                        // in a v2.4 tag when writing canonical v2.4 date fields.
                        if(version==4 && "TDRC" in fields && id in setOf("TYER","TDAT","TIME","TRDA"))
                            throw Unsupported()
                        frames.write(old,at,10+size)
                    }
                    at+=10+size
                }
                for((id,value) in fields) {
                    // UTF-16 with BOM is valid for v2.3 and v2.4.
                    val bytes=byteArrayOf(1)+value.toByteArray(Charsets.UTF_16)
                    frames.write(id.toByteArray(Charsets.US_ASCII))
                    frames.write(encodeSize(bytes.size,version==4))
                    frames.write(byteArrayOf(0,0))
                    frames.write(bytes)
                }
                if (artwork != null && artwork.isNotEmpty() && artwork.size <= 2 * 1024 * 1024) {
                    val mime=artworkMime?.takeIf { it in setOf("image/jpeg","image/png") }
                        ?: "image/jpeg"
                    val description=byteArrayOf(0)
                    val picture=byteArrayOf(0)+mime.toByteArray(Charsets.US_ASCII)+
                        byteArrayOf(0,3)+description+artwork
                    frames.write("APIC".toByteArray(Charsets.US_ASCII))
                    frames.write(encodeSize(picture.size,version==4))
                    frames.write(byteArrayOf(0,0))
                    frames.write(picture)
                }
                lyrics?.plain?.takeIf { it.isNotBlank() && it.length <= 64_000 }?.let { plain ->
                    val payload=byteArrayOf(1)+"eng".toByteArray(Charsets.US_ASCII)+
                        byteArrayOf(0,0)+plain.toByteArray(Charsets.UTF_16)
                    frames.write("USLT".toByteArray(Charsets.US_ASCII))
                    frames.write(encodeSize(payload.size,version==4))
                    frames.write(byteArrayOf(0,0))
                    frames.write(payload)
                }
                lyrics?.enhanced?.takeIf { it.isNotBlank() && it.length <= 128_000 }?.let { enhanced ->
                    val payload=byteArrayOf(1)+"ARIA_LYRICS".toByteArray(Charsets.UTF_16)+
                        byteArrayOf(0,0)+enhanced.toByteArray(Charsets.UTF_16)
                    frames.write("TXXX".toByteArray(Charsets.US_ASCII))
                    frames.write(encodeSize(payload.size,version==4))
                    frames.write(byteArrayOf(0,0))
                    frames.write(payload)
                }
                if(frames.size()>MAX_TAG) throw Unsupported()
                val file=File.createTempFile("a0-",".partial",source.file.parentFile)
                temp=file
                var audioBytes=audioStart.size.toLong()
                FileOutputStream(file).use { raw ->
                    val output=DigestOutputStream(raw,outgoing).buffered()
                    output.write(byteArrayOf(73,68,51,version.toByte(),0,0))
                    output.write(encodeSize(frames.size(),true))
                    frames.writeTo(output)
                    output.write(audioStart)
                    val buffer=ByteArray(32*1024)
                    val remaining=source.byteCount-(if(hasTag) 10L+oldSize else 0L)-audioBytes
                    if(remaining<0)throw Unsupported()
                    // Preserve the final 128 bytes separately so an existing
                    // ID3v1 tag cannot contradict the new ID3v2 bibliography.
                    val tailSize=if(remaining>=128L)128 else 0
                    var pending=remaining-tailSize
                    while(pending>0L) {
                        active()
                        val n=minOf(pending,buffer.size.toLong()).toInt()
                        input.readFully(buffer,0,n)
                        audioBytes+=n
                        pending-=n
                        output.write(buffer,0,n)
                    }
                    if(tailSize>0) {
                        active()
                        val tail=ByteArray(tailSize).also(input::readFully)
                        audioBytes+=tail.size
                        output.write(normalizeLegacyTail(tail,reference))
                    }
                    if(input.read()!=-1)throw IOException("A4 source grew")
                    output.flush()
                    raw.fd.sync()
                }
                active()
                val consumed=audioBytes+(if(hasTag) 10L+oldSize else 0L)
                if(consumed!=source.byteCount || !incoming.digest().hex().equals(source.sha256Hex,true))
                    throw IOException("A4 original receipt digest mismatch")
                if(file.length()>A0ObservedTransferLimits.MAX_AUDIO_BYTES) throw Unsupported()
                keep=true
                return A4PrivateFlacTags.Prepared(file,file.length(),outgoing.digest().hex())
            }
        } catch (_:Unsupported) {
            return null
        } catch (_:java.io.EOFException) {
            return null
        } finally {
            if(!keep) temp?.delete()
        }
    }

    /** ID3v1 is limited to Latin-1. Clear a conflicting field if the
     * canonical value cannot fit; its complete Unicode value remains in ID3v2.
     * Never add a v1 tag, change a v1.0 comment into v1.1, or invent genre codes.
     */
    private fun normalizeLegacyTail(bytes:ByteArray,reference:A4CatalogAcquisitionReference):ByteArray {
        if(bytes.size!=128 || !bytes.copyOfRange(0,3).contentEquals("TAG".toByteArray()))return bytes
        val out=bytes.copyOf()
        fun field(at:Int,size:Int,value:String?) {
            if(value.isNullOrBlank())return
            out.fill(0,at,at+size)
            if(value.length>size || value.any { it.code>255 || it.isISOControl() })return
            value.toByteArray(Charsets.ISO_8859_1).copyInto(out,at)
        }
        field(3,30,reference.title)
        field(33,30,reference.artist)
        field(63,30,reference.album)
        field(93,4,reference.releaseDate?.take(4)?.takeIf { it.matches(Regex("[0-9]{4}")) })
        if(out[125].toInt()==0 && out[126].toInt()!=0)
            reference.track?.let { out[126]=if(it in 1..255)it.toByte() else 0 }
        return out
    }

    private fun mpegHeader(bytes:ByteArray):Boolean {
        val a=bytes[0].toInt() and 255
        val b=bytes[1].toInt() and 255
        val c=bytes[2].toInt() and 255
        return a==255 && b and 224==224 && b and 24!=8 && b and 6!=0 &&
            c and 240 !in listOf(0,240) && c and 12!=12
    }
    private fun syncSafe(bytes:ByteArray,offset:Int):Int {
        var size=0
        for(i in offset until offset+4) {
            val n=bytes[i].toInt() and 255
            if(n>=128)throw Unsupported()
            size=(size shl 7) or n
        }
        return size
    }
    private fun uintSize(bytes:ByteArray,offset:Int):Int {
        var size=0L
        for(i in offset until offset+4) size=(size shl 8) or (bytes[i].toLong() and 255)
        if(size>MAX_TAG)throw Unsupported()
        return size.toInt()
    }
    private fun encodeSize(size:Int,safe:Boolean):ByteArray =
        ByteArray(4) { i -> ((size ushr ((3-i)*(if(safe) 7 else 8))) and
            (if(safe) 127 else 255)).toByte() }
    private fun ByteArray.hex()=joinToString("") { "%02x".format(it.toInt() and 255) }
}
