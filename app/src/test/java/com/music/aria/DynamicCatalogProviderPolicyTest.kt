package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import kotlinx.serialization.json.*
import org.junit.Test

class DynamicCatalogProviderPolicyTest {
    private val apple = BuiltInProviderKeys.ITUNES
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val discogs = BuiltInProviderKeys.DISCOGS

    @Test fun complementaryDiscographyDoesNotOwnDynamicDiscovery() {
        val authorized = listOf(apple, discogs, ams, mb)
        assertEquals(listOf(ams, mb), dynamicCatalogEditorialOrder(authorized))
        assertEquals(listOf(apple, discogs, ams, mb), authorized)
        assertEquals(listOf(mb, ams), dynamicCatalogEditorialOrder(listOf(mb, apple, ams)))
    }

    @Test fun retiredSourceDoesNotDelayHomeOrGenreDispatch() {
        val ordered = dynamicCatalogEditorialOrder(listOf(apple, discogs, mb, ams))
        assertFalse(shouldStartAppleHomeEditorial(ordered, false, emptyList(), "Releases"))
        assertTrue(shouldStartMusicBrainzHomeEditorial(ordered, com.music.aria.data.model.UiState.Loading))
        for (tag in listOf("house", "death metal", "neo soul")) {
            assertFalse(shouldDispatchCanonicalGenreSource(tag, apple, ordered, null,
                com.music.aria.data.model.UiState.Loading, emptyMap(), emptyMap()))
            assertTrue(shouldDispatchCanonicalGenreSource(tag, mb, ordered, null,
                com.music.aria.data.model.UiState.Loading, emptyMap(), emptyMap()))
        }
    }

    @Test fun oldAppleLandingCannotBecomeDynamicOwnerAfterRetirement() {
        val old = com.music.aria.data.catalog.metadata.ItunesEditorialRelease(
            appleScopedId = "itunes:br:album:123", appleCollectionId = 123, storefront = "br",
            title = "Album", artistName = "Artist", artistId = 99, releaseDate = "2020-01-01",
            genre = "House", format = com.music.aria.data.catalog.metadata.ItunesEditorialReleaseFormat.ALBUM,
            artworkUrl = null, trackCount = 1, tracks = emptyList(),
            musicBrainzReleaseGroupId = null, musicBrainzArtistId = null, musicBrainzRecordingIds = emptyMap(),
        )
        val oldState = com.music.aria.data.model.UiState.Success(listOf(old))
        val order = dynamicCatalogEditorialOrder(listOf(apple, mb))
        val home = projectCanonicalHomeEditorial(emptyList(), oldState, order,
            false, "Releases", "Discovery", "2026-12-10")
        assertNull(home.admittedProvider)
        val genre = projectCanonicalGenreDisplay("house", emptyList(), "Playlists",
            mapOf("house" to oldState), com.music.aria.data.model.UiState.Success(emptyList()),
            order, "Releases", todayIsoDate = "2026-12-10")
        assertNull(genre.editorialProvider)
    }

    @Test fun filteringNeverGrantsNewProviderConsent() {
        assertTrue(dynamicCatalogEditorialOrder(listOf(apple, discogs)).isEmpty())
        assertTrue(dynamicCatalogEditorialOrder(emptyList()).isEmpty())
        assertEquals(listOf(mb), dynamicCatalogEditorialOrder(listOf(apple, mb, mb)))
        assertEquals(listOf(ams), dynamicCatalogEditorialOrder(listOf(ams, apple)))
    }
    @Test fun signedIsrcRequiresExactSubjectAndGlobalUniqueness(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        fun row(unique:Int,recording:String=id,inner:String="USABC2612345")=kotlinx.serialization.json.buildJsonObject{
            put("identity",kotlinx.serialization.json.buildJsonObject{
                put("namespace","musicbrainz_recording_isrc_assertion");put("recording_id",recording);put("isrc",inner)
            })
            put("isrc","USABC2612345");put("globally_unique_in_snapshot",unique);put("evidence","source_isrc_assertion_not_provider_availability")
        }
        assertEquals("USABC2612345",ariaSignedUniqueIsrc(row(1),id))
        assertNull(ariaSignedUniqueIsrc(row(0),id))
        assertNull(ariaSignedUniqueIsrc(row(1,"wrong"),id))
        assertNull(ariaSignedUniqueIsrc(row(1,inner="USABC2612346"),id))
        assertEquals("00036000291452",ariaSignedGtin("036000291452"))
        assertEquals("00036000291452",ariaSignedGtin("00036000291452"))
        assertNull(ariaSignedGtin("036000291453"))
    }
    @Test fun signedRecordingAliasesCannotOverrideIsrcCreditOrDuration(){
        val proof=AmsMbArtworkEvidence("Get Up","NewJeans",setOf("USABC2612345"),90_000L,emptySet(),emptySet(),
            titleAliases=setOf("Alternate"),signedStrong=true)
        fun song(id:String,title:String,artist:String="NewJeans",isrc:String="USABC2612345",duration:Long?=90_000L)=
            com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem(id,com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.SONG,"br",title,
                artistName=artist,isrc=isrc,durationMillis=duration)
        val valid=song("1","NewJeans NewJeans Get Up")
        val alias=song("2","Alternate")
        val rows=listOf(valid,alias,song("3","Get Up (Live)"),song("4","Get Up",isrc="USABC2612346"),
            song("5","Get Up",artist="Unrelated"),song("6","Get Up",duration=120_000),song("7","Get Up",duration=null))
        assertEquals(setOf("1","2"),amsIdentityArtworkRows(proof,rows,com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.SONG).map{it.id}.toSet())
    }

    @Test fun compactHintOnlyNominatesExactSubjectAndCredit(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val other="49204a7a-ed85-407a-828f-6fd46f1d8127"
        val row=com.music.aria.data.model.ShelfItem("Song","Artist",null,null,"catalog:RECORDING:$id",
            recordingDurationMs=90_000L,catalogArtworkIdentityHint=com.music.aria.data.model.CatalogArtworkIdentityHint("musicbrainz_recording",id,isrcs=listOf("USABC2612345")))
        val proof=readAriaEmbeddedArtworkEvidence(row)!!
        assertEquals(setOf("USABC2612345"),proof.isrcs)
        assertEquals(90_000L,proof.durationMs)
        assertNull(readAriaEmbeddedArtworkEvidence(row.copy(browseId="catalog:RECORDING:$other")))
        val edition=com.music.aria.data.model.CatalogArtworkEditionHint(other,"00036000291452","Edition","Other Artist")
        val album=row.copy(title="Album",browseId="catalog:RELEASE_GROUP:$id",catalogArtworkIdentityHint=
            com.music.aria.data.model.CatalogArtworkIdentityHint("musicbrainz_release_group",id,editions=listOf(edition)))
        assertNull(readAriaEmbeddedArtworkEvidence(album))
        val good=album.copy(catalogArtworkIdentityHint=album.catalogArtworkIdentityHint!!.copy(editions=listOf(edition.copy(credit="Artist"))))
        assertEquals(setOf("00036000291452"),readAriaEmbeddedArtworkEvidence(good)!!.barcodes)
        val exact=good.copy(browseId="catalog:RELEASE:$id",catalogArtworkIdentityHint=good.catalogArtworkIdentityHint!!.copy(namespace="musicbrainz_release"))
        assertNull(readAriaEmbeddedArtworkEvidence(exact))
    }
}
