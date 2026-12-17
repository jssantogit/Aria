package com.music.aria.download

import com.music.aria.acquisition.a0.A0ObservedTransferLimits
import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * Rewrite a complete comment packet on the second Ogg page. Preserve other
 * packets, laces, granules, stream serial and page sequence numbers. Refuse
 * multiplexed/chained streams, multi-page comment packets and layouts that
 * would require inserting an extra page. No encoded audio is rewritten.
 */
internal object A4PrivateOggTags {
    private class Unsupported : Exception()
    private val crcTable = IntArray(256) { index ->
        var crc=index shl 24
        repeat(8) { crc=(crc shl 1) xor (if(crc<0) 0x04c11db7 else 0) }
        crc
    }
    internal fun crc(bytes:ByteArray):Int {
        var crc=0
        for(b in bytes) crc=(crc shl 8) xor crcTable[((crc ushr 24) xor (b.toInt() and 255)) and 255]
        return crc
    }
    private fun le(bytes:ByteArray,at:Int):Int =
        (0..3).fold(0) { acc,i -> acc or ((bytes[at+i].toInt() and 255) shl (8*i)) }
    private data class Page(val header:ByteArray,val laces:ByteArray,val body:ByteArray) {
        val flags get()=header[5].toInt() and 255
        val serial get()=le(header,14)
        val sequence get()=le(header,18)
        val bytes get()=header+laces+body
    }
    private fun readPage(input:DataInputStream):Page? {
        val first=input.read()
        if(first<0)return null
        val h=ByteArray(27)
        h[0]=first.toByte()
        input.readFully(h,1,26)
        if(!h.copyOfRange(0,4).contentEquals("OggS".toByteArray()) ||
            h[4].toInt()!=0 || (h[5].toInt() and 248)!=0)throw Unsupported()
        val l=ByteArray(h[26].toInt() and 255).also(input::readFully)
        if(l.isEmpty())throw Unsupported()
        val body=ByteArray(l.sumOf { it.toInt() and 255 }).also(input::readFully)
        val expected=le(h,22)
        val cleared=h.copyOf().apply { fill(0,22,26) }
        if(crc(cleared+l+body)!=expected)throw Unsupported()
        return Page(h,l,body)
    }
    private fun prefix(bytes:ByteArray,signature:ByteArray)=
        bytes.size>=signature.size && bytes.copyOfRange(0,signature.size).contentEquals(signature)
    private fun packetLength(page:Page):Pair<Int,Int> {
        var length=0
        for(i in page.laces.indices) {
            val lace=page.laces[i].toInt() and 255
            length+=lace
            if(lace<255)return length to (i+1)
        }
        throw Unsupported()
    }
    private fun rewrite(page:Page,opus:Boolean,reference:A4CatalogAcquisitionReference,
        artwork:ByteArray?,artworkMime:String?,lyrics:LyricsTag.Embeddable?):ByteArray {
        val (length,segments)=packetLength(page)
        val old=page.body.copyOfRange(0,length)
        val signature=if(opus) "OpusTags".toByteArray() else byteArrayOf(3)+"vorbis".toByteArray()
        if(!prefix(old,signature))throw Unsupported()
        val end=if(opus) old.size else old.size-1
        if(end<signature.size || (!opus && old.last().toInt()!=1))throw Unsupported()
        val comments=A4PrivateFlacTags.normalizeCommentBlock(old.copyOfRange(signature.size,end),reference,
            artwork,artworkMime,lyrics)
            ?:throw Unsupported()
        val packet=signature+comments+(if(opus) byteArrayOf() else byteArrayOf(1))
        val newLaceCount=packet.size/255+1
        if(newLaceCount>255 || newLaceCount+page.laces.size-segments>255)throw Unsupported()
        val laces=ByteArray(newLaceCount) { i ->
            if(i==newLaceCount-1)(packet.size%255).toByte() else 255.toByte()
        }+page.laces.copyOfRange(segments,page.laces.size)
        val body=packet+page.body.copyOfRange(length,page.body.size)
        val h=page.header.copyOf()
        h[26]=laces.size.toByte()
        h.fill(0,22,26)
        val checksum=crc(h+laces+body)
        for(i in 0..3) h[22+i]=(checksum ushr (8*i)).toByte()
        return h+laces+body
    }

