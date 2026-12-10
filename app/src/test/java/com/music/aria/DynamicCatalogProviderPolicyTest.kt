package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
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

    @Test fun filteringNeverGrantsNewProviderConsent() {
        assertTrue(dynamicCatalogEditorialOrder(listOf(apple, discogs)).isEmpty())
        assertTrue(dynamicCatalogEditorialOrder(emptyList()).isEmpty())
        assertEquals(listOf(mb), dynamicCatalogEditorialOrder(listOf(apple, mb, mb)))
        assertEquals(listOf(ams), dynamicCatalogEditorialOrder(listOf(ams, apple)))
    }
}
