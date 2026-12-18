package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.listening.SMART_PLAYLIST_ONLINE_SOURCE
import com.music.aria.data.listening.SmartPlaylistRule
import com.music.aria.data.listening.SmartPlaylistRuleField
import com.music.aria.data.listening.SmartPlaylistRuleJoin
import com.music.aria.data.listening.SmartPlaylistRuleOperator
import com.music.aria.data.listening.SmartPlaylistV2Sort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmsSimpleOnlinePlaylistTest {
    private val source = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.SOURCE_KIND,
        SmartPlaylistRuleOperator.EQUAL, textValue = SMART_PLAYLIST_ONLINE_SOURCE)

    @Test fun selectingOnlyTheSourceKeepsExplicitLimitAndDoesNotInsertRule() {
        val sourceOnly = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(source))
        val query = smartPlaylistWizardQuery(sourceOnly, true, SmartPlaylistV2Sort.RATING_DESC, 761, 24)
        assertEquals(SmartPlaylistV2Sort.STABLE_RANDOM, query.sort)
        assertEquals(761, query.limit)
        assertEquals(24, query.randomSeed)
        assertTrue(smartPlaylistWizardConditionEntries(sourceOnly, true).isEmpty())

        val stars = SmartPlaylistRule.Comparison(SmartPlaylistRuleField.EXPLICIT_RATING,
            SmartPlaylistRuleOperator.EQUAL, value = 5.0)
        val choices = sourceOnly.copy(children = listOf(source, stars))
        assertEquals(SmartPlaylistV2Sort.RATING_DESC,
            smartPlaylistWizardQuery(choices, true, SmartPlaylistV2Sort.RATING_DESC, 1000, 24).sort)
        assertEquals(listOf(IndexedValue(1, stars)), smartPlaylistWizardConditionEntries(choices, true))
    }

    @Test fun lateCompletionFromFirstOpenCannotDismissSecondOrInheritEditFlags() {
        val host = PlaylistCreatorHostState()
        host.open(normalId = "old", startOnSongs = true)
        val first = host.request
        host.close(first.generation)
        host.open()
        val second = host.request
        host.close(first.generation)
        assertEquals(second, host.request)
        assertTrue(second.visible)
        assertFalse(second.startOnSongs)
        assertEquals(null, second.normalId)
        assertEquals(null, second.v2Id)
        assertNotEquals(first.generation, second.generation)
        host.close(second.generation)
        assertFalse(host.request.visible)
    }

    @Test fun sampleIsSeededDistinctBoundedAndNeverFillsShortageFromAnotherMarket() {
        val tracks = (1..1100).map { index ->
            AppleMusicWebItem(index.toString(), AppleMusicWebKind.SONG, "br", "Track $index",
                artistName = "Artist", previewUrl = "https://audio-ssl.itunes.apple.com/preview/url.m4a")
        }
        val invalid = listOf(tracks.first().copy(storefront = "us"), tracks.last().copy(title = "Contradicts"))
        val corpus = tracks + tracks.take(8) + invalid
        val rows = randomAmsSmartPlaylistRows("br", corpus, 1000, 82)
        assertEquals(1000, rows.size)
        assertEquals(1000, rows.map { it.reference.externalId }.distinct().size)
        assertTrue(rows.all { it.reference.externalId.startsWith("apple_music_web:br:song:") })
        assertTrue(rows.none { it.reference.externalId == tracks.last().scopedId })
        assertEquals(rows, randomAmsSmartPlaylistRows("br", corpus.reversed(), 1000, 82))
        assertNotEquals(rows, randomAmsSmartPlaylistRows("br", corpus, 1000, 83))
        assertEquals(rows.take(3), randomAmsSmartPlaylistRows("br", corpus, 3, 82))
        assertEquals(1, randomAmsSmartPlaylistRows("br", listOf(tracks.first(), invalid.first()), 1000, 82).size)
    }
}
