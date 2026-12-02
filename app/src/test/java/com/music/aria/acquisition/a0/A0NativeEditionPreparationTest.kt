package com.music.aria.acquisition.a0

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class A0NativeEditionPreparationTest {
    private val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot()

    @Test fun exactNamespaceAndResourceTypeNeverBecomeAnotherProvider() {
        assertEquals(A0NativeEditionPreparation.Target.Itunes("br",123),
            A0NativeEditionPreparation.parse("itunes:br:album:123"))
        assertEquals(A0NativeEditionPreparation.Target.AppleMusic("jp","123"),
            A0NativeEditionPreparation.parse("apple_music_web:jp:album:123"))
        assertEquals(A0NativeEditionPreparation.Target.Discogs(123),
            A0NativeEditionPreparation.parse("discogs:release:123"))
        for(key in listOf("123","Fixture Album","itunes:br:track:123",
            "itunes:BR:album:123","itunes:br:album:0123","itunes:br:album:9223372036854775808",
            "apple_music_web:br:playlist:123","apple_music_web:br:song:123",
            "apple_music_web:br:album:1234567890123","discogs:master:123",
            "discogs:release:123:position:1","discogs:release:0"," discogs:release:123",
            "catalog:RELEASE:541adf5a-48d4-4f7b-a7bb-afd3cea5af27",
            "apple_music_web:br:album:123\n")) {
            assertNull(key,A0NativeEditionPreparation.parse(key))
        }
    }

    @Test fun deniedOrMalformedExplicitRequestDoesNotDispatchAndFailureDoesNotFallback()=runBlocking {
        var calls=0
        val resolver=A0NativeEditionPreparation { target,_,_,_ ->
            assertEquals(A0NativeEditionPreparation.Target.Discogs(123),target)
            calls++
            null
        }
        assertNull(resolver.prepare("discogs:release:123",false,quality,{true}))
        assertNull(resolver.prepare("discogs:master:123",true,quality,{true}))
        assertNull(resolver.prepare("discogs:release:123",true,quality,{false}))
        assertEquals(0,calls)
        assertNull(resolver.prepare("discogs:release:123",true,quality,{true}))
        assertEquals(1,calls)
    }

    @Test fun selectedProviderAndQualityAreRetainedUntilIrreversibleRevocation()=runBlocking {
        var calls=0
        var refreshes=0
        var current=true
        var refreshValid=true
        val revisions=mutableListOf<String>()
        val resolver=A0NativeEditionPreparation { target,revision,snapshot,isCurrent ->
            assertEquals(A0NativeEditionPreparation.Target.AppleMusic("br","123"),target)
            assertSame(quality,snapshot)
            assertTrue(isCurrent())
            calls++
            revisions.add(revision)
            A0NativeEditionPreparation.Observation(1) {
                refreshes++
                refreshValid && isCurrent()
            }
        }
        val first=checkNotNull(resolver.prepare("apple_music_web:br:album:123",true,quality,{current}))
        assertEquals(1,first.trackCount)
        assertFalse(first.authorizesTransfer)
        assertFalse(first.authorizesPublication)
        assertTrue(first.revalidate())
        assertEquals(1,calls)
        current=false
        assertFalse(first.revalidate())
        current=true
        assertFalse(first.revalidate())
        assertEquals(1,refreshes)
        val second=checkNotNull(resolver.prepare("apple_music_web:br:album:123",true,quality,{current}))
        assertEquals(2,revisions.distinct().size)
        refreshValid=false
        assertFalse(second.revalidate())
        refreshValid=true
        assertFalse(second.revalidate())
        assertEquals(2,refreshes)
        assertEquals(2,calls)
        assertFalse(second.javaClass.methods.any { java.util.List::class.java.isAssignableFrom(it.returnType) })
    }

    @Test fun permissionRevocationCancelsOnlyTheScopedReadAndNeverRestoresPreview()=runBlocking {
        val entered=CompletableDeferred<Unit>()
        val waiting=CompletableDeferred<Boolean>()
        var current=true
        var registered:Job?=null
        var registrations=0
        var releases=0
        val resolver=A0NativeEditionPreparation { _,_,_,_ ->
            A0NativeEditionPreparation.Observation(2) {
                entered.complete(Unit)
                waiting.await()
            }
        }
        val preview=checkNotNull(resolver.prepare("itunes:br:album:123",true,quality,{current}) { job ->
            registered=job
            registrations++
            { releases++; if(registered===job)registered=null }
        })
        assertEquals(1,releases)
        val refresh=async {
            try { preview.revalidate() }catch(_:CancellationException) { false }
        }
        entered.await()
        current=false
        checkNotNull(registered).cancel(CancellationException("revoked"))
        assertFalse(refresh.await())
        current=true
        assertFalse(preview.revalidate())
        assertEquals(2,registrations)
        assertEquals(2,releases)
    }
}
