package com.music.aria.data.catalog.provider.spotify

import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpotifyIdentityLinksTest {
    private val mbid="12345678-1234-1234-1234-123456789abc"
    private val other="22345678-1234-1234-1234-123456789abc"
    private val id="a".repeat(22)
    private val id2="b".repeat(22)
    private val artistType="769085a1-c2f7-4c24-a532-2375a77693bd"
    private val releaseType="08445ccf-7b99-4438-9f9a-fb9ac18099ee"
    private val recordingType="7e41ef12-a124-4324-afdb-fdbae687a89c"
    private fun relation(type:String,url:String,ended:Boolean=false,video:Boolean=false) =
        """{"type-id":"$type","direction":"forward","target-type":"url","ended":$ended,
            "attributes":[${if(video) "\"video\"" else ""}],"url":{"resource":"$url"}}"""
    private fun response(vararg rel:String,subject:String=mbid) =
        """{"id":"$subject","relations":[${rel.joinToString(",")}]}"""
    private val provider=BuiltInProviderKeys.MUSICBRAINZ
    private val cap=ProviderCapability.IDENTITY
    private fun policy(enabled:Boolean)=ProviderCapabilityPolicy(listOf(ProviderDescriptor(provider,setOf(cap),ProviderReadiness.READY)),
        mapOf(cap to listOf(ProviderChoice(provider,enabled,0))))
    @Test fun activeTypedExactSubjectOnlyAndNoGroupEditionInference(){
        val subject=spotifyMbSubject("catalog:ARTIST:$mbid")!!
        val valid=relation(artistType,"https://open.spotify.com/artist/$id")
        assertEquals(Key(Kind.ARTIST,id),parseSpotifyMbLink(subject,response(valid))?.key)
        assertNull(parseSpotifyMbLink(subject,response(valid,subject=other)))
        assertNull(parseSpotifyMbLink(subject,response(relation(releaseType,"https://open.spotify.com/artist/$id")))?.key)
        assertNull(parseSpotifyMbLink(subject,response(relation(artistType,"https://open.spotify.com/album/$id"))))
        assertNull(parseSpotifyMbLink(subject,response(relation(artistType,"https://open.spotify.com.evil.test/artist/$id")))?.key)
        assertNull(parseSpotifyMbLink(subject,response(relation(artistType,"https://open.spotify.com/artist/$id",ended=true)))?.key)
        assertNull(parseSpotifyMbLink(subject,response(valid,relation(artistType,"https://open.spotify.com/artist/$id2")))?.key)
        assertEquals(Key(Kind.ARTIST,id),parseSpotifyMbLink(subject,response(valid,valid))?.key)
        assertNull(spotifyMbSubject("catalog:RELEASE_GROUP:$mbid"))
        val release=spotifyMbSubject("catalog:RELEASE:$mbid")!!
        assertEquals(Key(Kind.ALBUM,id),parseSpotifyMbLink(release,response(relation(releaseType,"https://open.spotify.com/album/$id")))?.key)
        val recording=spotifyMbSubject("catalog:RECORDING:$mbid")!!
        assertEquals(Key(Kind.TRACK,id),parseSpotifyMbLink(recording,response(relation(recordingType,"https://open.spotify.com/track/$id")))?.key)
        assertNull(parseSpotifyMbLink(recording,response(relation(recordingType,"https://open.spotify.com/track/$id",video=true)))?.key)
    }
    @Test fun appleArtistRequiresExplicitReverseThenForwardAndCachesSameLease()=runBlocking {
        var reverse=0;var forward=0
        val gate=ProviderPolicyGate(policy(true));val ticket=gate.open(cap,provider)!!
        val links=SpotifyIdentityLinks(
            source=SpotifyMbLookup{entity,subject->
                forward++;assertEquals("artist",entity);assertEquals(mbid,subject)
                response(relation(artistType,"https://open.spotify.com/artist/$id"))
            },
            reverse=SpotifyAppleArtistLookup{artist,market,url->
                reverse++;assertEquals(123L,artist);assertEquals("br",market);assertEquals("https://music.apple.com/br/artist/123",url);mbid
            })
        repeat(2){assertEquals(Key(Kind.ARTIST,id),links.resolve("apple_music_web:br:artist:123",Kind.ARTIST,gate,ticket){true})}
        assertEquals(1,reverse);assertEquals(1,forward)
        assertNull(links.resolve("apple_music_web:br:album:123",Kind.ALBUM,gate,ticket){true})
        gate.replace(policy(false))
        assertNull(links.resolve("apple_music_web:br:artist:123",Kind.ARTIST,gate,ticket){true})
        assertEquals(1,reverse);assertEquals(1,forward)
    }
    @Test fun cannotPublishAfterRevocationAndMissingRelationNeverSearchesByName()=runBlocking {
        val gate=ProviderPolicyGate(policy(true));val ticket=gate.open(cap,provider)!!
        var calls=0
        val links=SpotifyIdentityLinks(source=SpotifyMbLookup{_,_->
            calls++;gate.replace(policy(false))
            response(relation(artistType,"https://open.spotify.com/artist/$id"))
        },reverse=SpotifyAppleArtistLookup{_,_,_->error("not requested")})
        assertNull(links.resolve("catalog:ARTIST:$mbid",Kind.ARTIST,gate,ticket){true})
        assertEquals(1,calls)
        assertNull(links.resolve("catalog:ARTIST:$mbid",Kind.ARTIST,gate,ticket){true})
        assertEquals(1,calls)
        assertEquals(Key(Kind.ARTIST,id),links.resolve("spotify:artist:$id",Kind.ARTIST,null,null){true})
        assertNull(links.resolve("spotify:artist:$id",Kind.ARTIST,null,null){false})
    }
}
