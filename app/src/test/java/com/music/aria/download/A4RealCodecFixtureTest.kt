package com.music.aria.download

import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The dedicated native CI generates owned synthetic tones and requires a
 * derivative for each codec. Ordinary unit test runs need no local ffmpeg.
 * The CI independently decodes the original and derivative to PCM.
 */
class A4RealCodecFixtureTest {
    @Test fun prepareRealCodecDerivativesForIndependentPcmComparison() {
        val sourcePath=System.getenv("ARIA_TAG_FIXTURE_DIR")
        val outputPath=System.getenv("ARIA_TAG_OUTPUT_DIR")
        assumeTrue("Only the dedicated real-codec job supplies fixtures",
            !sourcePath.isNullOrBlank() && !outputPath.isNullOrBlank())
        val source=File(checkNotNull(sourcePath))
        val output=File(checkNotNull(outputPath))
        assertTrue(source.isDirectory)
        assertTrue(output.isDirectory || output.mkdirs())
        val reference=A4CatalogAcquisitionReference("Canonical tone","Aria fixture","Owned audio",
            "Aria fixture",2000L,2,1,false,"EP","2024",null,genres=listOf("Pop"))
        fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        for(extension in listOf("mp3","flac","ogg","opus","wav")) {
            val file=File(source,"tone."+extension)
            val bytes=file.readBytes()
            val receipt=A0VerifiedByteStager.Receipt(file,bytes.size.toLong(),hash(bytes),"fixture")
            val candidate=when(extension) {
                "mp3" -> A4PrivateMp3Tags.prepare(receipt,extension,reference)
                "flac" -> A4PrivateFlacTags.prepare(receipt,extension,reference)
                "ogg","opus" -> A4PrivateOggTags.prepare(receipt,extension,reference)
                else -> A4PrivateWaveTags.prepare(receipt,extension,reference)
            }
            assertNotNull(extension,candidate)
            val prepared=checkNotNull(candidate)
            try {
                assertArrayEquals(bytes,file.readBytes())
                val derivative=prepared.file.readBytes()
                assertEquals(derivative.size.toLong(),prepared.byteCount)
                assertEquals(hash(derivative),prepared.sha256Hex)
                assertNotEquals(receipt.sha256Hex,prepared.sha256Hex)
                val destination=File(output,"tone."+extension)
                assertFalse("Unexpected pre-existing output",destination.exists())
                destination.writeBytes(derivative)
            } finally {
                assertTrue(prepared.file.delete())
            }
        }
    }
}
