package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebGenre
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class DynamicGenreTaxonomyTest {
    @Test fun flatMusicBrainzDirectoryDoesNotPromoteUnknownStylesToMainGenres() {
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        fun row(index: Int, name: String) = NativeGenreObservation(
            NativeGenreKey(mb, null, "12345678-1234-1234-1234-" + index.toString().padStart(12, '0'),
                NativeGenreKind.UNSPECIFIED), name, NativeGenreEvidence.NATIVE_TAXONOMY,
        )
        val observations = listOf(row(1, "country"), row(2, "country pop"), row(3, "cantu a tenore"))
        val categories = com.music.aria.ui.projectNativeGenreRelations(
            com.music.aria.ui.observedMusicBrainzExploreGenres(listOf(mb), observations),
            interpretNativeGenres(observations, listOf(mb)),
        )
        val country = com.music.aria.ui.canonicalExploreGenres.single { it.tag == "country" }
        assertEquals(listOf("cantu a tenore"), categories.map { it.title })
        val root = com.music.aria.ui.canonicalExploreGenreShelf("Genres", discovered = categories)
        assertEquals(1, root.items.count { it.title == "Country" })
        assertFalse(root.items.any { it.title == "Country Pop" || it.title == "cantu a tenore" })
        assertTrue(com.music.aria.ui.canonicalExploreGenreRelationsShelf(country, categories)!!.items
            .any { it.title == "Country Pop" })
        assertTrue(com.music.aria.ui.canonicalExploreGenreSearchHits("cantu a tenore", discovered = categories)
            .any { it.title == "cantu a tenore" })
    }

    @Test fun amsGenericMusicRootIsNotAnExploreGenre() {
        val rows = listOf(
            AppleMusicWebGenre("34", "br", "Música"),
            AppleMusicWebGenre("35", "br", "Music"),
            AppleMusicWebGenre("36", "br", "Música Latina"),
            AppleMusicWebGenre("37", "br", "Música do mundo"),
        )
        assertEquals(setOf("36", "37"), observedAmsGenres(rows, "br").map { it.key.nativeId }.toSet())
    }

    @Test fun nativeIdsNotStaticLabelsOwnAmsCategories() {
        val rows = listOf(AppleMusicWebGenre("1","br","Soul Jazz"),
            AppleMusicWebGenre("2","br","Bossa Nova"),
            AppleMusicWebGenre("3","us","Foreign"),
            AppleMusicWebGenre("4","br","Ambiguous"),
            AppleMusicWebGenre("4","br","Conflicting"))
        val genres = observedAmsGenres(rows,"br")
        assertEquals(setOf("1","2"),genres.map { it.key.nativeId }.toSet())
        assertTrue(genres.all { it.parent == null })
        assertTrue(dynamicNativeGenres(genres,emptySet()).isEmpty())
    }

    @Test fun amsNativeDirectoryExtendsExploreWithoutInventingCrosswalks() {
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val genres = com.music.aria.ui.observedAmsExploreGenres(listOf(provider),
            listOf(AppleMusicWebGenre("1","br","Jazz"),AppleMusicWebGenre("2","br","Soul Jazz")))
        assertEquals(listOf("ams-native:2"),genres.map { it.tag })
        assertEquals(provider,nativeGenreRouteProvider(genres.single().tag))
        assertTrue(com.music.aria.ui.observedAmsExploreGenres(emptyList(),
            listOf(AppleMusicWebGenre("2","br","Soul Jazz"))).isEmpty())
        val item = com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem(
            "10",com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ALBUM,"br","Album",
            artistName="Artist",genreNames=listOf("Soul Jazz"))
        val shelf = requireNotNull(com.music.aria.ui.projectNativeAmsGenreShelf("Soul Jazz","br",item.kind,
            listOf(item,item.copy(id="11",genreNames=listOf("Jazz")),item.copy(id="12",storefront="us"))))
        assertEquals(listOf(item.scopedId),shelf.items.map { it.browseId })
    }

    @Test fun discogsNativeStyleRetainsItsTypeAndExactPredicate() {
        val row = com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate(
            1,2,"Album","Artist",1990,listOf("Album"),
            nativeGenres=listOf("Jazz"),nativeStyles=listOf("Soul-Jazz","Free Jazz"))
        val observed = observedDiscogsGenres(listOf(row))
        assertEquals(3,observed.size)
        assertTrue(observed.all { it.parent == null })
        val home = com.music.aria.ui.initialDiscogsHomePageSnapshot(listOf(row),1)
        val genres = com.music.aria.ui.observedDiscogsExploreGenres(listOf(BuiltInProviderKeys.DISCOGS),
            home,com.music.aria.ui.DiscogsGenrePageSnapshot())
        val free = genres.single { it.title == "Free Jazz" }
        assertEquals(BuiltInProviderKeys.DISCOGS,nativeGenreRouteProvider(free.tag))
        val query = requireNotNull(observedDiscogsGenreQuery(free.tag,observed))
        assertTrue(query.isStyle)
        assertEquals("Free Jazz",query.sourceName)
        assertNull(observedDiscogsGenreQuery("discogs-native:genre:free jazz",observed))
        assertTrue(com.music.aria.ui.observedDiscogsExploreGenres(emptyList(),home,
            com.music.aria.ui.DiscogsGenrePageSnapshot()).isEmpty())
    }

    @Test fun discogsOfficialPunctuationSurvivesObservationAndExactRouting() {
        val row = com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate(
            1, 2, "Album", "Artist", 1990, listOf("Album"),
            nativeGenres = listOf("Funk / Soul", "Folk, World, & Country", "bad/path"),
        )
        val observed = observedDiscogsGenres(listOf(row))
        assertEquals(setOf("Funk / Soul", "Folk, World, & Country"), observed.map { it.title }.toSet())
        for (genre in observed) {
            val tag = discogsNativeGenreTag(genre)
            assertEquals(BuiltInProviderKeys.DISCOGS, nativeGenreRouteProvider(tag))
            assertEquals(genre.title, observedDiscogsGenreQuery(tag, observed)?.sourceName)
        }
        assertNull(discogsNativeLabelKey("../Rock"))
        assertNull(discogsNativeLabelKey("Rock / .."))
        assertNull(discogsNativeLabelKey("https://example.com"))
        assertFalse(com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialQuery("bad/path", false).isValid())
        assertTrue(com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialQuery("Soul", true, "Funk / Soul").isValid())
    }

    @Test fun musicBrainzDirectoryUsesNativeIdsAndRawCursor() {
        val id="12345678-1234-1234-1234-123456789abc"
        val raw="""{"genre-count":3,"genre-offset":0,"genres":[{"id":"$id","name":"Soul Jazz"},{"id":"invalid","name":"favorite"}]}"""
        val page=requireNotNull(parseMusicBrainzGenreDirectory(raw,0,2))
        assertEquals(2,page.nextOffset)
        assertEquals(id,page.items.single().key.nativeId)
        assertEquals(NativeGenreKind.UNSPECIFIED,page.items.single().key.kind)
        assertEquals(BuiltInProviderKeys.MUSICBRAINZ,nativeGenreRouteProvider(musicBrainzNativeGenreTag(page.items.single())))
        assertNull(parseMusicBrainzGenreDirectory(raw,1,2))
        assertEquals("soul jazz",musicBrainzNativeQueryLabel("Soul Jazz"))
        assertNull(musicBrainzNativeQueryLabel("jazz\" OR *"))
    }

    @Test fun onlyExplicitSameScopeAcyclicRelationshipsSurvive() {
        val root = NativeGenreKey(BuiltInProviderKeys.DISCOGS,null,"Jazz",NativeGenreKind.GENRE)
        val style = root.copy(nativeId="Soul Jazz",kind=NativeGenreKind.STYLE)
        val a = NativeGenreObservation(root,"Jazz",NativeGenreEvidence.NATIVE_TAXONOMY)
        val b = NativeGenreObservation(style,"Soul Jazz",NativeGenreEvidence.NATIVE_TAXONOMY,root)
        val allowed = setOf(BuiltInProviderKeys.DISCOGS)
        assertEquals(root,dynamicNativeGenres(listOf(a,b),allowed).single { it.key == style }.parent)
        assertNull(dynamicNativeGenres(listOf(b),allowed).single().parent)
        assertTrue(dynamicNativeGenres(listOf(a.copy(parent=style),b),allowed).all { it.parent == null })
    }

    @Test fun identicalLabelsAcrossProvidersAreNotIdentityProof() {
        val first = observedAmsGenres(listOf(AppleMusicWebGenre("1","br","Jazz")),"br").single()
        val second = first.copy(key = NativeGenreKey(BuiltInProviderKeys.ITUNES,"br","jazz",NativeGenreKind.UNSPECIFIED))
        assertEquals(2,dynamicNativeGenres(listOf(first,second),
            setOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.ITUNES)).size)
        assertNull(nativeGenreLabelKey("https://example.com"))
        assertEquals("bossa nova",nativeGenreLabelKey(" Bossa   Nova "))
    }
}
