package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleCountryChart
import com.music.aria.data.catalog.metadata.AppleCountryChartRead
import com.music.aria.data.catalog.metadata.AppleCountryChartRepository
import com.music.aria.data.model.UiState
import kotlinx.coroutines.CoroutineScope

/** Typed song chart adapter; admission remains in its repository. */
internal class CanonicalCountryChartController(
    scope: CoroutineScope,
    private val repository: AppleCountryChartRepository = AppleCountryChartRepository(),
    clock: () -> Long = System::currentTimeMillis,
) {
    private val loader = CountryChartLoader<AppleCountryChart>(
        scope = scope,
        clock = clock,
        fetchedAtMs = { it.fetchedAtMs },
        fetch = { code ->
            when (val result = repository.read(code)) {
                is AppleCountryChartRead.Success -> UiState.Success(result.chart)
                is AppleCountryChartRead.Failure -> unavailableCountryChart(
                    result.reason == AppleCountryChartRead.Reason.NOT_AUTHORIZED,
                )
            }
        },
    )
    val snapshots = loader.snapshots

    fun load(code: String, force: Boolean = false) = loader.load(code, force)
}
