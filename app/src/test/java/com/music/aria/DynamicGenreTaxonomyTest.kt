package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebGenre
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class DynamicGenreTaxonomyTest {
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
