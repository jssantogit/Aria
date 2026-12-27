package com.music.aria.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.spotify.Key
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.settings.AppSettings
import com.music.aria.ui.components.appleSettingsSwitchColors
import kotlinx.coroutines.flow.MutableStateFlow

private object SpotifyPreferences {
    val state = MutableStateFlow(SpotifyOptions(false,emptySet()))
    private var initialized = false
    private fun prefs(context: Context) = context.getSharedPreferences("spotify_catalog", Context.MODE_PRIVATE)
    @Synchronized fun init(context: Context) {
        if (initialized) return
        val saved = prefs(context)
        state.value = SpotifyOptions(saved.getBoolean("active",false),
            saved.getStringSet("disabled",emptySet()).orEmpty().toSet())
        initialized = true
    }
    fun change(context: Context, slot: SpotifySlot?, enabled: Boolean) {
        val old = state.value
        val next = when {
            slot == null -> SpotifyOptions(enabled,old.disabled)
            enabled -> SpotifyOptions(old.active, old.disabled - slot.name)
            else -> SpotifyOptions(old.active, old.disabled + slot.name)
        }
        state.value = next
        prefs(context).edit().putBoolean("active",next.active).putStringSet("disabled",next.disabled).apply()
    }
}

internal fun SpotifyOptions.current(session: String) = active && this === SpotifyPreferences.state.value &&
    AppSettings.spotifySpdcToken.value == session

@Composable internal fun spotifyOptions(): SpotifyOptions {
    SpotifyPreferences.init(LocalContext.current)
    return SpotifyPreferences.state.collectAsState().value
}

@Composable internal fun SpotifyControls() {
    val context = LocalContext.current
    val options = spotifyOptions()
    val session by AppSettings.spotifySpdcToken.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        @Composable fun toggle(slot: SpotifySlot?) {
            Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                Text(slot?.label ?: "Spotify no catálogo",Modifier.weight(1f),style = MaterialTheme.typography.titleMedium)
                Switch(checked = slot?.let { options.allows(it) } ?: options.active,
                    onCheckedChange = { SpotifyPreferences.change(context,slot,it) },
                    colors = appleSettingsSwitchColors())
            }
        }
        toggle(null)
        Text("Com a conta conectada, o Spotify recebe buscas confirmadas e dados das páginas e faixas usadas nas sugestões. A biblioteca é independente.",
            style = MaterialTheme.typography.bodySmall)
        if (options.active) {
            if (session.isBlank()) Text("Sem login, explore paradas e links públicos.",style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Recolher opções" else "Escolher onde mostrar")
            }
            if (expanded) SpotifySlot.entries.forEach { toggle(it) }
        }
    }
}

@Composable internal fun spotifySupplement(): CatalogSupplement? {
    if (!spotifyOptions().active) return null
    return { area,title,credit,duration -> SpotifyRows(area,title,credit,duration) }
}

@Composable private fun SpotifyWindow(query: Query?, close: () -> Unit) {
    val session by AppSettings.spotifySpdcToken.collectAsState()
    Dialog(onDismissRequest = close,properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            SpotifyDiscoveryScreen(PaddingValues(0.dp),session.isBlank(),query,close)
        }
    }
}

@Composable internal fun SpotifyTrackAction(title: String, artist: String, row: @Composable (() -> Unit) -> Unit) {
    val options = spotifyOptions()
    val session by AppSettings.spotifySpdcToken.collectAsState()
    if (!options.allows(SpotifySlot.TRACK) || session.isBlank() || title.isBlank()) return
    var open by remember(title,artist,session,options) { mutableStateOf(false) }
    row { open = true }
    if (open) SpotifyWindow(Query(Operation.SEARCH,spotifyTerm(title,artist))) { open = false }
}

@Composable internal fun SpotifyRows(area: CatalogArea, title: String, credit: String, duration: Long) {
    val options = spotifyOptions()
    if (!options.allows(SpotifySlot.valueOf(area.name))) return
    val session by AppSettings.spotifySpdcToken.collectAsState()
    val uri = LocalUriHandler.current
    key(options,session,area,title,credit,duration) {
        var rows by remember { mutableStateOf(emptyList<SpotifyRoom>()) }
        var destination by remember { mutableStateOf<Query?>(null) }
        var opened by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val current = { options.current(session) }
            val source = if (session.isBlank()) PublicMetadata() else SpotifyMetadataHttp(current)
            val client = Discovery(source,current)
            val loaded = spotifyRooms(options,area,title,credit,duration,session.isNotBlank()) {
                (client.load(it) as? Outcome.Ready)?.page
            }
            if (current()) rows = loaded
        }
        Column {
            rows.forEach { room ->
                key(room.title) {
                    SupplementalShelf(HomeShelf(room.title,room.entries.map {
                        ShelfItem(it.title,it.credit ?: it.date ?: "Spotify",it.image.takeIf { options.art },null,it.key.uri)
                    },"Spotify"),open = { item ->
                        val id = Key.parse(item.browseId)
                        if (id != null && options.current(session)) {
                            if (id.kind == Kind.CONCERT) runCatching { uri.openUri(id.url) }
                            else { destination = Query.forKey(id); opened = true }
                        }
                    },expand = { destination = room.more; opened = true })
                }
            }
        }
        if (opened) SpotifyWindow(destination) { opened = false }
    }
}
