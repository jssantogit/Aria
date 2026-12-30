package com.music.aria.ui

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val COUNTRY_COLLECTION_MS = 86_400_000L

internal fun countryWaitMs(first: Long, now: Long): Long {
    if (first <= 0L || now < first) return COUNTRY_COLLECTION_MS
    return (COUNTRY_COLLECTION_MS - (now - first)).coerceAtLeast(0L)
}

internal fun visibleCountryRecipes(
    recipes: List<AriaAuthorialPlaylist>, ready: Boolean,
) = if (ready) recipes else recipes.filterNot { it.recipe == AriaAuthorialRecipe.COUNTRY }

// One observation window for all countries. Store only the time of the first
// successful collection. Neither opening a screen nor a failed read starts it.
internal fun needsFirstCountrySample() = CountryWindow.first == 0L

private object CountryWindow {
    var first by mutableStateOf<Long?>(null)
    @Synchronized fun load(context: Context, observed: Boolean): Long {
        val prefs = context.getSharedPreferences("aria_country_collection", Context.MODE_PRIVATE)
        val saved = prefs.getLong("first_success_ms", 0L)
        if (saved > 0L || !observed) return saved
        val now = System.currentTimeMillis()
        return if (prefs.edit().putLong("first_success_ms", now).commit()) now else 0L
    }
}

@Composable
internal fun rememberCountryRankingsReady(observed: Boolean): Boolean {
    val context = LocalContext.current.applicationContext
    val first = CountryWindow.first
    LaunchedEffect(first, observed) {
        if (first == null || (first == 0L && observed)) {
            val value = withContext(Dispatchers.IO) { CountryWindow.load(context, observed) }
            if (value > 0L || CountryWindow.first == null) CountryWindow.first = value
        }
    }
    var ready by remember(first) { mutableStateOf(false) }
    LaunchedEffect(first) {
        if (first == null || first <= 0L) return@LaunchedEffect
        while (true) {
            val wait = countryWaitMs(first, System.currentTimeMillis())
            if (wait == 0L) { ready = true; break }
            delay(minOf(wait, 60_000L))
        }
    }
    return ready
}
