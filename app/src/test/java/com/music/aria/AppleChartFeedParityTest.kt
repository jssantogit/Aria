package com.music.aria

import com.music.aria.data.catalog.metadata.parseAppleCountryChart
import com.music.aria.data.catalog.metadata.parseAppleCountryAlbumChart
import org.junit.Assert.*
import org.junit.Test

class AppleChartFeedParityTest {
    @Test fun identicalProductNumbersDoNotCrossSongAndAlbumNamespaces() {
        val body = """{"feed":{"results":[
            {"id":"123","kind":"albums","name":"Album","artistName":"Artist",
             "url":"https://music.apple.com/br/album/example/123"},
            {"id":"123","kind":"songs","name":"Song","artistName":"Artist",
             "url":"https://music.apple.com/br/album/example/456?i=123"}
        ]}}"""
        val songs = requireNotNull(parseAppleCountryChart(body, "br", 1))
        val albums = requireNotNull(parseAppleCountryAlbumChart(body, "br", 1))
        assertEquals("itunes:br:track:123", songs.songs.single().songBrowseId)
        assertEquals("itunes:br:album:123", albums.albums.single().albumBrowseId)
        assertEquals(2, songs.songs.single().position)
        assertEquals(1, albums.albums.single().position)
    }
}
