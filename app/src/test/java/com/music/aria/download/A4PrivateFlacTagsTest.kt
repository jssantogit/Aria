package com.music.aria.download

import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class A4PrivateFlacTagsTest {
    @get:Rule val directory = TemporaryFolder()
    private val reference = A4CatalogAcquisitionReference(
        "Magnetic","ILLIT","SUPER REAL ME","ILLIT",
        160000L,2,1,false,"EP","2024",null,genres=listOf("Pop"),
    )
    private val payload = ByteArray(129) { (it * 7).toByte() }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun comments(vararg values: String): ByteArray {
        val out = ByteArrayOutputStream()
        fun int(n: Int) { repeat(4) { out.write(n ushr (it * 8)) } }
        fun bytes(s: String) { val raw=s.toByteArray(Charsets.UTF_8); int(raw.size); out.write(raw) }
        bytes("fixture")
        int(values.size)
        values.forEach(::bytes)
        return out.toByteArray()
    }
    private fun file(vararg blocks: Pair<Int,ByteArray>): ByteArray {
        val out=ByteArrayOutputStream()
        out.write("fLaC".toByteArray())
        blocks.forEachIndexed { index, (type,data) ->
            out.write(type or (if(index == blocks.lastIndex) 128 else 0))
            out.write(data.size ushr 16)
            out.write(data.size ushr 8)
            out.write(data.size)
            out.write(data)
        }
        out.write(payload)
        return out.toByteArray()
    }
    private fun receipt(bytes:ByteArray): A0VerifiedByteStager.Receipt {
        val file=directory.newFile("a0-input.observed")
        file.writeBytes(bytes)
        return A0VerifiedByteStager.Receipt(file,bytes.size.toLong(),sha(bytes),"FLAC_HEADER_ONLY")
    }
    private fun parse(bytes: ByteArray): Pair<List<Pair<Int,ByteArray>>,ByteArray> {
        var position=4
        val blocks=mutableListOf<Pair<Int,ByteArray>>()
        do {
            val head=bytes[position++].toInt() and 255
            val n=((bytes[position++].toInt() and 255) shl 16) or
                ((bytes[position++].toInt() and 255) shl 8) or (bytes[position++].toInt() and 255)
            blocks.add((head and 127) to bytes.copyOfRange(position,position+n))
            position+=n
        } while(head and 128 == 0)
        return blocks to bytes.copyOfRange(position,bytes.size)
    }
    private fun decodeComments(bytes: ByteArray): List<String> {
        val input=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun read():String = ByteArray(input.int).also { input.get(it) }.toString(Charsets.UTF_8)
        assertEquals("fixture",read())
        return List(input.int) { read() }
    }
    @Test fun normalizedDerivativePreservesOriginalAndAudioAndUnrelatedMetadata() {
        val stream=ByteArray(34) { it.toByte() }
        val picture=byteArrayOf(8,9,10)
        val raw=file(0 to stream,4 to comments("title=Peer name","ARTIST=Unknown","COMMENT=keep",
            "ISRC=USABC2412345","ALBUM ARTIST=Old"),6 to picture)
        val original=receipt(raw)
        val prepared=A4PrivateFlacTags.prepare(original,"flac",reference)!!
        assertNotEquals(original.file,prepared.file)
        assertArrayEquals(raw,original.file.readBytes())
        val transformed=prepared.file.readBytes()
        assertEquals(transformed.size.toLong(),prepared.byteCount)
        assertEquals(sha(transformed),prepared.sha256Hex)
        assertNotEquals(original.sha256Hex,prepared.sha256Hex)
        val (blocks,audio)=parse(transformed)
        assertArrayEquals(payload,audio)
        assertArrayEquals(stream,blocks[0].second)
        assertArrayEquals(picture,blocks[2].second)
        val tags=decodeComments(blocks[1].second)
        assertTrue(tags.containsAll(listOf("TITLE=Magnetic","ARTIST=ILLIT","ALBUM=SUPER REAL ME",
            "ALBUMARTIST=ILLIT","TRACKNUMBER=2","DISCNUMBER=1","DATE=2024","GENRE=Pop",
            "COMMENT=keep","ISRC=USABC2412345")))
        assertFalse(tags.any { it.contains("Peer name") || it.contains("Unknown") || it.contains("Old") })
        assertFalse(tags.any { it.startsWith("MUSICBRAINZ") })
    }
    @Test fun missingCommentBlockIsInsertedWithoutChangingAudio() {
        val raw=file(0 to ByteArray(34))
        val result=A4PrivateFlacTags.prepare(receipt(raw),"flac",reference)!!
        val (blocks,audio)=parse(result.file.readBytes())
        assertEquals(listOf(0,4),blocks.map { it.first })
        assertArrayEquals(payload,audio)
    }
    @Test fun unsupportedContainerAndDuplicateCommentsKeepOriginal() {
        val original=receipt(file(0 to ByteArray(34),4 to comments("TITLE=One"),4 to comments("TITLE=Two")))
        assertNull(A4PrivateFlacTags.prepare(original,"mp3",reference))
        assertNull(A4PrivateFlacTags.prepare(original,"flac",reference))
        assertEquals(listOf(original.file),directory.root.listFiles()!!.toList())
    }
    @Test fun changedSourceDigestFailsBeforePublicationAndCleansDerivative() {
        val original=receipt(file(0 to ByteArray(34)))
        val changed=original.file.readBytes()
        changed[changed.lastIndex]=(changed.last().toInt() xor 1).toByte()
        original.file.writeBytes(changed)
        try {
            A4PrivateFlacTags.prepare(original,"flac",reference)
            fail("changed original accepted")
        } catch (_:IOException) {}
        assertEquals(listOf(original.file),directory.root.listFiles()!!.toList())
    }
    @Test fun cancellationDoesNotLeaveDerivative() {
        val original=receipt(file(0 to ByteArray(34)))
        var checks=0
        try {
            A4PrivateFlacTags.prepare(original,"flac",reference) { ++checks >= 5 }
            fail("cancelled preparation accepted")
        } catch (_:IOException) {}
        assertEquals(listOf(original.file),directory.root.listFiles()!!.toList())
    }
}
