package com.music.aria

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.CatalogModulePage
import com.music.aria.ui.CatalogModuleReadKind
import com.music.aria.ui.CatalogModuleScope
import org.junit.Assert.*
import org.junit.Test

class CatalogModulePageTest {
    private val releases = CatalogShelfRole.HOME_RELEASES
    private val albums = CatalogShelfRole.HOME_ALBUMS
    private val mb = CatalogModuleScope("home", BuiltInProviderKeys.MUSICBRAINZ, 1)
    private fun shelf(role: CatalogShelfRole, vararg ids: String) = HomeShelf(
        title = "Section", items = ids.map { ShelfItem(it, "", null, null, it) },
        moreBrowseId = "native:destination", moreParams = "native:params", catalogRole = role,
    )

    @Test fun modulesSettleIndependentlyInEitherOrder() {
        val page = CatalogModulePage().withScope(mb)
            .begin(releases, CatalogModuleReadKind.REFRESH)
            .begin(albums, CatalogModuleReadKind.REFRESH)
        val a = page.slots.getValue(releases).pending!!
        val b = page.slots.getValue(albums).pending!!
        val settled = page.succeed(b, shelf(albums, "a"), "albums-next")
        assertSame(page.slots.getValue(releases), settled.slots.getValue(releases))
        assertEquals(b, page.slots.getValue(albums).pending)
        assertNull(settled.slots.getValue(albums).pending)
        val complete = settled.succeed(a, shelf(releases, "r"), null)
        assertSame(settled.slots.getValue(albums), complete.slots.getValue(albums))
        assertEquals("r", complete.slots.getValue(releases).shelf!!.items.single().browseId)
    }

    @Test fun revocationAndRegrantRejectOldResponsesEvenWithSameProvider() {
        val page = CatalogModulePage().withScope(mb).begin(releases, CatalogModuleReadKind.REFRESH)
        val old = page.slots.getValue(releases).pending!!
        val revoked = page.withScope(null)
        assertTrue(revoked.slots.isEmpty())
        assertSame(revoked, revoked.succeed(old, shelf(releases, "old"), null))
        val regranted = revoked.withScope(mb.copy(authorizationRevision = 2))
            .begin(releases, CatalogModuleReadKind.REFRESH)
        assertSame(regranted, regranted.succeed(old, shelf(releases, "old"), null))
        val switched = regranted.withScope(mb.copy(provider = BuiltInProviderKeys.ITUNES))
        assertTrue(switched.slots.isEmpty())
    }

    @Test fun appendPreservesNativeDestinationDeduplicatesAndStopsCursorCycles() {
        val start = CatalogModulePage().withScope(mb).begin(releases, CatalogModuleReadKind.REFRESH)
        val loaded = start.succeed(start.slots.getValue(releases).pending!!, shelf(releases, "a"), "p1")
        val reading = loaded.begin(releases, CatalogModuleReadKind.APPEND)
        val ticket = reading.slots.getValue(releases).pending!!
        assertEquals("p1", ticket.cursor)
        assertSame(reading, reading.begin(releases, CatalogModuleReadKind.APPEND))
        val next = reading.succeed(ticket, shelf(releases, "a", "b").copy(moreBrowseId = "wrong"), "p2")
        val second = next.begin(releases, CatalogModuleReadKind.APPEND)
        val done = second.succeed(second.slots.getValue(releases).pending!!, shelf(releases, "c"), "p1")
        val result = done.slots.getValue(releases)
        val mergedShelf = requireNotNull(result.shelf)
        assertEquals(listOf("a", "b", "c"), mergedShelf.items.map { it.browseId })
        assertEquals("native:destination", mergedShelf.moreBrowseId)
        assertEquals("native:params", mergedShelf.moreParams)
        assertNull(result.nextCursor)
        assertSame(done, done.begin(releases, CatalogModuleReadKind.APPEND))
    }

    @Test fun refreshSupersedesAppendAndFailureKeepsRetryableContent() {
        val start = CatalogModulePage().withScope(mb).begin(releases, CatalogModuleReadKind.REFRESH)
        val loaded = start.succeed(start.slots.getValue(releases).pending!!, shelf(releases, "a"), "p1")
        val paging = loaded.begin(releases, CatalogModuleReadKind.APPEND)
        val append = paging.slots.getValue(releases).pending!!
        val failed = paging.fail(append, "offline")
        assertEquals(loaded.slots.getValue(releases).shelf, failed.slots.getValue(releases).shelf)
        val retry = failed.begin(releases, CatalogModuleReadKind.APPEND)
        assertEquals("p1", retry.slots.getValue(releases).pending!!.cursor)
        val refresh = retry.begin(releases, CatalogModuleReadKind.REFRESH)
        assertSame(refresh, refresh.succeed(retry.slots.getValue(releases).pending!!, shelf(releases, "stale"), null))
        val refreshed = refresh.succeed(refresh.slots.getValue(releases).pending!!, shelf(releases, "fresh"), "p1")
        assertEquals("fresh", refreshed.slots.getValue(releases).shelf!!.items.single().browseId)
        assertTrue(refreshed.slots.getValue(releases).consumedCursors.isEmpty())
    }

    @Test fun wrongRoleAndOldRouteCannotInjectContent() {
        val start = CatalogModulePage().withScope(mb).begin(releases, CatalogModuleReadKind.REFRESH)
        val ticket = start.slots.getValue(releases).pending!!
        val mismatch = start.succeed(ticket, shelf(albums, "wrong"), null)
        assertNull(mismatch.slots.getValue(releases).shelf)
        assertEquals("module_role_mismatch", mismatch.slots.getValue(releases).error)
        val route = start.withScope(mb.copy(pageKey = "explore"))
        assertSame(route, route.succeed(ticket, shelf(releases, "old"), null))
    }
}
