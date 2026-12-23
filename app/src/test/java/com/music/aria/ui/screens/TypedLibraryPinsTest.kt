package com.music.aria.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class TypedLibraryPinsTest {
    private data class Pin(val namespace: String, val id: String, val title: String)
    private fun toggle(current: List<Pin>, target: Pin) =
        toggleTypedLibraryPin(current, target, { it.namespace to it.id }, { it.title.isNotBlank() })

    @Test fun identityIsTypedAndTitleDoesNotChangeMembership() {
        val local = Pin("local", "same-id", "Local")
        val catalog = Pin("catalog", "same-id", "Catalog")
        assertEquals(listOf(local, catalog), toggle(listOf(local), catalog))
        assertEquals(listOf(catalog), toggle(listOf(local, catalog), local.copy(title = "Renamed")))
    }

    @Test fun invalidTargetAndCapacityPreserveExistingOrder() {
        val full = (1..MAX_TYPED_LIBRARY_PINS).map { Pin("local", "$it", "Title") }
        assertEquals(full, toggle(full, Pin("local", "invalid", "")))
        assertEquals(full, toggle(full, Pin("local", "new", "New")))
        assertEquals(full.drop(1), toggle(full, full.first()))
    }
}
