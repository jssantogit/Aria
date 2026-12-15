package com.music.aria.download

import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class A4PrivateOggTagsTest {
    @get:Rule val temp=TemporaryFolder()
    private val reference=A4CatalogAcquisitionReference("Magnetic","ILLIT","SUPER REAL ME","ILLIT",
        160000L,2,1,false,"EP","2024",null,genres=listOf("Pop"))
    private fun hash(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun le(n:Int)=ByteArray(4) { (n ushr (8*it)).toByte() }
    private fun readLe(b:ByteArray,at:Int)=(0..3).fold(0) { n,i ->
        n or ((b[at+i].toInt() and 255) shl (8*i)) }
    private fun comments():ByteArray {
        val out=ByteArrayOutputStream()
        fun string(s:String) { val b=s.toByteArray();out.write(le(b.size));out.write(b) }
        string("fixture")
        out.write(le(2))
        string("TITLE=peer")
        string("COMMENT=preserve")
        return out.toByteArray()
    }
    private fun page(seq:Int,flags:Int,vararg packets:ByteArray,serial:Int=7):ByteArray {
        val laces=ByteArrayOutputStream()
        val body=ByteArrayOutputStream()
        packets.forEach { p ->
            repeat(p.size/255) { laces.write(255) }
            laces.write(p.size%255)
            body.write(p)
        }
        val h=ByteArray(27)
        "OggS".toByteArray().copyInto(h)
        h[5]=flags.toByte()
        le(serial).copyInto(h,14)
        le(seq).copyInto(h,18)
        h[26]=laces.size().toByte()
        val bytes=h+laces.toByteArray()+body.toByteArray()
        le(A4PrivateOggTags.crc(bytes)).copyInto(bytes,22)
        return bytes
    }
    private fun splitPages(bytes:ByteArray):List<ByteArray> {
        var at=0
        val result=mutableListOf<ByteArray>()
        while(at<bytes.size) {
            val count=bytes[at+26].toInt() and 255
            val length=(0 until count).sumOf { bytes[at+27+it].toInt() and 255 }
            val end=at+27+count+length
            val page=bytes.copyOfRange(at,end)
            val expected=readLe(page,22)
            assertEquals(expected,A4PrivateOggTags.crc(page.copyOf().apply { fill(0,22,26) }))
            result.add(page)
            at=end
        }
        return result
    }
    private fun packets(page:ByteArray):List<ByteArray> {
        val laces=page[26].toInt() and 255
        val result=mutableListOf<ByteArray>()
        var at=27+laces
        var start=at
        repeat(laces) {
            val n=page[27+it].toInt() and 255
            at+=n
            if(n<255) {
                result.add(page.copyOfRange(start,at))
                start=at
            }
        }
        return result
    }
    private fun receipt(raw:ByteArray):A0VerifiedByteStager.Receipt {
        val f=temp.newFile("a0-source.observed")
        f.writeBytes(raw)
        return A0VerifiedByteStager.Receipt(f,raw.size.toLong(),hash(raw),"OGG")
    }
    @Test fun opusCommentRewritePreservesEveryOtherPage() {
        val raw=page(0,2,"OpusHead".toByteArray()+ByteArray(11))+
            page(1,0,"OpusTags".toByteArray()+comments())+
            page(2,4,ByteArray(300) { it.toByte() })
        val source=receipt(raw)
        val result=A4PrivateOggTags.prepare(source,"opus",reference)!!
        val old=splitPages(raw)
        val new=splitPages(result.file.readBytes())
        assertEquals(old.size,new.size)
        assertArrayEquals(old.first(),new.first())
        assertArrayEquals(old.last(),new.last())
        val tags=packets(new[1]).single().toString(Charsets.UTF_8)
        assertTrue(tags.contains("TITLE=Magnetic"))
        assertTrue(tags.contains("COMMENT=preserve"))
        assertFalse(tags.contains("TITLE=peer"))
        assertArrayEquals(raw,source.file.readBytes())
        assertEquals(hash(result.file.readBytes()),result.sha256Hex)
    }
    @Test fun vorbisSetupPacketOnSamePageRemainsUnchanged() {
        val setup=byteArrayOf(5)+"vorbis".toByteArray()+ByteArray(300) { it.toByte() }
        val raw=page(0,2,byteArrayOf(1)+"vorbis".toByteArray()+ByteArray(23))+
            page(1,0,byteArrayOf(3)+"vorbis".toByteArray()+comments()+byteArrayOf(1),setup)+
            page(2,4,byteArrayOf(0,1,2,3))
        val source=receipt(raw)
        val result=A4PrivateOggTags.prepare(source,"ogg",reference)!!
        val pages=splitPages(result.file.readBytes())
        val rewritten=packets(pages[1])
        assertEquals(2,rewritten.size)
        assertArrayEquals(setup,rewritten[1])
        assertEquals(1,rewritten[0].last().toInt())
        assertArrayEquals(splitPages(raw).last(),pages.last())
    }
    @Test fun chainedOrMultiplexedStreamKeepsOriginal() {
        val raw=page(0,2,"OpusHead".toByteArray()+ByteArray(11))+
            page(1,0,"OpusTags".toByteArray()+comments())+
            page(2,4,byteArrayOf(1,2,3),serial=8)
        val source=receipt(raw)
        assertNull(A4PrivateOggTags.prepare(source,"opus",reference))
        assertEquals(listOf(source.file),temp.root.listFiles()!!.toList())
    }
    @Test fun corruptedCrcKeepsOriginalAndNoDerivative() {
        val raw=page(0,2,"OpusHead".toByteArray()+ByteArray(11))+
            page(1,0,"OpusTags".toByteArray()+comments())+
            page(2,4,byteArrayOf(1,2,3))
        raw[raw.lastIndex]=99
        val source=receipt(raw)
        assertNull(A4PrivateOggTags.prepare(source,"opus",reference))
        assertEquals(listOf(source.file),temp.root.listFiles()!!.toList())
    }
}
