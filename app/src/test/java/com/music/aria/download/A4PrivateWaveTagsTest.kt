package com.music.aria.download

import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class A4PrivateWaveTagsTest {
    @get:Rule val temp=TemporaryFolder()
    private val reference=A4CatalogAcquisitionReference("Magnetic","ILLIT","SUPER REAL ME","ILLIT",
        160000L,2,1,false,"EP","2024",null,genres=listOf("Pop"))
    private val fmt=byteArrayOf(1,0,1,0,0x44,0xac.toByte(),0,0,0x88.toByte(),0x58,1,0,2,0,16,0)
    private val audio=ByteArray(128) { (it*5).toByte() }
    private fun hash(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun le(n:Int)=ByteArray(4) { (n ushr (8*it)).toByte() }
    private fun readLe(b:ByteArray,at:Int)=(0..3).fold(0) { n,i ->
        n or ((b[at+i].toInt() and 255) shl (8*i)) }
    private fun chunk(name:String,bytes:ByteArray)=name.toByteArray()+le(bytes.size)+bytes+
        (if(bytes.size%2!=0)byteArrayOf(0) else byteArrayOf())
    private fun wave(vararg chunks:ByteArray):ByteArray {
        val out=ByteArrayOutputStream()
        out.write("WAVE".toByteArray())
        chunks.forEach { out.write(it) }
        return "RIFF".toByteArray()+le(out.size())+out.toByteArray()
    }
    private fun chunks(b:ByteArray,offset:Int):List<Pair<String,ByteArray>> {
        val result=mutableListOf<Pair<String,ByteArray>>()
        var at=offset
        while(at<b.size) {
            val name=String(b,at,4,Charsets.US_ASCII)
            val n=readLe(b,at+4)
            result.add(name to b.copyOfRange(at+8,at+8+n))
            at+=8+n+n%2
        }
        assertEquals(b.size,at)
        return result
    }
    private fun receipt(raw:ByteArray):A0VerifiedByteStager.Receipt {
        val f=temp.newFile("a0-source.observed")
        f.writeBytes(raw)
        return A0VerifiedByteStager.Receipt(f,raw.size.toLong(),hash(raw),"WAV")
    }
    @Test fun addsInfoAndUpdatesRiffLengthWithoutChangingAudio() {
        val junk=byteArrayOf(1,2,3)
        val raw=wave(chunk("fmt ",fmt),chunk("JUNK",junk),chunk("data",audio))
        val source=receipt(raw)
        val result=A4PrivateWaveTags.prepare(source,"wav",reference)!!
        val bytes=result.file.readBytes()
        assertEquals(bytes.size-8,readLe(bytes,4))
        val fields=chunks(bytes,12).toMap()
        assertArrayEquals(fmt,fields.getValue("fmt "))
        assertArrayEquals(junk,fields.getValue("JUNK"))
        assertArrayEquals(audio,fields.getValue("data"))
        val info=chunks(fields.getValue("LIST"),4).toMap()
        assertEquals("Magnetic\u0000",info.getValue("INAM").toString(Charsets.ISO_8859_1))
        assertEquals("2\u0000",info.getValue("ITRK").toString(Charsets.ISO_8859_1))
        assertArrayEquals(raw,source.file.readBytes())
        assertEquals(hash(bytes),result.sha256Hex)
    }
    @Test fun replacesInfoAndPreservesUnrelatedComment() {
        val old="INFO".toByteArray()+chunk("INAM","old\u0000".toByteArray())+
            chunk("ICMT","keep\u0000".toByteArray())
        val raw=wave(chunk("fmt ",fmt),chunk("LIST",old),chunk("data",audio))
        val result=A4PrivateWaveTags.prepare(receipt(raw),"wav",reference)!!
        val rows=chunks(result.file.readBytes(),12)
        assertEquals(1,rows.count { it.first=="LIST" })
        val info=chunks(rows.single { it.first=="LIST" }.second,4)
        assertEquals(1,info.count { it.first=="INAM" })
        assertEquals("keep\u0000",info.single { it.first=="ICMT" }.second.toString(Charsets.ISO_8859_1))
        assertArrayEquals(audio,rows.single { it.first=="data" }.second)
    }
    @Test fun competingEmbeddedId3KeepsOriginal() {
        val raw=wave(chunk("fmt ",fmt),chunk("ID3 ",byteArrayOf(1,2)),chunk("data",audio))
        val source=receipt(raw)
        assertNull(A4PrivateWaveTags.prepare(source,"wav",reference))
        assertEquals(listOf(source.file),temp.root.listFiles()!!.toList())
    }
    @Test fun nonLatinTextDoesNotGetCorruptedByLegacyInfo() {
        val source=receipt(wave(chunk("fmt ",fmt),chunk("data",audio)))
        assertNull(A4PrivateWaveTags.prepare(source,"wav",reference.copy(title="磁気")))
        assertEquals(listOf(source.file),temp.root.listFiles()!!.toList())
    }
}
