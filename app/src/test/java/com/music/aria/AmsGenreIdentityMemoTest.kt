package com.music.aria.ui

import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class AmsGenreIdentityMemoTest {
    private fun card(id: Int) = ShelfItem("Song $id", "Artist", null, null,
        "apple_music_web:br:song:$id",
        appleStoreUrl = "https://music.apple.com/br/album/album/100?i=$id")
    private fun proof(card: ShelfItem) = NativeGenreRecordingEvidence(
        BuiltInProviderKeys.APPLE_MUSIC_WEB, requireNotNull(card.browseId),
        "11111111-1111-4111-8111-111111111111", card.title, card.subtitle,
        "apple_music_web:br:album:100",
    )

    @Test fun repeatedNavigationCannotResetBudget() {
        var now = 0L
        val memo = AmsGenreIdentityMemo { now }
        val cards = (1..10).map(::card)
        repeat(4) { assertEquals(cards[it], memo.reserve("jazz", cards, emptySet())) }
        assertNull(memo.reserve("jazz", cards, emptySet()))
        assertEquals(cards[4], memo.reserve("pop", cards, emptySet()))
        now += 6L * 60 * 60 * 1000
        assertEquals(cards[0], memo.reserve("jazz", cards, emptySet()))
    }

    @Test fun proofRequiresCurrentCreditsUrlAndGrant() {
        var granted = true
        val memo = AmsGenreIdentityMemo { 1L }
        val card = card(1)
        memo.record(card, proof(card)) { granted }
        assertEquals(listOf(proof(card)), memo.current(listOf(card)))
        assertTrue(memo.current(listOf(card.copy(subtitle = "Other"))).isEmpty())
        assertTrue(memo.current(listOf(card.copy(appleStoreUrl = null))).isEmpty())
        granted = false
        assertTrue(memo.current(listOf(card)).isEmpty())
    }
}
