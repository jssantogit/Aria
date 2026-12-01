package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class InterpretedGenreTaxonomyTest {
    private val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val discogs = BuiltInProviderKeys.DISCOGS
    private val apple = NativeGenreObservation(
        NativeGenreKey(ams, "br", "10", NativeGenreKind.GENRE),
        "Soul Jazz", NativeGenreEvidence.NATIVE_TAXONOMY,
    )
    private val brainz = apple.copy(
        key = NativeGenreKey(mb, null, "mbid", NativeGenreKind.GENRE),
        title = "soul jazz",
    )

    @Test fun exactLabelIsOnlyCandidateAndOrderFollowsAuthority() {
        val result = interpretNativeGenres(listOf(apple, brainz), listOf(mb, ams))
        assertEquals(2, result.observations.size)
        assertEquals(listOf(brainz.key, apple.key),
            result.equivalenceCandidates.single().members.map { it.key })
        assertEquals("soul jazz", result.equivalenceCandidates.single().label)
        assertTrue(result.childrenByParent.isEmpty())
    }

    @Test fun revocationRemovesEvidenceAndCandidate() {
        val result = interpretNativeGenres(listOf(apple, brainz), listOf(mb))
        assertEquals(listOf(brainz), result.observations)
        assertTrue(result.equivalenceCandidates.isEmpty())
    }

    @Test fun collisionsAndDifferentKindsOrMarketsAreNotSuggested() {
        val otherApple = apple.copy(key = apple.key.copy(nativeId = "11"))
        val style = brainz.copy(key = NativeGenreKey(discogs, null, "soul jazz", NativeGenreKind.STYLE))
        val foreign = brainz.copy(key = brainz.key.copy(storefront = "us"))
        val providers = listOf(ams, mb, discogs)
        assertTrue(interpretNativeGenres(listOf(apple, otherApple, brainz), providers)
            .equivalenceCandidates.isEmpty())
        assertTrue(interpretNativeGenres(listOf(apple, style), providers)
            .equivalenceCandidates.isEmpty())
        assertTrue(interpretNativeGenres(listOf(apple, foreign), providers)
            .equivalenceCandidates.isEmpty())
    }

    @Test fun explicitParentOnlyAndNoLexicalInference() {
        val jazz = apple.copy(key = apple.key.copy(nativeId = "20"), title = "Jazz")
        val child = apple.copy(parent = jazz.key)
        val other = apple.copy(key = apple.key.copy(nativeId = "30"), title = "Free Jazz")
        val result = interpretNativeGenres(listOf(jazz, child, other, brainz), listOf(ams, mb))
        assertEquals(listOf(child.key), result.childrenByParent[jazz.key])
        assertTrue(interpretNativeGenres(listOf(child, other), listOf(ams))
            .childrenByParent.isEmpty())
        assertTrue(interpretNativeGenres(listOf(jazz.copy(parent = child.key), child), listOf(ams))
            .childrenByParent.isEmpty())
    }
}
