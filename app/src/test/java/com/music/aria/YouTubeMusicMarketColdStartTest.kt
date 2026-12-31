package com.music.aria

import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicMarket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeMusicMarketColdStartTest {
    @Test fun defaultMarketInitializesAndValidatesWithoutCompanionCycle() {
        val default = YouTubeMusicMarket.BRAZIL
        assertEquals("br", default.storefront)
        assertEquals("pt-BR", default.normalizedLanguage)
        assertEquals("us", YouTubeMusicMarket("us", "en-US").storefront)
        assertTrue(runCatching { YouTubeMusicMarket("BRA", "pt-BR") }.isFailure)
        assertTrue(runCatching { YouTubeMusicMarket("BR", "bad tag") }.isFailure)
    }
}
