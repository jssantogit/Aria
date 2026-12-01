package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class DynamicGenreRelationsProjectionTest {
    private val provider = BuiltInProviderKeys.DISCOGS
    private val parent = NativeGenreObservation(
        NativeGenreKey(provider, null, "experimental", NativeGenreKind.GENRE),
        "Experimental", NativeGenreEvidence.NATIVE_TAXONOMY,
    )
    private val child = NativeGenreObservation(
        NativeGenreKey(provider, null, "noise", NativeGenreKind.STYLE),
        "Noise", NativeGenreEvidence.NATIVE_TAXONOMY, parent.key,
    )
    private val root = CanonicalExploreGenre(discogsNativeGenreTag(parent), parent.title)
    private val leaf = CanonicalExploreGenre(discogsNativeGenreTag(child), child.title)

    @Test fun verifiedChildrenLeaveRootGridButRemainNavigableAndSearchable() {
        val discovered = projectNativeGenreRelations(listOf(root, leaf),
            interpretNativeGenres(listOf(parent, child), listOf(provider)))
        assertEquals(root.tag, discovered.last().parentTag)
        val grid = canonicalExploreGenreShelf("Gêneros", discovered = discovered)
        assertTrue(grid.items.any { it.browseId == canonicalGenreBrowseId(root) })
        assertFalse(grid.items.any { it.browseId == canonicalGenreBrowseId(leaf) })
        assertEquals(canonicalGenreBrowseId(leaf),
            canonicalExploreGenreRelationsShelf(root, discovered)?.items?.single()?.browseId)
        assertEquals(leaf.tag,
            canonicalExploreGenreForBrowseId(canonicalGenreBrowseId(leaf), discovered)?.tag)
        assertTrue(canonicalExploreGenreSearchHits("Noise", discovered = discovered)
            .any { it.browseId == canonicalGenreBrowseId(leaf) })
    }

    @Test fun missingParentKeepsChildVisibleAndStaleRouteLosesRelations() {
        val taxonomy = interpretNativeGenres(listOf(parent, child), listOf(provider))
        val discovered = projectNativeGenreRelations(listOf(leaf), taxonomy)
        assertNull(discovered.single().parentTag)
        assertTrue(canonicalExploreGenreShelf("Gêneros", discovered = discovered).items
            .any { it.browseId == canonicalGenreBrowseId(leaf) })
        assertNull(canonicalExploreGenreRelationsShelf(root, emptyList()))
    }

    @Test fun sameLabelDoesNotCollapseProviderRoutes() {
        val mb = child.copy(key = NativeGenreKey(BuiltInProviderKeys.MUSICBRAINZ, null,
            "12345678-1234-1234-1234-123456789abc", NativeGenreKind.STYLE), parent = null)
        val other = CanonicalExploreGenre(musicBrainzNativeGenreTag(mb), mb.title)
        val taxonomy = interpretNativeGenres(listOf(parent, child, mb),
            listOf(provider, BuiltInProviderKeys.MUSICBRAINZ))
        val projected = projectNativeGenreRelations(listOf(root, leaf, other), taxonomy)
        assertEquals(3, projected.size)
        assertNull(projected.single { it.tag == other.tag }.parentTag)
    }
}
