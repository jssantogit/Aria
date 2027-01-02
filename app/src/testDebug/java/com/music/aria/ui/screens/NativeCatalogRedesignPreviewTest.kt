package com.music.aria.ui.screens

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import com.music.aria.CanonicalGenreNavigation
import com.music.aria.AppleLibraryRoundToolbarActions
import com.music.aria.UnifiedLibraryUiControls
import com.music.aria.nativeTopBarBackOffset
import com.music.aria.nativeTopBarActionsOffset
import com.music.aria.ui.components.TopBarAccountButton
import com.music.aria.ui.components.BottomFadeScrim
import com.music.aria.ui.canonicalAllExploreGenres
import com.music.aria.ui.canonicalGenreBrowseId
import com.music.aria.ui.canonicalExploreGenreForBrowseId
import com.music.aria.ui.canonicalExploreGenreRelationsShelf
import com.music.aria.ui.components.FrostedTopBar
import com.music.aria.ui.components.AppleMusicBottomBar
import com.music.aria.ui.components.AppleMusicMiniPlayer
import com.music.aria.ui.components.BottomTab
import com.music.aria.ui.icons.AriaIcons
import com.music.aria.data.settings.AppSettings
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import com.music.aria.ui.components.HomeFloatingActionRestOffset
import com.music.aria.ui.components.topBarContentPadding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.music.aria.data.model.*
import com.music.aria.data.canvas.CanvasArtwork
import com.music.aria.data.lyrics.LyricLine
import com.music.aria.ui.player.*
import dev.chrisbanes.haze.HazeState
import com.music.aria.data.settings.LibrarySort
import com.music.aria.data.settings.LibraryViewType
import com.music.aria.ui.AppUi
import com.music.aria.ui.AppUiHost
import com.music.aria.ui.LocalReduceAnimations
import com.music.aria.ui.theme.AriaTheme
import com.music.aria.ui.components.SearchField
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Static offline fixtures pass through the real shared Home, Explore and Search
 * routes. No provider calls, real audio, account or copied artwork.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34],qualifiers="pt-rBR-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class)
class NativeCatalogRedesignPreviewTest {
    @get:Rule val ui=createComposeRule()
    private lateinit var host: View

    private val palette=listOf(0xFF234C61,0xFFB66F46,0xFF503E73,0xFF285D53,0xFFAC3257,0xFF385D85)
    private val names=listOf("Mar aberto","Depois da luz","Céu de inverno","Passagem","Horizonte","Entre as folhas")

