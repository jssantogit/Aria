package com.music.aria.ui

import com.music.aria.data.model.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CountryChartLoaderTest {
    @Test fun freshnessFailureBackoffAndForcedRefreshShareOnePolicy() = runBlocking {
        var now = 1_000L
        var calls = 0
        var fail = false
        val loader = CountryChartLoader<Long>(
            scope = this, clock = { now }, fetchedAtMs = { it },
            fetch = {
                calls++
                if (fail) unavailableCountryChart(true) else UiState.Success(now)
            },
            dispatcher = Dispatchers.Unconfined,
        )
        loader.load("invalid")
        assertEquals(0, calls)
        loader.load("br")
        loader.load("br")
        assertEquals(1, calls)
        fail = true
        now += 2L * 60 * 60 * 1_000
        loader.load("br")
        assertTrue(loader.snapshots.value["br"] is UiState.Error)
        loader.load("br")
        assertEquals(2, calls)
        fail = false
        loader.load("br", force = true)
        assertEquals(3, calls)
        assertEquals(now, (loader.snapshots.value["br"] as UiState.Success).data)
    }

    @Test fun inFlightCountryCannotBeFetchedTwiceEvenWhenForced() = runBlocking {
        var calls = 0
        val gate = CompletableDeferred<Long>()
        val loader = CountryChartLoader<Long>(
            scope = this, clock = { 1L }, fetchedAtMs = { it },
            fetch = { calls++; UiState.Success(gate.await()) },
            dispatcher = Dispatchers.Unconfined,
        )
        loader.load("br")
        loader.load("br", force = true)
        assertEquals(1, calls)
        gate.complete(1L)
        Unit
    }
}
