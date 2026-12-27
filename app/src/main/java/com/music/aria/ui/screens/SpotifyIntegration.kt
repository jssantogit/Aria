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
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.components.appleSettingsSwitchColors
import kotlinx.coroutines.flow.MutableStateFlow

private val spotifyIdentityLinks = SpotifyIdentityLinks()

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

@Composable private fun SpotifyWindow(query: Query?, close: () -> Unit, section: Section? = null, seed: Page? = null, title: String? = null, trackContext: SpotifyTrackContext? = null) {
    val session by AppSettings.spotifySpdcToken.collectAsState()
    Dialog(onDismissRequest = close,properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            SpotifyDiscoveryScreen(PaddingValues(0.dp),session.isBlank(),query,section,seed,title,trackContext,close)
        }
    }
}

@Composable internal fun SpotifyTrackAction(title: String, artist: String, duration: Long, sourceId: String?, row: @Composable (() -> Unit) -> Unit) {
    val options = spotifyOptions()
    val session by AppSettings.spotifySpdcToken.collectAsState()
    val exact = Key.parse(sourceId)?.takeIf { it.kind == Kind.TRACK }
    val mb = spotifyMbSubject(sourceId)?.takeIf { it.kind == Kind.TRACK }
    val policy = ProviderRuntime.state?.collectAsState()?.value
    val gate = ProviderRuntime.gateOrNull()
    val ticket = if(mb != null && policy != null) gate?.open(ProviderCapability.IDENTITY,BuiltInProviderKeys.MUSICBRAINZ) else null
    if (!options.allows(SpotifySlot.TRACK) || (session.isBlank() && exact == null && ticket == null) || title.isBlank()) return
    var open by remember(title,artist,duration,sourceId,session,options,gate,ticket) { mutableStateOf(false) }
    var resolving by remember(open,sourceId,ticket) { mutableStateOf(open && exact == null && ticket != null) }
    var linked by remember(open,sourceId,ticket) { mutableStateOf(exact) }
    row { open = true }
    LaunchedEffect(open,sourceId,ticket) {
        if(open && resolving) try {
            linked = spotifyIdentityLinks.resolve(sourceId,Kind.TRACK,gate,ticket) {
                options.current(session) && gate != null && ticket != null &&
                    ProviderRuntime.gateOrNull() === gate && gate.accept(ticket)
            }
        } finally { resolving=false }
    }
    if (open) {
        val linkedCurrent = linked?.takeIf { exact != null || (gate != null && ticket != null &&
            ProviderRuntime.gateOrNull() === gate && gate.accept(ticket)) }
        if(resolving || (session.isBlank() && linkedCurrent == null)) {
            Dialog(onDismissRequest = { open=false }) {
                Surface(shape=MaterialTheme.shapes.large) {
                    Column(Modifier.padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        if(resolving) CircularProgressIndicator()
                        else Text("Não encontramos um vínculo para esta faixa.")
                        TextButton(onClick = { open=false }) { Text("Voltar") }
                    }
                }
            }
        } else {
            val query = linkedCurrent?.let { Query.forKey(it) } ?: Query(Operation.SEARCH,spotifyTerm(title,artist))
            SpotifyWindow(query, { open = false }, section = if(linkedCurrent == null) Section.TRACKS else null,
                title = if(linkedCurrent == null) "Correspondências de faixa" else title,
                trackContext = if(linkedCurrent == null) SpotifyTrackContext(title,artist,duration) else null)
        }
    }
}

@Composable internal fun SpotifyRows(area: CatalogArea, title: String, credit: String, duration: Long, sourceId: String? = null) {
    val options = spotifyOptions()
    if (!options.allows(SpotifySlot.valueOf(area.name))) return
    val session by AppSettings.spotifySpdcToken.collectAsState()
    val expectedKind = when(area) { CatalogArea.ARTIST -> Kind.ARTIST; CatalogArea.ALBUM -> Kind.ALBUM; else -> null }
    val policy = ProviderRuntime.state?.collectAsState()?.value
    val gate = ProviderRuntime.gateOrNull()
    val identityTicket = if(expectedKind != null && policy != null)
        gate?.open(ProviderCapability.IDENTITY,BuiltInProviderKeys.MUSICBRAINZ) else null
    val uri = LocalUriHandler.current
    key(options,session,area,title,credit,duration,sourceId,gate,identityTicket) {
        var rows by remember { mutableStateOf(emptyList<SpotifyRoom>()) }
        var linkedRequiresMb by remember { mutableStateOf(false) }
        fun visibleCurrent() = options.current(session) && (!linkedRequiresMb || (gate != null && identityTicket != null &&
            ProviderRuntime.gateOrNull() === gate && gate.accept(identityTicket)))
        var destination by remember { mutableStateOf<Query?>(null) }
        var expandedRoom by remember { mutableStateOf<SpotifyRoom?>(null) }
        var opened by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val spotifyCurrent = { options.current(session) }
            fun mbCurrent() = gate != null && identityTicket != null && ProviderRuntime.gateOrNull() === gate &&
                gate.accept(identityTicket)
            val native = Key.parse(sourceId)?.takeIf { it.kind == expectedKind }
            val linked = if(expectedKind != null && native == null && mbCurrent())
                spotifyIdentityLinks.resolve(sourceId,expectedKind,gate,identityTicket){
                    spotifyCurrent() && mbCurrent()
                } else native
            val requiresMb = linked != null && native == null
            linkedRequiresMb = requiresMb
            val current = { spotifyCurrent() && (!requiresMb || mbCurrent()) }
            if(!current())return@LaunchedEffect
            val source = if (session.isBlank()) PublicMetadata() else SpotifyMetadataHttp(current)
            val client = Discovery(source,current)
            val loaded = spotifyRooms(options,area,title,credit,duration,session.isNotBlank(),linked?.uri ?: sourceId,
                publish = { if(current()) rows = it }) {
                (client.load(it) as? Outcome.Ready)?.page
            }
            if (current()) rows = loaded
        }
        Column {
            rows.forEachIndexed { index, room ->
                key(room.title,room.section,room.more,index) {
                    val canExpand = room.sourcePage != null && room.section != null &&
                        (options.entries(room.section,room.sourcePage).size > 4 || room.sourcePage.next != null)
                    SupplementalShelf(HomeShelf(room.title,room.entries.map { it.shelfCard(options) },
                        catalogRole = room.role),open = { item ->
                        val id = Key.parse(item.browseId)
                        if (id != null && visibleCurrent() && options.allowsKey(id)) {
                            if (id.kind == Kind.CONCERT) runCatching { uri.openUri(id.url) }
                            else { expandedRoom = null; destination = Query.forKey(id); opened = true }
                        }
                    },expand = if(canExpand) ({
                        if(visibleCurrent()){ expandedRoom = room; destination = room.more; opened = true }
                    }) else null)
                }
            }
        }
        if (opened && visibleCurrent()) SpotifyWindow(destination, { opened = false }, expandedRoom?.section, expandedRoom?.sourcePage, expandedRoom?.title)
    }
}

internal fun Entry.shelfCard(options: SpotifyOptions) =
    ShelfItem(title,credit ?: date.orEmpty(),image.takeIf { options.art },null,key.uri)
