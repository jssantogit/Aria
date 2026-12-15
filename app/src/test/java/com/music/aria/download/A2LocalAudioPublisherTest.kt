package com.music.aria.download

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class A2LocalAudioPublisherTest {
    @get:Rule val temp=TemporaryFolder()

    private fun wav():ByteArray = ByteArray(128).also { bytes ->
        "RIFF".toByteArray().copyInto(bytes,0)
        "WAVE".toByteArray().copyInto(bytes,8)
        "fmt ".toByteArray().copyInto(bytes,12)
    }
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun file(bytes:ByteArray):File=temp.newFile().apply { writeBytes(bytes) }

    private class FakeSink: A2LocalAudioPublisher.PendingDestination {
        val bytes=ByteArrayOutputStream()
        var published=false
        var aborted=false
        var failAfterBytes=false
        var uri="content://media/external/audio/media/42"
        var renamedUri:String?=null
        var abortResult=true
        var onPublish:()->Unit={}
        override fun recoveryUri():String=uri
        override fun currentUri():String=renamedUri ?: uri
        override fun openStream():OutputStream = if(!failAfterBytes) bytes else
            object:OutputStream() {
                override fun write(b:Int) { throw IOException("sink failed") }
                override fun write(b:ByteArray,off:Int,len:Int) { throw IOException("sink failed") }
            }
        override fun publish():String { onPublish();published=true;return renamedUri ?: uri }
        override fun abort():Boolean { aborted=true;return abortResult }
    }

    private class RecordingFactory(
        val sink:FakeSink=FakeSink()
    ):A2LocalAudioPublisher.DestinationFactory {
        var opened=0
        var lastName:String?=null
        var lastMime:String?=null
        override fun createPending(name:String,mime:String):A2LocalAudioPublisher.PendingDestination {
            opened++
            lastName=name
            lastMime=mime
            return sink
        }
    }

    @Test fun taggedPrivateDerivativeUsesItsOwnHashAtPublicationBoundary() {
        val raw=byteArrayOf(0xff.toByte(),0xfb.toByte(),0x90.toByte(),0x64)+ByteArray(300)
        val source=file(raw)
        val original=com.music.aria.acquisition.a0.A0VerifiedByteStager.Receipt(
            source,raw.size.toLong(),sha(raw),"MPEG")
        val reference=A4CatalogAcquisitionReference("Title","Artist","Album","Artist",
            160000L,1,1,false,"Album","2024",null)
        val derivative=A4PrivateMp3Tags.prepare(original,"mp3",reference)!!
        val factory=RecordingFactory()
        val published=A2LocalAudioPublisher.publish(derivative.file,"01 - Title.mp3",
            derivative.byteCount,derivative.sha256Hex,factory)
        assertEquals(derivative.sha256Hex,published.sha256Hex)
        assertEquals(derivative.byteCount,published.byteCount)
        assertArrayEquals(derivative.file.readBytes(),factory.sink.bytes.toByteArray())
        assertArrayEquals(raw,source.readBytes())
        assertNotEquals(original.sha256Hex,published.sha256Hex)
        val wrong=RecordingFactory()
        try {
            A2LocalAudioPublisher.publish(derivative.file,"01 - Title.mp3",
                derivative.byteCount,original.sha256Hex,wrong)
            fail("transport hash must not authorize different publication bytes")
        } catch(_:IOException) {}
        assertTrue(wrong.sink.aborted)
        assertFalse(wrong.sink.published)
    }

    @Test fun verifiedWavPublishesOnlyAfterBytesAndDigestMatch() {
        val bytes=wav()
        val factory=RecordingFactory()
        val result=A2LocalAudioPublisher.publish(
            file(bytes),"Sample.wav",bytes.size.toLong(),sha(bytes),factory)
        assertEquals("content://media/external/audio/media/42",result.contentUri)
        assertEquals("audio/x-wav",result.mimeType)
        assertEquals("Sample.wav",factory.lastName)
        assertArrayEquals(bytes,factory.sink.bytes.toByteArray())
        assertTrue(factory.sink.published)
        assertFalse(factory.sink.aborted)
    }

    @Test fun changedProviderUriIsRecordedBeforeUncertainAbortAndNeverReportedAsPublished() {
        val bytes=wav()
        val factory=RecordingFactory()
        val reserved=mutableListOf<String>()
        val aliases=mutableListOf<Pair<String,String>>()
        val aborted=mutableListOf<String>()
        factory.sink.renamedUri="content://saf.test/tree/root/document/renamed-42"
        factory.sink.abortResult=false
        try {
            A2LocalAudioPublisher.publish(
                file(bytes),"Sample.wav",bytes.size.toLong(),sha(bytes),factory,
                onDestinationReserved={reserved+=it},
                onDestinationIdentityChanged={before,after->aliases+=before to after},
                onDestinationAborted={aborted+=it},
            )
            fail("Changed SAF document identity must not become AVAILABLE")
        }catch(error:IOException) {
            assertTrue(error.message.orEmpty().contains("changed"))
        }
        assertEquals(listOf("content://media/external/audio/media/42"),reserved)
        assertEquals(listOf(
            "content://media/external/audio/media/42" to
                "content://saf.test/tree/root/document/renamed-42"),aliases)
        assertTrue(factory.sink.aborted)
        assertTrue(aborted.isEmpty()) // deletion was not positively confirmed
    }

    @Test fun providerIdentityChangeReportedEvenWhenPostRenameVerificationThrows() {
        val bytes=wav()
        val factory=RecordingFactory()
        val aliases=mutableListOf<Pair<String,String>>()
        factory.sink.renamedUri="content://saf.test/tree/root/document/renamed-after-query"
        factory.sink.onPublish={ throw IOException("post-rename verification failed") }
        try {
            A2LocalAudioPublisher.publish(
                file(bytes),"Sample.wav",bytes.size.toLong(),sha(bytes),factory,
                onDestinationIdentityChanged={before,after->aliases+=before to after},
            )
            fail("Provider failure after identity change must fail closed")
        }catch(_:IOException){}
        // currentUri() is sampled on the exceptional path, so even a provider
        // verification failure cannot silently erase the changed identity.
        assertEquals(1,aliases.size)
        assertEquals("content://media/external/audio/media/42",aliases.single().first)
        assertEquals(factory.sink.renamedUri,aliases.single().second)
    }

    @Test fun cannotPublishWhenObservedReceiptHashDoesNotMatch() {
        val bytes=wav()
        val factory=RecordingFactory()
        try {
            A2LocalAudioPublisher.publish(file(bytes),"Sample.wav",bytes.size.toLong(),
                "0".repeat(64),factory)
            fail("Mismatch should abort")
        }catch(_:IOException){}
        assertFalse(factory.sink.published)
        assertTrue(factory.sink.aborted)
    }

    @Test fun badSizeCannotReserveAnyUserVisibleFile() {
        val bytes=wav();val factory=RecordingFactory()
        try {
            A2LocalAudioPublisher.publish(file(bytes),"Sample.wav",bytes.size+1L,
                sha(bytes),factory)
            fail("Wrong size must fail")
        }catch(_:IOException){}
        assertEquals(0,factory.opened)
    }

    @Test fun disguisedAudioIsNotPublished() {
        val bytes=ByteArray(128){0x45}
        val factory=RecordingFactory()
        try {
            A2LocalAudioPublisher.publish(file(bytes),"Sample.wav",bytes.size.toLong(),
                sha(bytes),factory)
            fail("Invalid header must fail")
        }catch(_:IOException){}
        assertEquals(0,factory.opened)
    }

    @Test fun remotePathsAndFilenameTraversalRejectedBeforeOpeningDestination() {
        for(name in listOf("../evil.wav","subdir/song.wav","subdir\\song.wav",
            ".", "..", "song.wav.part", "hello\n.wav")) {
            val bytes=wav();val factory=RecordingFactory()
            try {
                A2LocalAudioPublisher.publish(file(bytes),name,bytes.size.toLong(),
                    sha(bytes),factory)
                fail("Filename should be rejected")
            }catch(_:IllegalArgumentException){}
            assertEquals(name,0,factory.opened)
        }
    }

    @Test fun mismatchedExtensionAndAudioHeaderNeverReservesDestination() {
        val bytes=wav();val factory=RecordingFactory()
        try {
            A2LocalAudioPublisher.publish(file(bytes),"not-wav.mp3",
                bytes.size.toLong(),sha(bytes),factory)
            fail("Container and extension mismatch must be rejected")
        }catch(_:IOException){}
        assertEquals(0,factory.opened)
    }

    @Test fun cancellationBeforePublicationAbortsPendingFile() {
        val bytes=wav()
        val factory=RecordingFactory()
        var polls=0
        try {
            A2LocalAudioPublisher.publish(file(bytes),"Sample.wav",
                bytes.size.toLong(),sha(bytes),factory) { ++polls>=2 }
            fail("Cancellation should abort pending output")
        }catch(_:IOException){}
        assertTrue(factory.sink.aborted)
        assertFalse(factory.sink.published)
    }

    @Test fun interruptedOutputIsAbortedAndNeverPublished() {
        val bytes=wav();val factory=RecordingFactory(FakeSink().apply{failAfterBytes=true})
        try {
            A2LocalAudioPublisher.publish(file(bytes),"Sample.wav",bytes.size.toLong(),
                sha(bytes),factory)
            fail("Failed copy should abort")
        }catch(_:IOException){}
        assertTrue(factory.sink.aborted)
        assertFalse(factory.sink.published)
    }

    @Test fun destinationCollisionIsNotSilentlyOverwritten() {
        val bytes=wav()
        val factory=object:A2LocalAudioPublisher.DestinationFactory {
            override fun createPending(name:String,mime:String):
                A2LocalAudioPublisher.PendingDestination =
                    throw IOException("destination already exists")
        }
        try{
            A2LocalAudioPublisher.publish(file(bytes),"Sample.wav",bytes.size.toLong(),
                sha(bytes),factory)
            fail("Collision must fail")
        }catch(_:IOException){}
    }
    @Test fun realAdtsAacHeaderMayPublishAsAacButNeverAsM4a() {
        val bytes=ByteArray(128).also { out ->
            // MPEG-4 AAC-LC, 44.1 kHz, stereo, ADTS frame length 128.
            byteArrayOf(0xff.toByte(),0xf1.toByte(),0x50,0x80.toByte(),
                0x10,0x1f,0xfc.toByte()).copyInto(out)
        }
        val factory=RecordingFactory()
        val saved=A2LocalAudioPublisher.publish(
            file(bytes),"Sample.aac",bytes.size.toLong(),sha(bytes),factory)
        assertEquals("audio/aac",saved.mimeType)
        assertTrue(factory.sink.published)
        val otherFactory=RecordingFactory()
        try {
            A2LocalAudioPublisher.publish(
                file(bytes),"Sample.m4a",bytes.size.toLong(),sha(bytes),otherFactory)
            fail("ADTS is not an ISO-BMFF M4A container")
        } catch(_:IOException) {}
        assertEquals(0,otherFactory.opened)
    }

    @Test fun largeStagedFilePassesSizeGateButCancellationPreventsPublication() {
        val large=temp.newFile("large-hires-stage.flac")
        java.io.RandomAccessFile(large,"rw").use { it.setLength(96L*1024L*1024L) }
        val factory=RecordingFactory()
        try {
            A2LocalAudioPublisher.publish(large,"large-hires.flac",large.length(),
                "0".repeat(64),factory,isCancelled={true})
            fail("Cancelled publication must not reserve MediaStore")
        } catch (e:IOException) {
            assertTrue(e.message.orEmpty().contains("cancelled"))
        }
        assertEquals(0,factory.opened)
    }


    @Test fun exactDestinationIdentityIsDurablyReservedBeforeProviderVisibility() {
        val bytes=wav()
        val factory=RecordingFactory()
        var reserved:String?=null
        var aborted:String?=null
        val sink=factory.sink
        // The fixture models the provider visibility boundary: publish is
        // forbidden until the durable reservation callback has returned.
        sink.onPublish={ assertEquals(sink.uri,reserved) }
        val result=A2LocalAudioPublisher.publish(
            file(bytes),"Sample.wav",bytes.size.toLong(),sha(bytes),factory,
            onDestinationReserved={ uri -> reserved=uri },
            onDestinationAborted={ uri -> aborted=uri },
        )
        assertEquals(sink.uri,reserved)
        assertEquals(reserved,result.contentUri)
        assertNull(aborted)
        assertTrue(sink.published)
    }

    @Test fun confirmedAbortReleasesThePreviouslyReservedDestinationIdentity() {
        val bytes=wav()
        val factory=RecordingFactory()
        var reserved:String?=null
        var cleared:String?=null
        var polls=0
        try {
            A2LocalAudioPublisher.publish(
                file(bytes),"Sample.wav",bytes.size.toLong(),sha(bytes),factory,
                isCancelled={ ++polls>=2 },
                onDestinationReserved={ reserved=it },
                onDestinationAborted={ cleared=it },
            )
            fail("Cancellation must abort the pending destination")
        }catch(_:IOException){}
        assertEquals(factory.sink.uri,reserved)
        assertEquals(reserved,cleared)
        assertTrue(factory.sink.aborted)
        assertFalse(factory.sink.published)
    }

    private fun ogg(opus:Boolean)=ByteArray(128).also { bytes ->
        "OggS".toByteArray().copyInto(bytes,0)
        bytes[5]=2
        bytes[26]=1
        if(opus) {
            bytes[27]=19
            "OpusHead".toByteArray().copyInto(bytes,28)
            bytes[36]=1;bytes[37]=2
        }else {
            bytes[27]=30;bytes[28]=1
            "vorbis".toByteArray().copyInto(bytes,29)
            bytes[39]=2
            bytes[40]=0x80.toByte();bytes[41]=0xbb.toByte()
        }
    }

    @Test fun onlyMatchingOggCodecAndExtensionMayPublish() {
        for((opus,name,mime) in listOf(
            Triple(true,"Test.opus","audio/opus"),
            Triple(false,"Test.ogg","audio/ogg"))) {
            val bytes=ogg(opus)
            val sink=RecordingFactory()
            val published=A2LocalAudioPublisher.publish(
                file(bytes),name,bytes.size.toLong(),sha(bytes),sink)
            assertEquals(mime,published.mimeType)
            assertTrue(sink.sink.published)
            val other=RecordingFactory()
            try {
                A2LocalAudioPublisher.publish(file(bytes),
                    if(opus)"Test.ogg" else "Test.opus",
                    bytes.size.toLong(),sha(bytes),other)
                fail("Ogg codec and extension mismatch")
            }catch(_:IOException){}
            assertEquals(0,other.opened)
        }
    }
}
