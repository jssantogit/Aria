package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class LastFmCommunityGenreEvidenceTest {
    @Test fun parsesUsageCountsWithoutInterpretingThemAsListens() {
        val raw = """{"toptags":{"tag":[{"name":"Soul Jazz","count":"100"},{"name":"Jazz","count":200},{"name":"jazz","count":200},{"name":"invalid","count":-5}]}}"""
        val rows = requireNotNull(parseLastFmCommunityGenreEvidence(raw))
        assertEquals(listOf("jazz", "soul jazz"), rows.map { it.label })
        assertEquals(listOf(200L, 100L), rows.map { it.usageCount })
    }

    @Test fun apiErrorAndAmbiguousCountsAreNotEvidence() {
        assertNull(parseLastFmCommunityGenreEvidence("""{"error":29,"message":"limit"}"""))
        assertNull(parseLastFmCommunityGenreEvidence("""{"toptags":{}}"""))
        val rows = requireNotNull(parseLastFmCommunityGenreEvidence(
            """{"toptags":{"tag":[{"name":"Jazz","count":100},{"name":"jazz","count":200}]}}"""))
        assertTrue(rows.isEmpty())
    }

    @Test fun communityTagsOnlyEnrichExistingNativeIdentities() {
        val jazz = NativeGenreObservation(
            NativeGenreKey(BuiltInProviderKeys.DISCOGS, null, "jazz", NativeGenreKind.GENRE),
            "Jazz", NativeGenreEvidence.NATIVE_TAXONOMY,
        )
        val hints = lastFmCommunityHintsForNativeGenres(listOf(jazz), listOf(
            LastFmCommunityGenreEvidence("jazz", 100),
            LastFmCommunityGenreEvidence("favorites", 2000),
        ))
        assertEquals(mapOf(jazz.key to 100L), hints)
        assertNull(jazz.parent)
        assertTrue(lastFmCommunityHintsForNativeGenres(emptyList(),
            listOf(LastFmCommunityGenreEvidence("jazz", 100))).isEmpty())
    }
}
