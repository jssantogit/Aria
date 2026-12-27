package com.music.aria.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.spotify.Entry
import com.music.aria.data.catalog.provider.spotify.Key
import com.music.aria.data.catalog.provider.spotify.Section
import com.music.aria.data.settings.AppSettings
import java.text.NumberFormat

private class Destination(val title: String, val query: Query?) {
    val scroll = LazyListState()
    var page by mutableStateOf<Page?>(null)
    var error by mutableStateOf<Outcome.Failed?>(null)
    var pending by mutableStateOf(query)
    var loading by mutableStateOf(false)
}

internal fun Section.spotifyLabel() = when (this) {
    Section.TRACKS -> "Faixas"
    Section.ARTISTS -> "Artistas"
    Section.ALBUMS -> "Álbuns"
    Section.SINGLES -> "Singles e EPs"
    Section.PLAYLISTS -> "Playlists"
    Section.SHOWS -> "Podcasts"
    Section.EPISODES -> "Episódios"
    Section.TOP -> "Mais ouvidas"
    Section.RELATED -> "Artistas relacionados"
    Section.DISCOGRAPHY -> "Discografia"
    Section.RECOMMENDED -> "Álbuns a partir desta faixa"
    Section.EVENTS -> "Próximos shows"
    Section.RECENT_ARTISTS -> "Artistas recentes"
    Section.PICK -> "Escolha do artista"
    Section.LATEST -> "Último lançamento"
    Section.POPULAR -> "Lançamentos populares"
    Section.COMPILATIONS -> "Coletâneas"
    Section.APPEARS -> "Participações"
    Section.FEATURING -> "Playlists em destaque"
    Section.DISCOVERED -> "Onde descobrir este artista"
    Section.CURATED -> "Playlists do artista"
    Section.MORE_ALBUMS -> "Mais álbuns do artista"
    Section.EDITIONS -> "Outras edições"
    Section.MEMBERS -> "Faixas"
}

private fun Outcome.Failed.message() = when (problem) {
    Problem.NETWORK -> "A conexão foi interrompida."
    Problem.SESSION -> "Entre novamente no Spotify."
    Problem.DENIED -> "O Spotify não liberou esta consulta."
    Problem.MISSING -> "Conteúdo indisponível."
    Problem.RATE -> "Aguarde ${waitSeconds ?: 60} s antes de consultar novamente."
    Problem.SCHEMA -> "Não foi possível confirmar os dados desta página."
    Problem.CHANGED -> "A lista mudou. Atualize para ver a versão atual."
}

private fun Entry.subtitle(): String = listOfNotNull(
    credit, albumType, date?.substringBefore('T'), label,
    durationMs?.let { "%d:%02d".format(it / 60000, it / 1000 % 60) },
    if (explicit) "Explícito" else null,
    if (available == false) "Indisponível" else null,
).joinToString(" · ")

