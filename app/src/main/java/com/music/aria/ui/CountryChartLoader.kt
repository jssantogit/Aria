package com.music.aria.ui

import com.music.aria.data.catalog.metadata.knownAppleChartTerritory
import com.music.aria.data.model.UiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun unavailableCountryChart(unauthorized: Boolean = false) = UiState.Error(
    if (unauthorized) "Ative os rankings da Apple Music em Provedores."
    else "Não foi possível carregar este ranking.",
)

/** Single navigation-driven cache, retry and single-flight policy for storefront charts.
 * Each typed controller owns its repository and separate snapshots; no provider
 * identity or permission is inferred here.
 */
internal class CountryChartLoader<T>(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val fetchedAtMs: (T) -> Long,
    private val fetch: suspend (String) -> UiState<T>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutableSnapshots = MutableStateFlow<Map<String, UiState<T>>>(emptyMap())
    val snapshots = mutableSnapshots.asStateFlow()
    private val lock = Any()
    private val inFlight = mutableMapOf<String, Job>()
    private val retryAfterMs = mutableMapOf<String, Long>()

    fun load(code: String, force: Boolean = false) {
        if (knownAppleChartTerritory(code) == null) return
        synchronized(lock) {
            val now = clock()
            val cached = (mutableSnapshots.value[code] as? UiState.Success)?.data
            if (!force && cached != null) {
                val stamp = fetchedAtMs(cached)
                if (now >= stamp && now - stamp < 2L * 60 * 60 * 1_000L) return
            }
            if (!force && (retryAfterMs[code] ?: 0L) > now) return
            if (code in inFlight) return
            // Register before starting: callers and IO completion share the same lock.
            val job = scope.launch(dispatcher, start = CoroutineStart.LAZY) {
                val updated = try {
                    fetch(code)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    unavailableCountryChart()
                }
                synchronized(lock) {
                    // Never retain old content after denial or unavailable results.
                    mutableSnapshots.update { it + (code to updated) }
                    retryAfterMs[code] = if (updated is UiState.Error)
                        clock() + 15L * 60_000L else 0L
                }
            }
            inFlight[code] = job
            mutableSnapshots.update { it + (code to UiState.Loading) }
            job.invokeOnCompletion {
                synchronized(lock) {
                    if (inFlight[code] === job) inFlight.remove(code)
                }
            }
            job.start()
        }
    }
}
