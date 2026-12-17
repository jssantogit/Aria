package com.music.aria.download

import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class A4PrivateMp3TagsTest {
    @get:Rule val directory=TemporaryFolder()
    private val reference=A4CatalogAcquisitionReference("Magnetic","ILLIT","SUPER REAL ME","ILLIT",
        160000L,2,1,false,"EP","2024-03-25",null,genres=listOf("Pop"))
    private val audio=byteArrayOf(0xff.toByte(),0xfb.toByte(),0x90.toByte(),0x64)+
        ByteArray(300) { (it*7).toByte() }
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun receipt(bytes:ByteArray):A0VerifiedByteStager.Receipt {
        val file=directory.newFile("a0-input.observed")
        file.writeBytes(bytes)
        return A0VerifiedByteStager.Receipt(file,bytes.size.toLong(),hash(bytes),"ID3_HEADER_ONLY")
    }
    private fun size(n:Int,safe:Boolean)=ByteArray(4) { i ->
        ((n ushr ((3-i)*(if(safe)7 else 8))) and (if(safe)127 else 255)).toByte()
    }
    private fun readSize(bytes:ByteArray,at:Int,safe:Boolean):Int {
        var n=0
        for(i in at until at+4)n=(n shl (if(safe)7 else 8)) or (bytes[i].toInt() and 255)
        return n
    }
    private fun frame(id:String,bytes:ByteArray,version:Int,flags:Int=0)=
        id.toByteArray()+size(bytes.size,version==4)+byteArrayOf(0,flags.toByte())+bytes
    private fun tag(version:Int,flags:Int=0,vararg frames:ByteArray):ByteArray {
        val body=ByteArrayOutputStream()
        frames.forEach { body.write(it) }
        return byteArrayOf(73,68,51,version.toByte(),0,flags.toByte())+
            size(body.size(),true)+body.toByteArray()+audio
    }
    private fun parsed(bytes:ByteArray):Pair<Map<String,ByteArray>,ByteArray> {
        val end=10+readSize(bytes,6,true)
        val version=bytes[3].toInt()
        val frames=linkedMapOf<String,ByteArray>()
        var at=10
        while(at<end) {
            val id=String(bytes,at,4,Charsets.US_ASCII)
            val n=readSize(bytes,at+4,version==4)
            assertFalse(frames.containsKey(id))
            frames[id]=bytes.copyOfRange(at+10,at+10+n)
            at+=10+n
        }
        assertEquals(end,at)
        return frames to bytes.copyOfRange(end,bytes.size)
    }
    private fun value(frame:ByteArray)=frame.copyOfRange(1,frame.size).toString(Charsets.UTF_16)

    @Test fun bareMpegReceivesId3WithoutChangingAudio() {
        val source=receipt(audio)
        val output=A4PrivateMp3Tags.prepare(source,"mp3",reference)!!
        val bytes=output.file.readBytes()
        val (frames,payload)=parsed(bytes)
        assertArrayEquals(audio,payload)
        assertArrayEquals(audio,source.file.readBytes())
        assertEquals(hash(bytes),output.sha256Hex)
        assertEquals("Magnetic",value(frames.getValue("TIT2")))
        assertEquals("ILLIT",value(frames.getValue("TPE2")))
        assertEquals("2024",value(frames.getValue("TYER")))
        assertEquals("2503",value(frames.getValue("TDAT")))
    }
    @Test fun v24PreservesUnknownFrameAndNormalizesExistingTitle() {
        val picture=ByteArray(200) { it.toByte() }
        val raw=tag(4,0,frame("TIT2",byteArrayOf(0)+"Peer title".toByteArray(),4),
            frame("APIC",picture,4))
        val source=receipt(raw)
        val result=A4PrivateMp3Tags.prepare(source,"mp3",reference)!!
        val (frames,payload)=parsed(result.file.readBytes())
        assertArrayEquals(audio,payload)
        assertArrayEquals(picture,frames.getValue("APIC"))
        assertEquals("Magnetic",value(frames.getValue("TIT2")))
        assertEquals("2024-03-25",value(frames.getValue("TDRC")))
        assertArrayEquals(raw,source.file.readBytes())
    }
    @Test fun convertedMp3CarriesPortableLyricsAndArtworkInTheActualId3File() {
        val lrc="[00:01.00]line one\n[00:04.00]line two"
        val enhanced="[00:01.00]<00:01.00>line <00:01.40>one"
        val cover=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xe0.toByte(),1,2,3)
        val result=A4PrivateMp3Tags.prepare(receipt(audio),"mp3",reference,
            artwork=cover,artworkMime="image/jpeg",
            lyrics=LyricsTag.Embeddable(lrc,enhanced))!!
        val (frames,payload)=parsed(result.file.readBytes())
        assertArrayEquals(audio,payload)
        val uslt=frames.getValue("USLT")
        assertEquals("eng",uslt.copyOfRange(1,4).toString(Charsets.US_ASCII))
        assertEquals(lrc,uslt.copyOfRange(6,uslt.size).toString(Charsets.UTF_16))
        assertTrue(frames.containsKey("TXXX"))
        val apic=frames.getValue("APIC")
        assertTrue(apic.toList().windowed(cover.size).any { it==cover.toList() })
    }

    @Test fun losslessSourceArtworkIsReadFromItsEmbeddedFlacPictureBlock() {
        val picture=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xe0.toByte(),9,8,7)
        fun be32(value:Int)=byteArrayOf((value ushr 24).toByte(),(value ushr 16).toByte(),
            (value ushr 8).toByte(),value.toByte())
        val mime="image/jpeg".toByteArray(Charsets.US_ASCII)
        val block=be32(3)+be32(mime.size)+mime+be32(0)+ByteArray(16)+
            be32(picture.size)+picture
        val flac="fLaC".toByteArray(Charsets.US_ASCII)+byteArrayOf(0,0,0,34)+ByteArray(34)+
            byteArrayOf(0x86.toByte(),(block.size ushr 16).toByte(),
                (block.size ushr 8).toByte(),block.size.toByte())+block+ByteArray(64)
        val source=directory.newFile("source.flac").apply { writeBytes(flac) }
        val artwork=checkNotNull(A5SourceMediaMetadata.artwork(source))
        assertEquals("image/jpeg",artwork.mime)
        assertArrayEquals(picture,artwork.bytes)
    }

    @Test fun unsupportedTagFlagsRetainOriginal() {
        val source=receipt(tag(3,128,frame("TIT2",byteArrayOf(0,65),3)))
        assertNull(A4PrivateMp3Tags.prepare(source,"mp3",reference))
        assertEquals(listOf(source.file),directory.root.listFiles()!!.toList())
    }
    @Test fun readOnlyTargetFrameRetainsOriginal() {
        val source=receipt(tag(4,0,frame("TIT2",byteArrayOf(0,65),4,1)))
        assertNull(A4PrivateMp3Tags.prepare(source,"mp3",reference))
        assertEquals(listOf(source.file),directory.root.listFiles()!!.toList())
    }
    @Test fun existingLegacyTagNoLongerContradictsId3v2() {
        val tail=ByteArray(128)
        "TAG".toByteArray().copyInto(tail)
        "Peer title".toByteArray().copyInto(tail,3)
        "Old artist".toByteArray().copyInto(tail,33)
        "Old album".toByteArray().copyInto(tail,63)
        "1999".toByteArray().copyInto(tail,93)
        "Keep comment".toByteArray().copyInto(tail,97)
        tail[126]=9
        tail[127]=17
        val raw=audio+tail
        val result=A4PrivateMp3Tags.prepare(receipt(raw),"mp3",reference)!!
        val (frames,payload)=parsed(result.file.readBytes())
        assertEquals("Magnetic",value(frames.getValue("TIT2")))
        assertArrayEquals(audio,payload.copyOfRange(0,audio.size))
        val legacy=payload.copyOfRange(audio.size,payload.size)
        fun field(at:Int,n:Int)=legacy.copyOfRange(at,at+n).toString(Charsets.ISO_8859_1).trimEnd(0.toChar())
        assertEquals("Magnetic",field(3,30))
        assertEquals("ILLIT",field(33,30))
        assertEquals("SUPER REAL ME",field(63,30))
        assertEquals("2024",field(93,4))
        assertEquals("Keep comment",field(97,28))
        assertEquals(2,legacy[126].toInt())
        assertEquals(17,legacy[127].toInt())
    }

    @Test fun mutatedSourceDoesNotProducePublicationReceipt() {
        val source=receipt(audio)
        val changed=audio.copyOf()
        changed[changed.lastIndex]=(changed.last().toInt() xor 1).toByte()
        source.file.writeBytes(changed)
        try {
            A4PrivateMp3Tags.prepare(source,"mp3",reference)
            fail("mutated original accepted")
        } catch(_:IOException) {}
        assertEquals(listOf(source.file),directory.root.listFiles()!!.toList())
    }
}