@Composable
internal fun SpotifyDiscoveryScreen(padding: PaddingValues, publicOnly: Boolean, initial: Query? = null, exit: () -> Unit) {
    val options = spotifyOptions()
    if (!options.active) return
    val session by AppSettings.spotifySpdcToken.collectAsState()
    val discovery = remember(publicOnly, options, session) {
        val current = { options.current(session) }
        if (publicOnly) return@remember Discovery(PublicMetadata(), current)
        Discovery(SpotifyMetadataHttp(current),current)
    }
    val history = remember(discovery, initial) { mutableStateListOf(Destination(if (initial == null) "Descobrir" else "Spotify",initial)) }
    val screen = history.last()
    val page = screen.page
    val error = screen.error
    val focus = LocalFocusManager.current
    val uri = LocalUriHandler.current
    var term by remember { mutableStateOf("") }
    var invalidLink by remember { mutableStateOf(false) }
    fun back() {
        if (history.size > 1) history.removeAt(history.lastIndex) else exit()
    }
    fun go(title: String, q: Query) {
        focus.clearFocus()
        if (history.size >= 16) history.removeAt(1)
        history.add(Destination(title,q))
    }
    fun open(entry: Entry) {
        if (entry.key.kind == Kind.CONCERT) runCatching { uri.openUri(entry.key.url) }
        else go(entry.title,Query.forKey(entry.key))
    }
    fun search() {
        val text = term.trim()
        if (text.isEmpty()) return
        val key = Key.parse(text)
        invalidLink = publicOnly && (key == null || key.kind == Kind.USER)
        if (invalidLink) return
        if (key?.kind == Kind.CONCERT) runCatching { uri.openUri(key.url) }
        else go(text,key?.let { Query.forKey(it) } ?: Query(Operation.SEARCH,text))
    }
    BackHandler { back() }
    LaunchedEffect(screen,screen.pending) {
        val request = screen.pending ?: return@LaunchedEffect
        screen.loading = true
        try {
            when (val result = discovery.load(request)) {
                is Outcome.Ready -> {
                    try {
                        screen.page = screen.page?.append(request,result.page) ?: result.page
                        screen.error = null
                    } catch (e: Failure) { screen.error = Outcome.Failed(e.problem) }
                }
                is Outcome.Failed -> screen.error = result
            }
            screen.pending = null
        } finally { screen.loading = false }
    }
    // Consume one cursor per actual scroll-to-end gesture, even after a short filtered page.
    LaunchedEffect(screen) {
        snapshotFlow {
            val layout = screen.scroll.layoutInfo
            screen.scroll.isScrollInProgress && layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 3
        }.collect { nearEnd ->
            if (nearEnd && !screen.loading && screen.pending == null && screen.error == null) {
                screen.page?.next?.let { screen.pending = it }
            }
        }
    }
    key(screen) {
        LazyColumn(state = screen.scroll, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                TextButton(onClick = { back() }) { Text(if (history.size == 1 && initial == null) "Biblioteca" else "Voltar") }
                Text(page?.subject?.title ?: screen.title, style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            }
            if (screen.query == null) {
                item {
                    OutlinedTextField(value = term, onValueChange = { term = it.take(200); invalidLink = false },
                        label = { Text(if (publicOnly) "Cole um link do Spotify" else "Buscar ou colar link do Spotify") },
                        isError = invalidLink,
                        singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
                    if (publicOnly) Text(if (invalidLink) "Confira o link público." else "Entre na biblioteca para buscar por nome e explorar relações.",
                        Modifier.padding(horizontal = 20.dp,vertical = 6.dp))
                    Button(onClick = { search() },enabled = term.isNotBlank(),modifier = Modifier.padding(20.dp)) {
                        Text(if (publicOnly) "Abrir" else "Buscar")
                    }
                    Text("Paradas e seleções", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(20.dp))
                }
                chartPlaylists.forEach { (title,id) ->
                    item { LibraryRow(title,"Spotify",null,onClick = { go(title,Query.forKey(id)) }) }
                }
            }
            page?.subject?.let { subject ->
                item {
                    LibraryRow(subject.title,subject.subtitle(),subject.image.takeIf { options.art },onClick = {
                        runCatching { uri.openUri(subject.key.url) }
                    },artworkSize = 90.dp)
                    val format = NumberFormat.getIntegerInstance()
                    val stats = listOfNotNull(
                        subject.plays?.let { "${format.format(it)} reproduções" },
                        subject.listeners?.let { "${format.format(it)} ouvintes mensais" },
                        subject.followers?.let { "${format.format(it)} seguidores" },
                        subject.rank?.let { "#$it no mundo" })
                    if (stats.isNotEmpty()) Text(stats.joinToString(" · "),Modifier.padding(horizontal = 20.dp))
                    subject.description?.let { Text(it,Modifier.padding(20.dp),maxLines = 8) }
                    val options = buildList<Pair<String, Query>> {
                        if (publicOnly) return@buildList
                        val id = subject.key.id
                        when (subject.key.kind) {
                            Kind.ARTIST -> {
                                add("Discografia" to Query(Operation.ARTIST_DISCOGRAPHY,id))
                                add("Relacionados" to Query(Operation.ARTIST_RELATED,id))
                                add("Shows" to Query(Operation.ARTIST_CONCERTS,id))
                            }
                            Kind.TRACK -> {
                                add("Álbuns sugeridos" to Query(Operation.SIMILAR_ALBUMS,id))
                                add("Créditos" to Query(Operation.CREDITS,id))
                            }
                            else -> Unit
                        }
                        subject.owner?.let { add("Perfil" to Query.forKey(it)) }
                        subject.image.takeIf { options.art }?.substringAfterLast('/')?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
                            ?.let { add("Cores da capa" to Query(Operation.COLORS,"spotify:image:$it")) }
                    }
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(options) { (title, query) ->
                            OutlinedButton(onClick = { go(title,query) }) { Text(title) }
                        }
                    }
                }
            }
            if (page != null) {
                items(page.notes) { note ->
                    Row(Modifier.padding(horizontal = 20.dp,vertical = 6.dp)) {
                        if (screen.query?.op == Operation.COLORS) {
                            Box(Modifier.size(24.dp).background(Color(android.graphics.Color.parseColor(note)),CircleShape))
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(note)
                    }
                }
                page.groups.forEach { (section, entries) ->
                    item { Text(section.spotifyLabel(),Modifier.padding(20.dp),style = MaterialTheme.typography.titleLarge) }
                    items(entries) { entry ->
                        LibraryRow((entry.position?.let { "$it. " } ?: "") + entry.title,
                            entry.subtitle(),entry.image.takeIf { options.art },onClick = { open(entry) },
                            onLongPress = { runCatching { uri.openUri(entry.key.url) } })
                    }
                }
                if (page.partial && !publicOnly) item { Text("Alguns itens não estão disponíveis.",Modifier.padding(20.dp)) }
                if (page.subject == null && page.groups.isEmpty() && page.notes.isEmpty() && page.next == null)
                    item { Text("Nenhum resultado.",Modifier.padding(20.dp)) }
                if (page.next != null && error == null && !screen.loading && screen.pending == null &&
                    (page.groups.values.sumOf { it.size } < 20 || page.partial || page.next.op == Operation.SHOW_EPISODES)) {
                    item {
                        // A gesture is required for each subsequent page. Empty pages remain resumable.
                        TextButton(onClick = { screen.pending = page.next },modifier = Modifier.padding(16.dp)) {
                            Text(if (page.next.op == Operation.SHOW_EPISODES) "Ver episódios" else "Ver mais")
                        }
                    }
                }
            }
            if (screen.loading) item { CircularProgressIndicator(Modifier.padding(20.dp)) }
            if (error != null) item {
                Text(error.message(),Modifier.padding(20.dp))
                if (error.problem !in setOf(Problem.SESSION,Problem.DENIED,Problem.MISSING)) {
                    TextButton(onClick = {
                        if (error.problem == Problem.CHANGED) screen.page = null
                        screen.pending = screen.page?.next ?: screen.query
                        screen.error = null
                    },modifier = Modifier.padding(horizontal = 16.dp)) {
                        Text(if (error.problem == Problem.CHANGED) "Atualizar" else "Tentar novamente")
                    }
                }
            }
        }
    }
}