    // Same native NIO/ImageDecoder preflight as AriaArtworkDrawTest: Coil
    // must not be the first background thread to initialise Android JNI.
    private fun primeNativeArtworkDecoder() {
        val sample=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888)
        val bytes=java.nio.ByteBuffer.allocateDirect(sample.byteCount)
        sample.copyPixelsToBuffer(bytes)
        bytes.rewind()
        sample.copyPixelsFromBuffer(bytes)
        val ints=java.nio.ByteBuffer.allocateDirect(sample.byteCount)
            .order(java.nio.ByteOrder.nativeOrder()).asIntBuffer()
        sample.copyPixelsToBuffer(ints)
        ints.rewind()
        sample.copyPixelsFromBuffer(ints)
        val encoded=java.io.ByteArrayOutputStream().also {
            check(sample.compress(Bitmap.CompressFormat.PNG,100,it))
        }.toByteArray()
        checkNotNull(android.graphics.BitmapFactory.decodeByteArray(encoded,0,encoded.size))
        val direct=java.nio.ByteBuffer.allocateDirect(encoded.size)
        direct.put(encoded)
        direct.flip()
        val decoded=android.graphics.ImageDecoder.decodeBitmap(
            android.graphics.ImageDecoder.createSource(direct)
        ) { decoder,_,_-> decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE }
        check(decoded.width==8 && decoded.height==8)
        decoded.recycle()
        sample.recycle()
    }

    private fun artwork(i:Int):String {
        val file=File(RuntimeEnvironment.getApplication().cacheDir,"m3-catalog-fixture-$i.png")
        val bitmap=Bitmap.createBitmap(480,480,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        val c=palette[i%palette.size].toInt()
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader=LinearGradient(0f,0f,480f,480f,c,0xFF111820.toInt(),Shader.TileMode.CLAMP)
        canvas.drawRect(0f,0f,480f,480f,paint)
        paint.shader=null
        paint.color=0xDDDFD3AF.toInt()
        paint.style=Paint.Style.STROKE
        paint.strokeWidth=6f
        when (i % 3) {
            0 -> canvas.drawCircle(240f,220f,144f,paint)
            1 -> for(k in 0..4) canvas.drawLine(0f,80f+k*80f,480f,20f+k*80f,paint)
            else -> {
                canvas.drawOval(48f,48f,432f,432f,paint)
                canvas.drawOval(100f,100f,380f,380f,paint)
            }
        }
        paint.style=Paint.Style.FILL
        paint.color=0x886B8592.toInt()
        if(i%2==0)canvas.drawRect(90f,280f,390f,340f,paint)
        else canvas.drawCircle(350f,120f,68f,paint)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        return file.toURI().toString()
    }

    private fun save(name:String,dark:Boolean) {
        ui.waitForIdle()
        val target=File("build/catalog-redesign-preview/$name.png")
        checkNotNull(target.parentFile).mkdirs()
        val bitmap=ui.runOnIdle {
            check(host.isLaidOut && host.width>0 && host.height>0)
            Bitmap.createBitmap(host.width,host.height,Bitmap.Config.ARGB_8888).also { host.draw(Canvas(it)) }
        }
        val colors=mutableSetOf<Int>()
        for(y in 0 until bitmap.height step 8) for(x in 0 until bitmap.width step 8) colors.add(bitmap.getPixel(x,y))
        check(colors.size>16) { "Empty capture: $name" }
        val edge=bitmap.getPixel(2,bitmap.height/2)
        val expected=if(dark) 0 else 255
        check(kotlin.math.abs(android.graphics.Color.red(edge)-expected)<12) { "Wrong background: $name" }
        target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }

    @Test fun darkCatalog() = screens(true)
    @Test @Config(qualifiers="pt-rBR-w360dp-h800dp-xxhdpi")
    fun lightCatalog() = screens(false)

    /**
     * SongRow resolves its local artwork via the shared PlayerHost. This
     * fixture deliberately implements only artwork; any accidental invocation
     * of playback, lyrics, media providers or system volume fails the test.
     */
    private fun installOfflineArtworkHost() {
        PlayerPlatform.install(object : PlayerHost {
            override val settings: PlayerSettingsSource get() = error("Unexpected player settings")
            override fun cachedCanvas(song: Song): CanvasArtwork? = error("Unexpected canvas")
            override suspend fun canvasFor(song: Song): CanvasArtwork? = error("Unexpected canvas")
            @Composable override fun CanvasVideo(spec: CanvasVideoSpec, modifier: Modifier): Unit =
                error("Unexpected canvas video")
            @Composable override fun rememberRemoteArtworkUrl(song: Song?): String? = song?.thumbnailUrl
            override val volume: SystemVolume get() = error("Unexpected volume")
            @Composable override fun rememberAudioOutputs(): List<AudioOutputDevice> = error("Unexpected audio output")
            @Composable override fun rememberOutputPicker(onOpen: () -> Unit): () -> Unit =
                error("Unexpected output picker")
            override fun selectAudioOutput(id: Int?): Unit = error("Unexpected audio output")
            override val outputFormat: kotlinx.coroutines.flow.StateFlow<OutputFormatUi> get() = error("Unexpected output format")
            override val party: kotlinx.coroutines.flow.StateFlow<PartyUi> get() = error("Unexpected party")
            override suspend fun translateLyrics(trackId: String, lines: List<LyricLine>, targetLanguageTag: String): LyricsTranslationResult =
                error("Unexpected lyrics")
            override suspend fun romanizeLyrics(trackId: String, lines: List<LyricLine>, targetLanguageTag: String): LyricsRomanizationResult =
                error("Unexpected lyrics")
            override fun showMessage(message: String): Unit = error("Unexpected player message")
            @Composable override fun AudioPipelineDialog(hazeState: HazeState, isPlaying: Boolean, onDismiss: () -> Unit): Unit =
                error("Unexpected audio pipeline")
        })
    }

    private fun screens(dark:Boolean) {
        primeNativeArtworkDecoder()
        val previousPlayerHost=runCatching { PlayerPlatform.host }.getOrNull()
        installOfflineArtworkHost()
        val prior=AppUi.hostOrNull
        AppUi.install(object:AppUiHost {
            override val swipeToPlayNext=MutableStateFlow(false)
            override val homeRecentsViewType=MutableStateFlow(LibraryViewType.GRID)
            override fun setHomeRecentsViewType(value:LibraryViewType) { homeRecentsViewType.value=value }
            override val pinnedPlaylists=MutableStateFlow(emptyList<String>())
            override val librarySort=MutableStateFlow(LibrarySort.DEFAULT)
            @Composable override fun downloadedIds():Set<String> = emptySet()
        })
        val covers=names.indices.map(::artwork)
        val items=names.mapIndexed { i,n->ShelfItem(n,"Lumina",covers[i],null,"fixture:album:$i") }
        val genres=listOf("Jazz","Metal","K-pop","Vocal Jazz","Progressive Metal","Gospel","Pop","Soul")
        val cats=genres.mapIndexed { i,n->MoodGenre(n,"fixture:genre:$i",null,covers[i%covers.size],palette[i%palette.size]) }
        val portraits=names.mapIndexed { i,n ->
            ShelfItem("Artista "+n, "", covers[i], null, "catalog:ARTIST:00000000-0000-0000-0000-"+(i+1).toString().padStart(12,'0'))
        }
        val homeCases=listOf(
            listOf(HomeShelf("Para descobrir",items.take(3),catalogRole=CatalogShelfRole.HOME_DISCOVERY),
                HomeShelf("Recents",items.drop(3).mapIndexed { i,item -> item.copy(videoId="fixture-recent-$i",browseId=null) })),
            listOf(HomeShelf("Lançamentos",items.take(2),catalogRole=CatalogShelfRole.HOME_RELEASES),
                HomeShelf("Em alta",items,catalogRole=CatalogShelfRole.HOME_TRENDING_SONGS)),
            listOf(HomeShelf("Álbuns",items,catalogRole=CatalogShelfRole.HOME_ALBUMS),
                HomeShelf("Artistas",portraits,catalogRole=CatalogShelfRole.HOME_MEMBER_ARTISTS)),
            listOf(HomeShelf("Playlists atualizadas",items,catalogRole=CatalogShelfRole.HOME_UPDATED_PLAYLISTS)),
            listOf(HomeShelf("Novidades da semana",items,catalogRole=CatalogShelfRole.HOME_NEW_THIS_WEEK),
                HomeShelf("Essenciais",items,catalogRole=CatalogShelfRole.HOME_ESSENTIAL_ALBUMS)),
        )
        val opened=mutableListOf<String>()
        val genreRoutes=canonicalAllExploreGenres.filter { it.tag in listOf("jazz","metal","pop","rock","classical","electronic") }
        val genreCovers=canonicalAllExploreGenres.mapIndexed { i,genre->genre.tag to covers[i%covers.size] }.toMap()
        val genreCards=genreRoutes.map { genre->ShelfItem(genre.title,"",genreCovers[genre.tag],null,canonicalGenreBrowseId(genre)) }
        val genreNavigation=CanonicalGenreNavigation({}, {}, { tag->opened+="genre:$tag" })
        val genreShelves=listOf(
            HomeShelf("Lançamentos",items,catalogRole=CatalogShelfRole.GENRE_RELEASES),
            HomeShelf("Artistas",portraits,catalogRole=CatalogShelfRole.GENRE_FEATURED_ARTISTS),
            HomeShelf("Álbuns",items,catalogRole=CatalogShelfRole.GENRE_ALBUMS),
            HomeShelf("Singles e EPs",items,catalogRole=CatalogShelfRole.GENRE_SINGLES_EPS),
            HomeShelf("Essenciais",items,catalogRole=CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS),
            HomeShelf("Playlists",items,catalogRole=CatalogShelfRole.GENRE_PLAYLISTS),
            HomeShelf("Faixas",items,catalogRole=CatalogShelfRole.GENRE_POPULAR_SONGS),
            HomeShelf("Ao vivo",items,catalogRole=CatalogShelfRole.GENRE_LIVE_ALBUMS),
        )
        lateinit var genreList:LazyListState
        lateinit var genreScope:CoroutineScope
        val page=mutableIntStateOf(0)
        val hostChrome=mutableStateOf(false)
        val libraryControls=UnifiedLibraryUiControls()
        val miniVisible=mutableStateOf(false)
        val previousBlur=AppSettings.reduceDynamicBlur.value
        val previousMotion=AppSettings.reduceAnimation.value
        // The persistent chrome fixture selects its solid path only when mounted.
        val expansion=mutableStateOf<CatalogShelfExpansionKey?>(null)
        val prefix=if(dark)"dark" else "light"
        val selectedFilter=mutableStateOf(SearchFilter.ALL)
        val searchText=mutableStateOf("Lumina")
        val committed=mutableStateOf(true)
        val origin=mutableIntStateOf(0)
        val searchEmpty=mutableStateOf(false)
        val artistRow=NativeCatalogSearchUiRow("fixture:artist","Lumina","Artista",null,true){ m ->
            Box(m.background(Brush.linearGradient(listOf(Color(0xFF517F86),Color(0xFF21354B)))))
        }
        val trackRows=names.mapIndexed { i,n->NativeCatalogSearchUiRow(
            "fixture:recording:$i",n,"Música · Lumina",covers[i],false)
        }
        val albumRow=NativeCatalogSearchUiRow("fixture:album","Águas calmas","Álbum · Lumina",covers[1],false)
        val playlistRow=NativeCatalogSearchUiRow("fixture:playlist","Jazz essencial","Playlist · Aria",covers[2],false)
        val localSong=Song(videoId="fixture-local",title="Brisa local",artist="Lumina",thumbnailUrl=covers[3])
        try {
            ui.setContent {
                host=LocalView.current
                AriaTheme(darkTheme=dark) {
                    CompositionLocalProvider(LocalReduceAnimations provides true) {
                        Surface(Modifier.fillMaxSize(), color=MaterialTheme.colorScheme.background,
                            contentColor=MaterialTheme.colorScheme.onBackground) {
                            Box(Modifier.fillMaxSize()) {
                            val bottom=if(hostChrome.value) (if(miniVisible.value)210.dp else 140.dp) else 0.dp
                            val top=if(hostChrome.value || expansion.value != null) topBarContentPadding() else 0.dp
                            key(page.intValue) {
                                when(page.intValue) {
                                    in 0..4 -> HomeScreen(
                                        state=UiState.Success(homeCases[page.intValue]),
                                        listState=rememberLazyListState(),onItemClick={i,_->opened+=i.title},
                                        onRetry={},refreshing=false,onRefresh={},
                                        pullState=rememberPullToRefreshState(),
                                        contentPadding=PaddingValues(top=top,bottom=bottom),title="Início",leadHero=true,
                                        expandedShelf=expansion.value,onExpandedShelfChange={expansion.value=it},
                                    )
                                    5 -> ExploreScreen(
                                        state=UiState.Success(emptyList<MoodGenreSection>()),
                                        canonicalGenres=genreCards,
                                        onCanonicalGenreClick={ item ->
                                            canonicalExploreGenreForBrowseId(item.browseId,emptyList())?.let {
                                                genreNavigation.open(it,false);page.intValue=7
                                            }
                                        },
                                        listState=rememberLazyListState(),onCategoryClick={},
                                        onRetry={},refreshing=false,onRefresh={},
                                        pullState=rememberPullToRefreshState(),contentPadding=PaddingValues(top=top,bottom=bottom),
                                    )
                                    7 -> {
                                        val current=checkNotNull(genreNavigation.current)
                                        key(current.tag) {
                                            genreList=rememberLazyListState()
                                            genreScope=rememberCoroutineScope()
                                            val relation=canonicalExploreGenreRelationsShelf(current,covers=genreCovers)
                                            val openGenreOrItem:(ShelfItem,String)->Unit={ item,_ ->
                                                val target=canonicalExploreGenreForBrowseId(item.browseId,emptyList())
                                                if(target!=null) {
                                                    expansion.value=null
                                                    genreNavigation.open(target,false)
                                                } else opened+=item.title
                                            }
                                            Box(Modifier.fillMaxSize()) {
                                                HomeScreen(state=UiState.Success(genreShelves),
                                                    listState=genreList,onItemClick=openGenreOrItem,
                                                    onRetry={},refreshing=false,onRefresh={},
                                                    pullState=rememberPullToRefreshState(),
                                                    contentPadding=PaddingValues(top=topBarContentPadding(),bottom=24.dp),
                                                    title=current.title,leadHero=true,reserveFloatingBackSpace=true,
                                                    shelfIdentityScope=current.tag,categoryNavigationShelf=relation,
                                                    expandedShelf=expansion.value,onExpandedShelfChange={expansion.value=it},
                                                )
                                                FrostedTopBar(title=expansion.value?.title.orEmpty(),scrolled=expansion.value!=null,
                                            expandedShelfTitle=com.music.aria.expandedShelfOwnsToolbar(expansion.value!=null,expansion.value?.role,false,false),
                                                    transparentBackdrop=true,artworkPageChrome=true,categoryBackButton=true,separateActions=true,
                                                    rootActionsOffset=nativeTopBarActionsOffset(false,0.dp),backButtonOffset=nativeTopBarBackOffset(),
                                                    actions={AppleLibraryRoundToolbarActions(
                                                        hazeState=remember{HazeState()},showCreate=false,onCreate={},showCategoryFilters=false,
                                                        unifiedControls=libraryControls,showPlaylistFilters=false,onPlaylistFilters={},
                                                        showDownloadFilters=false,onDownloadFilters={},onDownloadAnchor={},exploreRoot=true,
                                                        rootExpanded=false,onRootOpen={opened+="genre-options"},onRootAnchor={})},
                                                    onBack={
                                                        if(expansion.value!=null) expansion.value=null
                                                        else { genreNavigation.back();if(genreNavigation.current==null)page.intValue=5 }
                                                    })
                                            }
                                        }
                                    }
                                    8 -> LibraryScreen(signedIn=false,
                                        state=UiState.Success(LibraryPage(emptyList(),emptyList(),emptyList())),
                                        listState=rememberLazyListState(),onShelfItemClick={opened+=it.browseId.orEmpty()},
                                        onShelfItemLongPress={},onNewPlaylist={},onShowAll={},replay={},onSignIn={},
                                        onRetry={},refreshing=false,onRefresh={},pullState=rememberPullToRefreshState(),
                                        contentPadding=PaddingValues(top=top,bottom=bottom),deviceItems=emptyList(),
                                        links=libraryNavigationLinks(
                                            LibraryCategoryLabels("Playlists","Artistas","Álbuns","Músicas"),
                                            listOf(LibraryLink(ShelfItem("Downloads","",null,null,"local:downloads"),Icons.Rounded.Download)),
                                            onOpenPlaylists={},onOpenLocalCategory={}),
                                        navigationHome=true)
                                    else -> Box(Modifier.fillMaxSize()) {
                                        val filter=selectedFilter.value
                                        val rows=if(searchEmpty.value) emptyList() else when(filter) {
                                            SearchFilter.ALL -> listOf(artistRow)+trackRows
                                            SearchFilter.ARTISTS -> listOf(artistRow)
                                            SearchFilter.ALBUMS -> listOf(albumRow)
                                            SearchFilter.SONGS -> trackRows
                                            SearchFilter.PLAYLISTS -> listOf(playlistRow)
                                            else -> emptyList()
                                        }
                                        SearchScreen(
                                            query=searchText.value,onQueryChange={searchText.value=it;committed.value=false},
                                            filter=filter,currentSong=null,isPlaying=false,
                                            onFilterChange={selectedFilter.value=it},
                                            results=null,loadingMore=false,onLoadMore={},listState=rememberLazyListState(),
                                            scrollResetTrigger=filter.ordinal,focusRequested=false,onFocusHandled={},
                                            onSongClick={_,_->},onSongLongPress={},onSongSwipe={},
                                            onTopResultPlay={},onTopResultPlaylist={},onBrowseClick={},
                                            history=emptyList(),suggestions=emptyList(),typeaheadResults=emptyList(),
                                            onSubmit={committed.value=true},onSuggestionClick={},onHistoryClick={},onHistoryRemove={},onHistoryClear={},
                                            contentPadding=PaddingValues(bottom=24.dp+bottom),topPadding=topBarContentPadding(),showField=false,
                                            searchingCanonical=origin.intValue==0,searchCommitted=committed.value,
                                            appleResultTabs=true,verifiedPublicCatalog=origin.intValue==0,
                                            searchingLibrary=origin.intValue==1,
                                            libraryResults=if(origin.intValue==1)UiState.Success(listOf(localSong))else null,
                                            sourceSwitcher={
                                                AppleSearchOriginTabs(listOf("Catálogo","Local"),origin.intValue,
                                                    onSelect={origin.intValue=it})
                                            },
                                            nativeCatalogSupplement=NativeCatalogSearchSupplement(
                                                rows=rows,hasMore=false,loading=false,onOpen={opened+=it},onLoadMore={},
                                            ),
                                        )
                                        FrostedTopBar(title="Buscar",scrolled=false,transparentBackdrop=true,
                                            artworkPageChrome=true,showActions=false,
                                            rootActionsOffset=HomeFloatingActionRestOffset,
                                            accessory={
                                                SearchField(query=searchText.value,
                                                    onQueryChange={searchText.value=it;committed.value=false},
                                                    onSubmit={committed.value=true},appleSearchChrome=true,
                                                    onBack={searchText.value="";committed.value=false})
                                            })
                                    }
                                }
                            }
                            if(page.intValue in 0..4 && expansion.value != null) {
                            val expanded = checkNotNull(expansion.value)
                            FrostedTopBar(title=localizeShelfTitle(expanded.title),scrolled=true,
                                expandedShelfTitle=com.music.aria.expandedShelfOwnsToolbar(true,expanded.role,false,false),
                                transparentBackdrop=true,artworkPageChrome=true,categoryBackButton=true,
                                backButtonOffset=nativeTopBarBackOffset(), showActions=false,
                                onBack={ expansion.value=null })
                        }
                        if(hostChrome.value) {
                                val haze=remember { HazeState() }
                                // Real root route actions and page insets, in the same overlay as persistent chrome.
                                if((page.intValue in 0..5 || page.intValue==8) && expansion.value==null) {
                                    FrostedTopBar(title="",scrolled=false,transparentBackdrop=true,artworkPageChrome=true,
                                        rootActionsOffset=nativeTopBarActionsOffset(page.intValue in 0..4,HomeFloatingActionRestOffset),
                                        separateActions=page.intValue==5||page.intValue==8,
                                        actions={
                                            if(page.intValue in 0..4) TopBarAccountButton(account=null,onClick={},
                                                hostedExpanded=false,onShowHostedMenu={opened+="home-options"})
                                            else AppleLibraryRoundToolbarActions(hazeState=haze,
                                                showCreate=page.intValue==8,onCreate={opened+="create-playlist"},
                                                showCategoryFilters=false,unifiedControls=libraryControls,showPlaylistFilters=false,
                                                onPlaylistFilters={},showDownloadFilters=false,onDownloadFilters={},onDownloadAnchor={},
                                                exploreRoot=page.intValue==5,rootExpanded=false,
                                                onRootOpen={opened+="root-options:"+page.intValue},onRootAnchor={})
                                        })
                                }
                                BottomFadeScrim(Modifier.align(Alignment.BottomCenter),withMiniPlayer=miniVisible.value)
                                val tabs=listOf(BottomTab("Início",AriaIcons.Home),BottomTab("Explorar",AriaIcons.TabExplore),
                                    BottomTab("Biblioteca",AriaIcons.TabLibrary),BottomTab("Buscar",AriaIcons.TabSearch))
                                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                                    if(miniVisible.value) {
                                        AppleMusicMiniPlayer(song=localSong,isPlaying=false,isLoading=false,hazeState=haze,
                                            onPlayPause={opened+="fixture-mini-play"},onNext={opened+="fixture-mini-next"},
                                            onPrevious={},onExpand={opened+="fixture-mini-expand"})
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    AppleMusicBottomBar(tabs,selectedIndex=when(page.intValue) {
                                        5,7->1;8->2;6->3;else->0
                                    },onTabSelected={ page.intValue=when(it){0->0;1->5;2->8;else->6} },hazeState=haze)
                                }
                            }
                            }
                        }
                    }
                }
            }
            val homeTags=listOf(
                "native-home-hero-vertical",
                "native-home-hero-horizontal",
                "native-home-rail-STANDARD",
                "native-home-rail-PLAYLIST_COLUMNS",
                "native-home-rail-FEATURED_RELEASES",
            )
            val homeNames=listOf("vertical-recent","horizontal-tracks","square-artists","playlist-columns","featured-essential")
            for(i in 0..4) {
                ui.runOnIdle { page.intValue=i }
                ui.onNodeWithText("Início").assertExists()
                ui.onAllNodesWithTag(homeTags[i],useUnmergedTree=true).onFirst().assertExists()
                if(i==1) ui.onNodeWithTag("native-home-rail-TRACK_COLUMNS",useUnmergedTree=true).assertExists()
                if(i==4) ui.onNodeWithTag("native-home-rail-ESSENTIAL_LIST",useUnmergedTree=true).assertExists()
                save("$prefix-home-"+homeNames[i],dark)
                if (i==0) {
                    ui.onAllNodesWithTag("home-recent-square-card",useUnmergedTree=true).onFirst().assertExists()
                    ui.onNodeWithText("Recentes").assertHasClickAction().performClick()
                    ui.onNodeWithTag("native-recents-expanded").assertExists()
                    ui.onAllNodesWithTag("home-recent-square-card",useUnmergedTree=true).assertCountEquals(0)
                    ui.onNodeWithText("Passagem").assertExists()
                    ui.onNodeWithText("Horizonte").assertExists()
                    ui.onNodeWithText("Entre as folhas").assertExists()
                    ui.onNodeWithTag("native-shelf-centered-title").assertTextEquals("Recentes")
                    ui.onAllNodesWithText("Recentes").assertCountEquals(1)
                    save("$prefix-home-recents-expanded",dark)
                    ui.onNodeWithText("Passagem").performClick()
                    ui.runOnIdle {
                        check(opened.last()=="Passagem")
                        check(expansion.value?.recentListening==true)
                    }
                    ui.onNodeWithTag("apple-category-back-button").performClick()
                    ui.onNodeWithTag("native-shelf-centered-title").assertDoesNotExist()
                    ui.onAllNodesWithTag("home-recent-square-card",useUnmergedTree=true).onFirst().assertExists()
                }
            }
            ui.runOnIdle { page.intValue=5 }
            ui.onNodeWithText("Jazz").assertExists()
            save("$prefix-explore",dark)
            ui.onNodeWithText("Jazz").performClick()
            ui.runOnIdle { check(opened.last()=="genre:jazz") }
            ui.onNodeWithText("Jazz").assertExists()
            save("$prefix-genre-jazz",dark)
            ui.runOnIdle { genreScope.launch { genreList.scrollToItem(genreShelves.size+1) } }
            ui.waitForIdle()
            ui.onNodeWithText("Subgêneros").assertHasClickAction()
            ui.onAllNodesWithTag("native-explore-genre-card",useUnmergedTree=true).onFirst().assertExists()
            save("$prefix-genre-relations",dark)
            ui.onNodeWithText("Subgêneros").performClick()
            ui.onNodeWithText("Bebop").assertExists()
            ui.onNodeWithTag("native-shelf-centered-title").assertDoesNotExist()
            save("$prefix-genre-relations-expanded",dark)
            ui.onNodeWithText("Bebop").performClick()
            ui.runOnIdle { check(opened.last()=="genre:bebop");check(expansion.value==null) }
            ui.onNodeWithText("Bebop").assertExists()
            save("$prefix-subgenre-bebop",dark)
            ui.runOnIdle { genreNavigation.back();check(genreNavigation.current?.tag=="jazz");page.intValue=6 }
            ui.onNodeWithTag("apple-search-field").assertHeightIsEqualTo(56.dp)
                .assertLeftPositionInRootIsEqualTo(20.dp)
            ui.onNodeWithTag("apple-search-back").assertHeightIsEqualTo(48.dp)
            ui.onAllNodesWithText("Lumina",substring=false).onFirst().assertExists()
            ui.onAllNodesWithTag("native-search-result-row").onFirst().assertHeightIsEqualTo(76.dp)
            ui.onAllNodesWithTag("native-detail-track-artwork",useUnmergedTree=true).onFirst().assertWidthIsEqualTo(56.dp)
            ui.onNodeWithTag("apple-selected-result-indicator",useUnmergedTree=true).assertExists()
            save("$prefix-search",dark)
            ui.onNodeWithText("Mar aberto").performClick()
            ui.runOnIdle { check(opened.last()=="fixture:recording:0") }
            for((filter,title) in listOf(
                SearchFilter.ARTISTS to "Lumina",
                SearchFilter.ALBUMS to "Águas calmas",
                SearchFilter.SONGS to "Mar aberto",
                SearchFilter.PLAYLISTS to "Jazz essencial",
            )) {
                ui.onNodeWithTag("native-search-filter-${filter.name}").performScrollTo().performClick().assertIsSelected()
                ui.onAllNodesWithText(title).onFirst().assertExists()
                ui.onNodeWithTag("apple-selected-result-indicator",useUnmergedTree=true).assertExists()
                save("$prefix-search-${filter.name.lowercase(java.util.Locale.ROOT)}",dark)
                if(filter==SearchFilter.PLAYLISTS) {
                    ui.onNodeWithText(title).performClick()
                    ui.runOnIdle { check(opened.last()=="fixture:playlist") }
                }
            }
            ui.runOnIdle { searchEmpty.value=true }
            ui.onNodeWithText("Nenhum resultado encontrado no catálogo.").assertExists()
            ui.onNodeWithTag("native-search-filter-PLAYLISTS").assertIsSelected()
            save("$prefix-search-empty",dark)
            ui.runOnIdle { selectedFilter.value=SearchFilter.ALL;searchEmpty.value=false;committed.value=false }
            ui.onNodeWithTag("native-search-origin-0").assertIsSelected()
            ui.onNodeWithTag("apple-selected-result-indicator",useUnmergedTree=true).assertDoesNotExist()
            save("$prefix-search-editing",dark)
            ui.onNodeWithTag("native-search-origin-1").performClick().assertIsSelected()
            ui.onNodeWithText("Brisa local").assertExists()
            ui.onNodeWithTag("native-local-search-result-row").assertHeightIsEqualTo(76.dp)
            ui.onNodeWithTag("native-detail-track-artwork",useUnmergedTree=true).assertWidthIsEqualTo(56.dp)
                .assertLeftPositionInRootIsEqualTo(20.dp)
            ui.onNodeWithTag("native-local-search-row-divider",useUnmergedTree=true).assertExists()
            ui.onNodeWithTag("apple-selected-result-indicator",useUnmergedTree=true).assertDoesNotExist()
            save("$prefix-search-local",dark)
            // Mount the persistent chrome on actual roots; use all four real
            // tab callbacks, no invented Radio destination or actual audio.
            ui.runOnIdle {
                AppSettings.reduceDynamicBlur.value=true
                AppSettings.reduceAnimation.value=true
                hostChrome.value=true;page.intValue=0
            }
            ui.onNodeWithTag("native-bottom-navigation").assertHeightIsEqualTo(62.dp)
                .assertLeftPositionInRootIsEqualTo(20.dp)
            ui.onNodeWithTag("native-bottom-tab-2").assertIsNotEnabled()
            ui.onNodeWithTag("native-bottom-tab-0").assertIsSelected()
            ui.onNodeWithTag("apple-global-more-options").assertWidthIsEqualTo(40.dp).performClick()
            ui.runOnIdle { check(opened.last()=="home-options") }
            val homeTitleBounds=ui.onNodeWithTag("home-title").fetchSemanticsNode().boundsInRoot
            val homeActionBounds=ui.onNodeWithTag("apple-global-more-options").fetchSemanticsNode().boundsInRoot
            check(homeTitleBounds.right<=homeActionBounds.left) { "Root title overlaps global overflow" }
            save("$prefix-host-home",dark)
            ui.onNodeWithTag("native-bottom-tab-1").performClick().assertIsSelected()
            ui.onNodeWithText("Jazz").assertExists()
            ui.onNodeWithContentDescription("Mais opções de Explorar").performClick()
            ui.runOnIdle {check(opened.last()=="root-options:5")}
            save("$prefix-host-explore",dark)
            ui.onNodeWithTag("native-bottom-tab-3").performClick().assertIsSelected()
            ui.onNodeWithText("Playlists").assertExists()
            ui.onNodeWithContentDescription("Criar playlist").performClick()
            ui.runOnIdle {check(opened.last()=="create-playlist")}
            save("$prefix-host-library",dark)
            ui.onNodeWithTag("native-bottom-tab-4").performClick().assertIsSelected()
            ui.onNodeWithTag("apple-search-field").assertExists()
            save("$prefix-host-search",dark)
            ui.runOnIdle { miniVisible.value=true }
            ui.onNodeWithTag("native-mini-player-chrome").assertHeightIsEqualTo(48.dp)
                .assertLeftPositionInRootIsEqualTo(20.dp)
            save("$prefix-host-mini",dark)
        } finally {
            AppSettings.reduceDynamicBlur.value=previousBlur
            AppSettings.reduceAnimation.value=previousMotion
            prior?.let(AppUi::install)
            previousPlayerHost?.let(PlayerPlatform::install)
        }
    }
}