    fun prepare(source:A0VerifiedByteStager.Receipt,extension:String,
        reference:A4CatalogAcquisitionReference,artwork:ByteArray?=null,
        artworkMime:String?=null,lyrics:LyricsTag.Embeddable?=null,
        isCancelled:()->Boolean={false}):A4PrivateFlacTags.Prepared? {
        val opus=extension.equals("opus",true)
        if(!opus && !extension.equals("ogg",true))return null
        if(!source.file.isFile || Files.isSymbolicLink(source.file.toPath()) ||
            source.file.length()!=source.byteCount ||
            source.byteCount !in A0ObservedTransferLimits.MIN_AUDIO_BYTES..A0ObservedTransferLimits.MAX_AUDIO_BYTES)
            throw IOException("A4 invalid transport receipt")
        fun active() {
            if(isCancelled() || Thread.currentThread().isInterrupted)throw IOException("A4 private tag preparation cancelled")
        }
        val incoming=MessageDigest.getInstance("SHA-256")
        val outgoing=MessageDigest.getInstance("SHA-256")
        var temp:File?=null
        var keep=false
        try {
            DataInputStream(DigestInputStream(source.file.inputStream().buffered(),incoming)).use { input ->
                active()
                val first=readPage(input) ?:throw Unsupported()
                val expected=if(opus) "OpusHead".toByteArray() else byteArrayOf(1)+"vorbis".toByteArray()
                val (headLength,headSegments)=packetLength(first)
                if(first.flags!=2 || first.sequence!=0 || !prefix(first.body,expected) ||
                    first.header.copyOfRange(6,14).any { it.toInt()!=0 } ||
                    headLength!=first.body.size || headSegments!=first.laces.size)throw Unsupported()
                val second=readPage(input) ?:throw Unsupported()
                if(second.flags!=0 || second.serial!=first.serial || second.sequence!=1)throw Unsupported()
                if(opus && packetLength(second).second!=second.laces.size)throw Unsupported()
                val rewritten=rewrite(second,opus,reference,artwork,artworkMime,lyrics)
                val file=File.createTempFile("a0-",".partial",source.file.parentFile)
                temp=file
                var consumed=first.bytes.size.toLong()+second.bytes.size
                var sequence=1
                var previousContinues=(second.laces.last().toInt() and 255)==255
                var eos=false
                var hasFollowing=false
                FileOutputStream(file).use { raw ->
                    val output=DigestOutputStream(raw,outgoing).buffered()
                    output.write(first.bytes)
                    output.write(rewritten)
                    while(true) {
                        active()
                        val page=readPage(input) ?:break
                        if(eos || page.serial!=first.serial || page.sequence!=++sequence ||
                            page.flags and 2!=0 || ((page.flags and 1)!=0)!=previousContinues)
                            throw Unsupported()
                        previousContinues=(page.laces.last().toInt() and 255)==255
                        eos=page.flags and 4!=0
                        if(eos && previousContinues)throw Unsupported()
                        val bytes=page.bytes
                        consumed+=bytes.size
                        if(consumed>source.byteCount)throw IOException("A4 source grew")
                        output.write(bytes)
                        hasFollowing=true
                    }
                    output.flush()
                    raw.fd.sync()
                }
                active()
                if(consumed!=source.byteCount || !incoming.digest().hex().equals(source.sha256Hex,true))
                    throw IOException("A4 original receipt digest mismatch")
                if(!eos || !hasFollowing || file.length()>A0ObservedTransferLimits.MAX_AUDIO_BYTES)
                    throw Unsupported()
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
