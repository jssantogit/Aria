package com.music.aria.data.listening

import com.music.aria.data.stats.PortableSmartPlaylist
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SmartPlaylistNewLimitTest {
    private val rule = SmartPlaylistRule.Comparison(
        SmartPlaylistRuleField.EXPLICIT_RATING, SmartPlaylistRuleOperator.EQUAL, value = 5.0,
    )

    @Test fun limitForNewDraftAndRuleOnlyTemplatesIs1000RegardlessOfSource() {
        assertEquals(1_000, NEW_SMART_PLAYLIST_LIMIT)
        for (source in listOf(null, "local", "opensubsonic", SMART_PLAYLIST_ONLINE_SOURCE)) {
            val scoped = source?.let {
                SmartPlaylistRule.Group(
                    SmartPlaylistRuleJoin.ALL,
                    listOf(rule, SmartPlaylistRule.Comparison(
                        SmartPlaylistRuleField.SOURCE_KIND, SmartPlaylistRuleOperator.EQUAL, textValue = it,
                    )),
                )
            } ?: rule
            val created = SavedSmartPlaylistV2Filter("source", "Example", scoped).toPlaylistCopy("copy")
            assertEquals(1_000, created.query.limit)
            assertEquals(scoped, created.query.rules)
        }
    }

    @Test fun oldBackupWithOmittedLimitStillDecodesAs100() {
        val old = """{"id":"playlist","name":"Old","query":{"rules":{"type":"comparison",
            "field":"EXPLICIT_RATING","operator":"EQUAL","value":5.0}}}"""
        assertEquals(100, Json.decodeFromString<PortableSmartPlaylist>(old).query.limit)
    }

    @Test fun existingExplicitLimitsRoundTripWithoutClampingToNewDefault() {
        for (limit in listOf(23, 100, 1_000, 4_000, 10_000)) {
            val value = PortableSmartPlaylist("id", "Example", SmartPlaylistV2Query(rule, limit = limit))
            assertEquals(limit, Json.decodeFromString<PortableSmartPlaylist>(Json.encodeToString(value)).query.limit)
        }
        assertThrows(IllegalArgumentException::class.java) { SmartPlaylistV2Query(rule, limit = 10_001) }
    }
}
