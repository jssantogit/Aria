package com.music.aria.download

import com.music.aria.acquisition.a0.A0ObservedTransferLimits
import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * RIFF/WAVE LIST/INFO normalization for bounded ordinary PCM WAVE files.
 * Preserve data and all non-INFO chunks byte-for-byte. INFO uses Latin-1
 * conservatively: a title that cannot be represented keeps original bytes.
 * RF64, multiple INFO/data chunks and embedded competing ID3 are not changed.
 */
internal object A4PrivateWaveTags {
    private const val MAX_INFO=1024*1024
    private class Unsupported:Exception()
    private fun le(bytes:ByteArray,at:Int):Long =
        (0..3).fold(0L) { n,i -> n or ((bytes[at+i].toLong() and 255L) shl (8*i)) }
    private fun le(n:Long):ByteArray=ByteArray(4) { (n ushr (8*it)).toByte() }
    private fun id(bytes:ByteArray,at:Int=0)=String(bytes,at,4,Charsets.US_ASCII)
    private fun chunk(output:OutputStream,name:String,value:ByteArray) {
        output.write(name.toByteArray(Charsets.US_ASCII))
        output.write(le(value.size.toLong()))
        output.write(value)
        if(value.size%2!=0)output.write(0)
    }
    private fun fields(reference:A4CatalogAcquisitionReference):Map<String,ByteArray> {
        val out=linkedMapOf<String,ByteArray>()
        fun add(key:String,value:String?) {
            if(value.isNullOrBlank())return
            if(value.length>512 || value.any { it.isISOControl() || it.code>255 })throw Unsupported()
            out[key]=value.toByteArray(Charsets.ISO_8859_1)+byteArrayOf(0)
        }
        add("INAM",reference.title)
        add("IART",reference.artist)
        add("IPRD",reference.album)
        add("ITRK",reference.track?.takeIf { it>0 }?.toString())
        add("ICRD",reference.releaseDate)
        add("IGNR",reference.genres.take(32).joinToString("; "))
        if(!out.keys.containsAll(listOf("INAM","IART","IPRD")))throw Unsupported()
        return out
    }
    private fun info(existing:ByteArray?,fields:Map<String,ByteArray>):ByteArray {
        val out=ByteArrayOutputStream()
        out.write("INFO".toByteArray())
        if(existing!=null) {
            var at=4
            while(at<existing.size) {
                if(existing.size-at<8)throw Unsupported()
                val key=id(existing,at)
                val n=le(existing,at+4)
                val end=at+8L+n+(n and 1L)
                if(end>existing.size)throw Unsupported()
                if(key !in fields)out.write(existing,at,(end-at).toInt())
                at=end.toInt()
            }
        }
        for((name,value) in fields)chunk(out,name,value)
        return out.toByteArray().also { if(it.size>MAX_INFO)throw Unsupported() }
    }
    fun prepare(source:A0VerifiedByteStager.Receipt,extension:String,
        reference:A4CatalogAcquisitionReference,isCancelled:()->Boolean={false}):A4PrivateFlacTags.Prepared? {
        if(!extension.equals("wav",true))return null
        if(!source.file.isFile || Files.isSymbolicLink(source.file.toPath()) ||
            source.file.length()!=source.byteCount ||
            source.byteCount !in A0ObservedTransferLimits.MIN_AUDIO_BYTES..A0ObservedTransferLimits.MAX_AUDIO_BYTES)
            throw IOException("A4 invalid transport receipt")
        fun active() {
            if(isCancelled() || Thread.currentThread().isInterrupted)throw IOException("A4 private tag preparation cancelled")
        }
        val incoming=MessageDigest.getInstance("SHA-256")
        var temp:File?=null
        var keep=false
        try {
            val fields=fields(reference)
            DataInputStream(DigestInputStream(source.file.inputStream().buffered(),incoming)).use { input ->
                active()
                val h=ByteArray(12).also(input::readFully)
                if(id(h)!="RIFF" || id(h,8)!="WAVE" || le(h,4)+8!=source.byteCount)throw Unsupported()
                val file=File.createTempFile("a0-",".partial",source.file.parentFile)
                temp=file
                var consumed=12L
                var hasInfo=false
                var hasData=false
                var hasFmt=false
                FileOutputStream(file).use { raw ->
                    val output=raw.buffered()
                    output.write(h)
                    val buffer=ByteArray(32*1024)
                    fun copy(n:Long) {
                        var remaining=n
                        while(remaining>0) {
                            active()
                            val k=minOf(remaining,buffer.size.toLong()).toInt()
                            input.readFully(buffer,0,k)
                            output.write(buffer,0,k)
                            remaining-=k
                        }
                    }
                    while(consumed<source.byteCount) {
                        active()
                        if(source.byteCount-consumed<8)throw Unsupported()
                        val ch=ByteArray(8).also(input::readFully)
                        val name=id(ch)
                        val n=le(ch,4)
                        val padded=n+(n and 1L)
                        if(padded>source.byteCount-consumed-8)throw Unsupported()
                        consumed+=8+padded
                        when(name) {
                            "id3 ","ID3 " -> throw Unsupported()
                            "fmt " -> {
                                if(hasFmt || hasData || n<16 || n>65536)throw Unsupported()
                                val format=ByteArray(n.toInt()).also(input::readFully)
                                val encoding=(format[0].toInt() and 255) or
                                    ((format[1].toInt() and 255) shl 8)
                                // Only ordinary integer PCM is handled here.
                                // Extensible/non-PCM formats keep original bytes.
                                if(encoding!=1)throw Unsupported()
                                hasFmt=true
                                output.write(ch)
                                output.write(format)
                                if(n%2!=0L)output.write(input.readUnsignedByte())
                            }
                            "data" -> {
                                if(hasData || !hasFmt || n==0L)throw Unsupported()
                                hasData=true
                                output.write(ch)
                                copy(padded)
                            }
                            "LIST" -> {
                                if(n<4)throw Unsupported()
                                val kind=ByteArray(4).also(input::readFully)
                                if(id(kind)=="INFO") {
                                    if(hasInfo || n>MAX_INFO)throw Unsupported()
                                    hasInfo=true
                                    val existing=ByteArray(n.toInt())
                                    kind.copyInto(existing)
                                    input.readFully(existing,4,n.toInt()-4)
                                    if(n%2!=0L)input.readUnsignedByte()
                                    chunk(output,"LIST",info(existing,fields))
                                } else {
                                    output.write(ch)
                                    output.write(kind)
                                    copy(padded-4)
                                }
                            }
                            else -> {
                                output.write(ch)
                                copy(padded)
                            }
                        }
                    }
                    if(input.read()!=-1)throw IOException("A4 source grew")
                    if(!hasFmt || !hasData)throw Unsupported()
                    if(!hasInfo)chunk(output,"LIST",info(null,fields))
                    output.flush()
                    raw.fd.sync()
                }
                active()
                if(!incoming.digest().hex().equals(source.sha256Hex,true))
                    throw IOException("A4 original receipt digest mismatch")
                if(file.length()>A0ObservedTransferLimits.MAX_AUDIO_BYTES)throw Unsupported()
                RandomAccessFile(file,"rw").use { edited ->
                    edited.seek(4)
                    edited.write(le(edited.length()-8))
                    edited.fd.sync()
                }
                val outgoing=MessageDigest.getInstance("SHA-256")
                file.inputStream().buffered().use { stream ->
                    val buffer=ByteArray(32*1024)
                    while(true) {
                        active()
                        val n=stream.read(buffer)
                        if(n<0)break
                        if(n>0)outgoing.update(buffer,0,n)
                    }
                }
                active()
                keep=true
                return A4PrivateFlacTags.Prepared(file,file.length(),outgoing.digest().hex())
            }
        } catch(_:Unsupported) {
            return null
        } catch(_:java.io.EOFException) {
            return null
        } finally {
            if(!keep)temp?.delete()
        }
    }
    private fun ByteArray.hex()=joinToString("") { "%02x".format(it.toInt() and 255) }
}
