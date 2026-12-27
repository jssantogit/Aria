package com.music.aria.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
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
import com.music.aria.data.model.HomeShelf
import java.text.NumberFormat

internal data class SpotifyTrackContext(val title: String, val artist: String, val duration: Long)

private class Destination(val title: String, val query: Query?, val section: Section? = null, seed: Page? = null) {
    val scroll = LazyListState()
    val gridScroll = LazyGridState()
    var page by mutableStateOf(seed)
    var error by mutableStateOf<Outcome.Failed?>(null)
    var pending by mutableStateOf(if(seed == null) query else null)
    var loading by mutableStateOf(false)
    var visibleLimit by mutableIntStateOf(SPOTIFY_VISIBLE_PAGE)
    // Allow a short, filtered or overlapping page to fill the visible window,
    // without traversing the entire source behind one scroll gesture.
    var fillBudget by mutableIntStateOf(3)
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
internal fun SpotifyDiscoveryScreen(padding: PaddingValues, publicOnly: Boolean, initial: Query? = null,
    initialSection: Section? = null, initialPage: Page? = null, initialTitle: String? = null,
    trackContext: SpotifyTrackContext? = null, exit: () -> Unit) {
    val options = spotifyOptions()
    if (!options.active) { LaunchedEffect(Unit) { exit() }; return }
    val session by AppSettings.spotifySpdcToken.collectAsState()
    val discovery = remember(publicOnly, options, session) {
        val current = { options.current(session) }
        if (publicOnly) return@remember Discovery(PublicMetadata(), current)
        Discovery(SpotifyMetadataHttp(current),current)
    }
    val history = remember(discovery,initial,initialSection,initialPage) {
        mutableStateListOf(Destination(initialTitle ?: if(initialSection != null) initialSection.spotifyLabel()
            else if (initial == null) "Descobrir" else "Detalhes",initial,initialSection,initialPage))
    }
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
    fun publicPermits(q: Query) = !publicOnly || q.key?.let { it.kind != Kind.USER && it.kind.op == q.op } == true
    fun authorized(q: Query) = options.current(session) && options.allowsQuery(q) && publicPermits(q)
    fun push(destination: Destination) {
        focus.clearFocus()
        if (history.size >= 16) history.removeAt(1)
        history.add(destination)
    }
    fun go(title: String, q: Query) {
        if (authorized(q)) push(Destination(title,q,spotifySingleSection(q.op)))
    }
    fun open(entry: Entry) {
        if (!options.current(session) || !options.allowsKey(entry.key)) return
        if (entry.key.kind == Kind.CONCERT) runCatching { uri.openUri(entry.key.url) }
        else go(entry.title,Query.forKey(entry.key))
    }
    fun goSection(section: Section, source: Page) {
        if (options.current(session) && options.allowsSection(section))
            push(Destination(section.spotifyLabel(),screen.query,section,source))
    }
    fun more() {
        if (screen.loading || screen.pending != null || screen.error != null || !options.current(session)) return
        val current = screen.page ?: return
        val section = screen.section
        if (section == null) {
            screen.pending = current.next?.takeIf(::authorized)
            return
        }
        val count = options.entries(section,current).size
        val next = current.next?.takeIf(::authorized)
        if (count <= screen.visibleLimit && next == null) return
        screen.visibleLimit += SPOTIFY_VISIBLE_PAGE
        screen.fillBudget = 3
        if (count < screen.visibleLimit && next != null) {
            screen.fillBudget--
            screen.pending = next
        }
    }
    fun search() {
        val text = term.trim()
        if (text.isEmpty()) return
        val key = Key.parse(text)
        invalidLink = (publicOnly && (key == null || key.kind == Kind.USER)) || (key != null && !options.allowsKey(key))
        if (invalidLink) return
        if (key?.kind == Kind.CONCERT) runCatching { uri.openUri(key.url) }
        else go(text,key?.let { Query.forKey(it) } ?: Query(Operation.SEARCH,text))
    }
    BackHandler { back() }
    LaunchedEffect(screen,screen.pending) {
        val request = screen.pending ?: return@LaunchedEffect
        if (!authorized(request)) { screen.pending = null; return@LaunchedEffect }
        screen.loading = true
        var continuation: Query? = null
        var matched: Entry? = null
        try {
            when (val result = discovery.load(request)) {
                is Outcome.Ready -> {
                    if (!authorized(request)) return@LaunchedEffect
                    try {
                        val appended = screen.page?.append(request,result.page) ?: result.page
                        screen.page = appended
                        screen.error = null
                        if (trackContext != null && screen === history.first() && request.op == Operation.SEARCH &&
                            request.offset == 0 && !appended.partial && appended.next == null) {
                            matched = spotifyExactTrack(options.entries(Section.TRACKS,appended),
                                trackContext.title,trackContext.artist,trackContext.duration)
                        }
                        val section = screen.section
                        if (section != null && options.entries(section,appended).size < screen.visibleLimit &&
                            screen.fillBudget > 0) {
                            continuation = appended.next?.takeIf(::authorized)
                            if (continuation != null) screen.fillBudget--
                        }
                    } catch (e: Failure) { screen.error = Outcome.Failed(e.problem) }
                }
                is Outcome.Failed -> screen.error = result
            }
        } finally { screen.loading = false }
        screen.pending = continuation
        matched?.let { go(it.title,Query.forKey(it.key)) }
    }
    LaunchedEffect(screen) {
        val section = screen.section ?: return@LaunchedEffect
        val initialSeed = screen.page ?: return@LaunchedEffect
        if (screen.pending == null && options.entries(section,initialSeed).size < screen.visibleLimit &&
            screen.fillBudget > 0) {
            screen.pending = initialSeed.next?.takeIf(::authorized)
            if (screen.pending != null) screen.fillBudget--
        }
    }
    key(screen) {
        val selectedSection = screen.section
        if (selectedSection != null) {
            val entries = page?.let { options.entries(selectedSection,it) }.orEmpty()
            val visible = entries.take(screen.visibleLimit)
            val hasMore = entries.size > visible.size || page?.next?.let(::authorized) == true
            Column(Modifier.fillMaxSize().padding(padding)) {
                TextButton(onClick = { back() }) { Text("Voltar") }
                Text(screen.title,style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(horizontal = 20.dp,vertical = 8.dp))
                if (visible.isEmpty() && !screen.loading && error == null) {
                    Text("Nenhum resultado.",Modifier.padding(20.dp))
                }
                SupplementalExpandedShelf(HomeShelf(screen.title,visible.map { it.shelfCard(options) },
                    catalogRole = spotifySectionRole(selectedSection)),
                    open = { card -> visible.firstOrNull { it.key.uri == card.browseId }?.let(::open) },
                    next = if(hasMore && !screen.loading && screen.pending == null && error == null) ({ more() }) else null,
                    modifier = Modifier.weight(1f),listState = screen.scroll,gridState = screen.gridScroll)
                if (screen.loading) CircularProgressIndicator(Modifier.padding(12.dp))
                if (visible.size < 4 && hasMore && !screen.loading && error == null && screen.pending == null)
                    TextButton(onClick = { more() }) { Text("Continuar busca") }
                if (error != null) {
                    Text(error.message(),Modifier.padding(12.dp))
                    if (error.problem !in setOf(Problem.SESSION,Problem.DENIED,Problem.MISSING)) TextButton(onClick = {
                        if(error.problem == Problem.CHANGED) screen.page = null
                        screen.pending = (screen.page?.next ?: screen.query)?.takeIf(::authorized)
                        screen.error = null
                    }) { Text(if (error.problem == Problem.CHANGED) "Atualizar" else "Tentar novamente") }
                }
            }
        } else LazyColumn(state = screen.scroll, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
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
                chartPlaylists.filter { (name,_) ->
                    if(name == "Today's Top Hits") options.allows(SpotifySlot.EDITORIAL) else options.allows(SpotifySlot.CHARTS)
                }.forEach { (title,id) ->
                    item { LibraryRow(title,"",null,onClick = { go(title,Query.forKey(id)) }) }
                }
            }
            page?.subject?.takeIf { options.allowsKey(it.key) }?.let { subject ->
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
                    val actions = buildList<Pair<String, Query>> {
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
                        items(actions.filter { authorized(it.second) }) { (title, query) ->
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
                page.groups.keys.forEach { section ->
                    val entries = options.entries(section,page)
                    if (entries.isNotEmpty()) {
                        val canExpand = entries.size > 4 || page.next?.let(::authorized) == true
                        if(section == Section.MEMBERS) {
                            item {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp,vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(section.spotifyLabel(),style = MaterialTheme.typography.titleLarge)
                                    if(canExpand) TextButton(onClick = { goSection(section,page) }) { Text("Ver tudo") }
                                }
                            }
                            items(entries.take(SPOTIFY_VISIBLE_PAGE)) { entry ->
                                LibraryRow((entry.position?.let { "$it. " } ?: "")+entry.title,entry.subtitle(),
                                    entry.image.takeIf { options.art },onClick = { open(entry) },
                                    onLongPress = { if(options.current(session)) runCatching{uri.openUri(entry.key.url)} })
                            }
                        } else item(key="spotify-detail-section:"+section.name) {
                            SupplementalShelf(HomeShelf(section.spotifyLabel(),
                                entries.take(SPOTIFY_VISIBLE_PAGE).map { it.shelfCard(options) },
                                catalogRole=spotifySectionRole(section)),
                                open = { card -> entries.firstOrNull { it.key.uri==card.browseId }?.let(::open) },
                                expand = if(canExpand) ({goSection(section,page)}) else null)
                        }
                    }
                }
                if (page.partial && !publicOnly) item { Text("Alguns itens não estão disponíveis.",Modifier.padding(20.dp)) }
                if (page.subject == null && page.groups.isEmpty() && page.notes.isEmpty() && page.next == null)
                    item { Text("Nenhum resultado.",Modifier.padding(20.dp)) }
                if (page.next?.op == Operation.SHOW_EPISODES && error == null && !screen.loading &&
                    screen.pending == null && options.allows(SpotifySlot.PODCASTS)) {
                    item { TextButton(onClick = { goSection(Section.EPISODES,page) },modifier = Modifier.padding(16.dp)) {
                        Text("Ver episódios")
                    } }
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
