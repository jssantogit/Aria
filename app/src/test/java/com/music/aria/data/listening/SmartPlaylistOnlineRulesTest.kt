package com.music.aria.data.listening
import org.junit.Assert.*
import org.junit.Test

class SmartPlaylistOnlineRulesTest {
    private val source = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.SOURCE_KIND,
        SmartPlaylistRuleOperator.EQUAL, textValue = SMART_PLAYLIST_ONLINE_SOURCE)
    private val genre = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.GENRE,
        SmartPlaylistRuleOperator.EQUAL, textValue = "K-pop")
    private val stars = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.EXPLICIT_RATING,
        SmartPlaylistRuleOperator.EQUAL, value = 5.0)
    private fun row(id: String, genre: List<String>, score: Double?, available: Boolean = true) =
        RuleBasedRecordingCandidate(id, score, 0, null, 100000, available,
            ratingEvidenceUnknown = score == null, genres = genre,
            genreEvidenceUnknown = genre.isEmpty(), sourceKinds = setOf(SmartPlaylistSourceKind.ONLINE_CATALOG),
            listeningEvidenceUnknown = true)
    @Test fun filtersBeforeSortingAndLimitAndNeverInventsMissingGenreOrStars() {
        val query = SmartPlaylistV2Query(SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL,
            listOf(source, genre, stars)), limit = 1)
        val rejected = (1..5500).map { row("a$it", listOf("Pop"), 5.0) } +
            listOf(row("ambiguous", listOf("K-pop"), null), row("no-genre", emptyList(), 5.0))
        val result = SmartPlaylistV2RuleEngine().preview(
            rejected + listOf(row("z1", listOf("K-pop"), 5.0), row("z2", listOf("K-pop"), 5.0)), query,
        )
        assertEquals(listOf("z1"), result.map { it.recordingId })
        assertTrue(query.rules.selectsOnlineCatalog())
    }
    @Test fun cannotAddOnlineCatalogThroughNestedNotOrAny() {
        assertThrows(IllegalArgumentException::class.java) { SmartPlaylistV2Query(SmartPlaylistRule.Not(source)) }
        assertThrows(IllegalArgumentException::class.java) {
            SmartPlaylistV2Query(SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ANY, listOf(source, genre)))
        }
    }
    @Test fun unknownListeningHistoryAndUnknownGenreNeverProveNegative() {
        val unknown = row("blank", emptyList(), null)
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(source,
            SmartPlaylistRule.Not(genre), SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.AUDIBLE_COMPLETIONS, SmartPlaylistRuleOperator.EQUAL, value = 0.0)))
        assertTrue(SmartPlaylistV2RuleEngine().preview(listOf(unknown), SmartPlaylistV2Query(rule)).isEmpty())
    }
}
