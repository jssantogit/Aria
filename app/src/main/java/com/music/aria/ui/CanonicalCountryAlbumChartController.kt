package com.music.aria.ui

import com.music.aria.data.catalog.metadata.AppleCountryAlbumChart
import com.music.aria.data.catalog.metadata.AppleCountryAlbumChartRead
import com.music.aria.data.catalog.metadata.AppleCountryAlbumChartRepository
import com.music.aria.data.model.UiState
import kotlinx.coroutines.CoroutineScope

/** Typed album chart adapter; admission remains in its repository. */
internal class CanonicalCountryAlbumChartController(
    scope: CoroutineScope,
    private val repository: AppleCountryAlbumChartRepository = AppleCountryAlbumChartRepository(),
    clock: () -> Long = System::currentTimeMillis,
) {
    private val loader = CountryChartLoader<AppleCountryAlbumChart>(
        scope = scope,
        clock = clock,
        fetchedAtMs = { it.fetchedAtMs },
        fetch = { code ->
            when (val result = repository.read(code)) {
                is AppleCountryAlbumChartRead.Success -> UiState.Success(result.chart)
                is AppleCountryAlbumChartRead.Failure -> unavailableCountryChart(
                    result.reason == AppleCountryAlbumChartRead.Reason.NOT_AUTHORIZED,
                )
            }
        },
    )
    val snapshots = loader.snapshots

    fun load(code: String, force: Boolean = false) = loader.load(code, force)
}
