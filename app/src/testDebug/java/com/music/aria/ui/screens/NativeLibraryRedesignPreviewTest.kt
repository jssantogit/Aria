package com.music.aria.ui.screens

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.view.View
import androidx.room.Room
import java.util.concurrent.Executors
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.music.aria.R
import com.music.aria.AppleLibraryRoundToolbarActions
import com.music.aria.CanonicalPlaylistToolbarActions
import com.music.aria.UnifiedLibraryUiControls
import com.music.aria.nativeTopBarActionsOffset
import com.music.aria.nativeTopBarBackOffset
import com.music.aria.ui.components.FrostedTopBar
import com.music.aria.ui.components.topBarContentPadding
import dev.chrisbanes.haze.HazeState
import com.music.aria.data.listening.CanonicalSmartFilterContext
import com.music.aria.data.listening.CanonicalStaticPlaylistRepository
import com.music.aria.data.listening.SavedCanonicalStaticPlaylist
import com.music.aria.data.listening.SmartPlaylistDefinitionDatabase
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.CanonicalBrowseTrack
import com.music.aria.data.catalog.CanonicalBrowseMediaAsset
import com.music.aria.data.catalog.ReleaseEntity
import com.music.aria.data.catalog.provider.opensubsonic.*
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.settings.LocalMusicSort
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import com.music.aria.data.model.*
import com.music.aria.data.settings.LibrarySort
import com.music.aria.data.settings.LibraryViewType
import com.music.aria.download.DownloadProgress
import com.music.aria.download.DownloadSession
import com.music.aria.ui.AppUi
import com.music.aria.ui.AppUiHost
import com.music.aria.ui.LocalReduceAnimations
import com.music.aria.ui.components.DownloadManagerContent
import com.music.aria.ui.components.NativeSettingsToggle
import com.music.aria.ui.components.SearchField
import com.music.aria.ui.theme.AriaTheme
import com.music.aria.ui.theme.themeArtworkPalette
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

/** Real Library, settings, server form and download-manager components. Offline fixtures only. */
@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34],qualifiers="pt-rBR-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class)
class NativeLibraryRedesignPreviewTest {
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
        val file=File(RuntimeEnvironment.getApplication().cacheDir,"m3-library-fixture-$i.png")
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
        // CanonicalUnifiedArtwork accepts verified local file:// or content:// URIs.
        // java.io.File.toURI() emits file:/, which intentionally hits its placeholder.
        return android.net.Uri.fromFile(file).toString()
    }



    private fun save(name:String) {
        ui.waitForIdle()
        // Compose idle does not mean Coil finished loading the local PNG.
        // Check a painted blue/teal cover before accepting these populated
        // category snapshots, rather than silently capturing placeholders.
        if(name.contains("-library-") && !name.endsWith("-playlist-empty") &&
            !name.endsWith("-offline")) {
            ui.waitUntil(10000) {
                ui.runOnIdle {
                    val probe=Bitmap.createBitmap(host.width,host.height,Bitmap.Config.ARGB_8888)
                    host.draw(Canvas(probe))
                    var coolPixels=0
                    for(y in probe.height/6 until probe.height*9/10 step 12)
                        for(x in probe.width/20 until probe.width*19/20 step 12) {
                            val c=probe.getPixel(x,y)
                            val r=android.graphics.Color.red(c)
                            val g=android.graphics.Color.green(c)
                            val b=android.graphics.Color.blue(c)
                            if(b>r+15 && g>r+10 && b>45)coolPixels++
                        }
                    probe.recycle()
                    coolPixels>12
                }
            }
        }
        val target=File("build/library-redesign-preview/$name.png")
        checkNotNull(target.parentFile).mkdirs()
        val bitmap=ui.runOnIdle {
            check(host.isLaidOut && host.width>0 && host.height>0)
            Bitmap.createBitmap(host.width,host.height,Bitmap.Config.ARGB_8888).also { host.draw(Canvas(it)) }
        }
        val colors=mutableSetOf<Int>()
        for(y in 0 until bitmap.height step 8) for(x in 0 until bitmap.width step 8) colors.add(bitmap.getPixel(x,y))
        check(colors.size>16) { "Empty capture: $name" }
        target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }

    @Test fun darkLibraryAndSettings() = screens(true)
    @Test @Config(qualifiers="pt-rBR-w360dp-h800dp-xxhdpi")
    fun lightLibraryAndSettings() = screens(false)

    private fun screens(dark:Boolean) {
        primeNativeArtworkDecoder()
        val prior=AppUi.hostOrNull
        AppUi.install(object:AppUiHost {
            override val swipeToPlayNext=MutableStateFlow(false)
            override val homeRecentsViewType=MutableStateFlow(LibraryViewType.GRID)
            override fun setHomeRecentsViewType(value:LibraryViewType){ homeRecentsViewType.value=value }
            override val pinnedPlaylists=MutableStateFlow(emptyList<String>())
            override val librarySort=MutableStateFlow(LibrarySort.DEFAULT)
            @Composable override fun downloadedIds():Set<String> = emptySet()
        })
        val covers=names.indices.map(::artwork)
        val rows=names.mapIndexed { i,n->V2DisplayRow(id="fixture-$i",title=n,artist="Lumina",localArtworkUri=covers[i]) }
        val progress=listOf(DownloadProgress.Running(.42f),DownloadProgress.Queued,DownloadProgress.Done,
            DownloadProgress.Failed("Conexão interrompida"))
        val downloads=progress.mapIndexed { i,p->DownloadSession.Item(
            "fixture-download-$i",Song("fixture-download-$i",names[i],"Lumina",covers[i]),
            p,"Horizontes",i.toLong(),
        ) }
        val page=mutableIntStateOf(0)
        val selectedPlaylist=mutableStateOf<LibraryPlaylistCard?>(null)
        val detailRows=mutableStateOf<List<V2DisplayRow>?>(null)
        val playlistCount=mutableIntStateOf(-1)
        val orderedFixtureIds=listOf(2,0,1).map { "fixture-recording-$it" }
        val checked=mutableStateOf(true)
        val calls=mutableListOf<String>()
        val controls=UnifiedLibraryUiControls()
        val prefix=if(dark)"dark" else "light"
        val context=RuntimeEnvironment.getApplication()
        val tracks=names.mapIndexed { i,n->CanonicalBrowseTrack("fixture-recording-$i",n,"Lumina",180000L,covers[i],
            listOf(CanonicalBrowseMediaAsset("fixture-asset-$i","local-mediastore"))) }
        val albums=names.mapIndexed { i,n->ReleaseEntity("fixture-album-$i",n,"Lumina",covers[i]) }
        val artistNames=listOf("Lumina","Aurora","Horizonte","Sol da manhã","Nuvens","Brisa")
        val artists=artistNames.mapIndexed { i,n->CanonicalSelectedEntity("fixture-artist-$i",n) }
        val artMap=albums.mapIndexed { i,e->e.id to tracks[i] }.toMap()+
            artists.mapIndexed { i,e->e.id to tracks[i] }.toMap()
        val loader=OpenSubsonicArtworkLoader(
            OpenSubsonicArtworkAccess(OpenSubsonicArtworkAssetStore { error("Remote artwork not allowed in fixture") },
                OpenSubsonicAccountRepository(
                    object:OpenSubsonicAccountPersistence {
                        override fun read():OpenSubsonicAccountRecord?=error("Unexpected account access")
                        override fun write(record:OpenSubsonicAccountRecord):Unit=error("Unexpected account access")
                        override fun clear():Unit=error("Unexpected account access")
                    },
                    object:OpenSubsonicCredentialStore {
                        override fun read(accountId:String):String?=error("Unexpected credential access")
                        override fun write(accountId:String,credential:String):Unit=error("Unexpected credential access")
                        override fun clear(accountId:String):Unit=error("Unexpected credential access")
                    }
                )),
            OpenSubsonicArtworkTransport { _,_->error("No network in fixture") },
            object:OpenSubsonicArtworkCache {
                override suspend fun read(cacheKey:String):ByteArray?=error("Unexpected remote cache")
                override suspend fun write(cacheKey:String,bytes:ByteArray):Unit=error("Unexpected remote cache")
            }
        )
        // Real local Room playlist store, with no provider/account or audio.
        // Isolate both themes and their invalidation/observer executors.
        // The actual repository, Room Flow and production screen are unchanged.
        val playlistExecutor=Executors.newFixedThreadPool(2)
        val playlistDatabase=Room.inMemoryDatabaseBuilder(context,SmartPlaylistDefinitionDatabase::class.java)
            .setQueryExecutor(playlistExecutor).setTransactionExecutor(playlistExecutor).build()
        val playlistRepo=CanonicalStaticPlaylistRepository(playlistDatabase.staticPlaylistDao())
        val catalog=CanonicalCatalogDatabase.get(context).catalogDao()
        val oldBlur=AppSettings.reduceDynamicBlur.value
        val oldMotion=AppSettings.reduceAnimation.value
        AppSettings.reduceDynamicBlur.value=true
        AppSettings.reduceAnimation.value=true
        runBlocking(Dispatchers.IO) {
            // Isolated Robolectric Room data. No actual audio file or playback.
            for(i in 0..2) {
                catalog.upsertRecording(RecordingEntity("fixture-recording-$i",names[i],"Lumina",180000L))
                catalog.upsertMediaAsset(MediaAssetEntity(
                    id="fixture-asset-$i",recordingId="fixture-recording-$i",
                    provider="local-mediastore",sourceKey="fixture-source-$i",
                    uri="content://media/external/audio/media/"+(910000+i),
                    path=null,dateAddedSeconds=null,dateModifiedSeconds=null,artworkUri=covers[i]))
            }
            playlistRepo.save(SavedCanonicalStaticPlaylist("fixture-playlist-a","Noite de jazz",orderedFixtureIds,
                sourceProviderKey="local-mediastore"))
            playlistRepo.save(SavedCanonicalStaticPlaylist("fixture-playlist-b","Horizontes",emptyList(),
                sourceProviderKey="local-mediastore"))
            check(playlistRepo.list().map { it.id }.toSet()==setOf("fixture-playlist-a","fixture-playlist-b"))
            check(canonicalNormalPlaylistSelectedRows(context,orderedFixtureIds,"local-mediastore").map { it.title }
                == listOf(names[2],names[0],names[1]))
        }
        try {
            ui.setContent {
                host=LocalView.current
                AriaTheme(darkTheme=dark) {
                    CompositionLocalProvider(LocalReduceAnimations provides true) {
                        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background,
                            contentColor=MaterialTheme.colorScheme.onBackground) {
                            key(page.intValue) {
                                Box(Modifier.fillMaxSize()) {
                                when(page.intValue) {
                                    0 -> {
                                        val links=libraryNavigationLinks(
                                            LibraryCategoryLabels("Playlists","Artistas","Álbuns","Músicas"),
                                            listOf(LibraryLink(ShelfItem("Downloads","",null,null,"local:downloads"),Icons.Rounded.Download)),
                                            onOpenPlaylists={calls+="playlists";page.intValue=14},
                                            onOpenLocalCategory={calls+="category:"+it.name;page.intValue=when(it) {
                                                LocalFolderTab.SONGS->2
                                                LocalFolderTab.ALBUMS->1
                                                LocalFolderTab.ARTISTS->10
                                            }},
                                        )
                                        LibraryScreen(signedIn=false,
                                            state=UiState.Success(LibraryPage(emptyList(),emptyList(),emptyList())),
                                            listState=rememberLazyListState(),onShelfItemClick={calls+=it.browseId.orEmpty()},
                                            onShelfItemLongPress={},onNewPlaylist={},onShowAll={},replay={},onSignIn={},
                                            onRetry={},refreshing=false,onRefresh={},pullState=rememberPullToRefreshState(),
                                            contentPadding=PaddingValues(top=topBarContentPadding()),links=links,deviceItems=emptyList(),
                                            navigationHome=true,localAdditions={
                                                CanonicalRecentAdditionsShelf(rows,onPlayTrack={calls+="recent:"+it},onSeeAll={calls+="recent-all"})
                                            },
                                        )
                                    }
                                    1,2,10,11,12,13 -> {
                                        var q by remember { mutableStateOf("") }
                                        val category=when(page.intValue) {
                                            1,12 -> CanonicalSmartFilterContext.ALBUMS
                                            10,11 -> CanonicalSmartFilterContext.ARTISTS
                                            else -> CanonicalSmartFilterContext.SONGS
                                        }
                                        val title=when(category) {
                                            CanonicalSmartFilterContext.ALBUMS -> "Álbuns"
                                            CanonicalSmartFilterContext.ARTISTS -> "Artistas"
                                            CanonicalSmartFilterContext.SONGS -> "Músicas"
                                        }
                                        val actualTracks=tracks.filter{it.title.contains(q,true)}
                                        val entity=if(category==CanonicalSmartFilterContext.ARTISTS)
                                            CanonicalEntityBrowseState.Artists(artists.filter{it.name.contains(q,true)})
                                        else CanonicalEntityBrowseState.Albums(albums.filter{it.title.contains(q,true)})
                                        NativeUnifiedLibraryBody(
                                            title=title,selectedContext=category,tracks=actualTracks,
                                            filteredState=CanonicalSongFilterState.Ready(actualTracks),entityState=entity,
                                            artworkLoader=loader,query=q,onQueryChange={q=it},searching=false,
                                            viewType=if(page.intValue in listOf(1,11,13))LibraryViewType.GRID else LibraryViewType.LIST,
                                            sort=LocalMusicSort.TITLE_ASC,sortDates=emptyMap(),entityArtworkById=artMap,entityRatings=emptyMap(),
                                            onTrackPlay={calls+="track:"+it.recordingId},onTrackEditRating={},onTrackOptions={},
                                            onAlbumOptions={},onArtistOptions={},selectedItems=emptyList(),canLongPressSelect=true,
                                            onToggleSelection={},onPlayAll={_,shuffle->calls+=if(shuffle)"shuffle" else "play"},
                                            onEntitySelect={calls+="entity:"+it.id})
                                    }
                                    14 -> {
                                        var q by remember { mutableStateOf("") }
                                        UnifiedPlaylistLibraryShelf(
                                            normalPlaylists=emptyList(),onNewSmartPlaylist={calls+="create"},
                                            onOpenSmartPlaylist={},onOpenCanonicalNormalPlaylist={calls+="open-normal:$it"},
                                            onAddSongsToCanonicalNormalPlaylist={calls+="add-songs:$it"},
                                            onLegacyPlay={_,_,_->error("Unexpected legacy play")},onLegacyShuffle={_,_->},
                                            onLegacyQueue={},onLegacyNext={},onLegacySongMenu={},onLegacySongSwipe={},
                                            onSmartAction={_,_->},onCanonicalNormalAction={id,intent->calls+="playlist-action:$id:$intent"},
                                            onSmartShuffle={},onCanonicalNormalShuffle={},
                                            onSmartTrackAction={_,_,_,_->},onCanonicalNormalTrackAction={id,recording,intent,_->calls+="playlist-track:$id:$recording:$intent"},
                                            contentPadding=PaddingValues(top=topBarContentPadding(),bottom=112.dp),
                                            query=q,onQueryChange={q=it},onResetFilters={q=""},
                                            selectedCard=selectedPlaylist.value,
                                            definitionDatabase=playlistDatabase,onPlaylistCountChange={playlistCount.intValue=it},
                                            onDetailRowsReady={detailRows.value=it},
                                            onSelectedCardChange={detailRows.value=null;selectedPlaylist.value=it;calls+="playlist:"+it?.id.orEmpty()})
                                    }
                                    3 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                        Text("Ajustes",style=MaterialTheme.typography.headlineLarge,color=MaterialTheme.colorScheme.onBackground,
                                            modifier=Modifier.padding(horizontal=20.dp,vertical=12.dp))
                                        SearchField(query="",onQueryChange={},onSubmit={},placeholder="Buscar nos ajustes",
                                            modifier=Modifier.padding(horizontal=20.dp))
                                        SettingsHome(onSelect={calls+="settings:"+it.name})
                                    }
                                    4 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                        MusicExperienceHeader("Servidores próprios",onBack={calls+="back"})
                                        SettingsGroupSurface(modifier=Modifier.padding(horizontal=16.dp)) {
                                            ProviderRemoteLibraryRow(ProviderRemoteLibraryTarget.WEBDAV,1,true,checked.value,
                                                onToggle={checked.value=it;calls+="webdav:"+it},showNumber=false,onOpen={calls+="webdav-open"})
                                            androidx.compose.material3.HorizontalDivider(Modifier.padding(start=16.dp),thickness=.5.dp)
                                            ProviderRemoteLibraryRow(ProviderRemoteLibraryTarget.SMB,2,false,showNumber=false,onOpen={calls+="smb-open"})
                                            androidx.compose.material3.HorizontalDivider(Modifier.padding(start=16.dp),thickness=.5.dp)
                                            ProviderRemoteLibraryRow(ProviderRemoteLibraryTarget.OPEN_SUBSONIC,3,false,showNumber=false,onOpen={calls+="navidrome-open"})
                                        }
                                    }
                                    5 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                        MusicExperienceHeader("WebDAV",onBack={calls+="back"})
                                        ProviderRemoteServerInlineForm(ProviderRemoteLibraryTarget.WEBDAV)
                                    }
                                    6,7 -> Box(Modifier.fillMaxSize(),
                                        contentAlignment=androidx.compose.ui.Alignment.BottomCenter) {
                                        Column(Modifier.fillMaxSize().padding(horizontal=20.dp,vertical=24.dp)) {
                                            Text("Biblioteca",style=MaterialTheme.typography.headlineLarge,
                                                color=MaterialTheme.colorScheme.onBackground)
                                            Spacer(Modifier.height(12.dp))
                                            for(i in names.indices) NativeArtistInformationalTrackRow(
                                                title=names[i],subtitle="Lumina",palette=themeArtworkPalette(),
                                                leading={com.music.aria.ui.components.NativeDetailTrackArtwork {
                                                    Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(Color(palette[i]),Color(0xFF111820)))))
                                                }},onClick={})
                                        }
                                        Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.onBackground.copy(alpha=.32f)))
                                        DownloadManagerContent(
                                            DownloadSession.State(if(page.intValue==6)downloads else downloads.filter{it.progress.settled}),
                                            onCancel={calls+="cancel:"+it.videoId},onRetry={calls+="retry:"+it.videoId},
                                            onClear={calls+="clear"},onDismiss={calls+="dismiss"},
                                            artworkModel={it.thumbnailUrl},
                                        )
                                    }
                                    9 -> Column(Modifier.fillMaxSize()) {
                                        var q by remember { mutableStateOf("") }
                                        var tab by remember { mutableStateOf(LocalFolderTab.SONGS) }
                                        NativeUnifiedLibraryCategoryHeader("Downloads",CanonicalSmartFilterContext.SONGS,q,{q=it},
                                            searching=false,palette=themeArtworkPalette(),hasPlayableTracks=true,
                                            onPlayAll={calls+=if(it)"offline-shuffle" else "offline-play"})
                                        NativeDownloadsCategoryTabs(tab){tab=it;calls+="offline-tab:"+it.name}
                                        for(i in names.indices) NativeArtistInformationalTrackRow(
                                            title=names[i],subtitle="Lumina",palette=themeArtworkPalette(),
                                            leading={com.music.aria.ui.components.NativeDetailTrackArtwork {
                                                Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(Color(palette[i]),Color(0xFF111820)))))
                                            }},
                                            onClick={calls+="offline-track:$i"},modifier=Modifier.padding(horizontal=20.dp),
                                        )
                                    }
                                    else -> Column(Modifier.fillMaxSize()) {
                                        MusicExperienceHeader("Ajustes",onBack={})
                                        SettingsGroup(header="Biblioteca e downloads") {
                                            SettingsRow(title="Somente Wi-Fi",reserveIconSpace=false,minHeight=66.dp,
                                                trailing={NativeSettingsToggle(checked.value,{checked.value=it;calls+="toggle:"+it},
                                                    modifier=Modifier.testTag("settings-toggle-checked"))})
                                            RowDivider(startInset=ROW_INSET)
                                            SettingsRow(title="Exportar downloads",reserveIconSpace=false,minHeight=66.dp,
                                                trailing={NativeSettingsToggle(false,{},enabled=false,
                                                    modifier=Modifier.testTag("settings-toggle-disabled"))})
                                        }
                                    }
                                }
                                if(page.intValue in listOf(0,1,2,9,10,11,12,13,14)) {
                                    val haze=remember{HazeState()}
                                    FrostedTopBar(title="",scrolled=false,transparentBackdrop=true,artworkPageChrome=true,
                                        onBack=if(page.intValue==0)null else ({calls+="library-back";if(selectedPlaylist.value!=null) {
                                            selectedPlaylist.value=null;detailRows.value=null
                                        } else page.intValue=0}),
                                        separateActions=selectedPlaylist.value==null,categoryBackButton=page.intValue!=0&&selectedPlaylist.value==null,
                                        rootActionsOffset=nativeTopBarActionsOffset(false,0.dp),
                                        backButtonOffset=nativeTopBarBackOffset(),
                                        actions={
                                            if(selectedPlaylist.value!=null) {
                                                CanonicalPlaylistToolbarActions(hasDetail=true,showCreate=false,
                                                    ratingTarget=canonicalOwnedPlaylistRatingTarget(selectedPlaylist.value!!.id),
                                                    searching=false,onCreate={},onSearch={calls+="playlist-search"},
                                                    onSortOrFilter={calls+="playlist-sort"},onOverflow={calls+="playlist-options"})
                                            } else AppleLibraryRoundToolbarActions(
                                                hazeState=haze,showCreate=page.intValue==0||page.intValue==14,onCreate={calls+="create"},
                                                showCategoryFilters=page.intValue in listOf(1,2,10,11,12,13),unifiedControls=controls,
                                                showPlaylistFilters=page.intValue==14,onPlaylistFilters={calls+="playlist-filter"},
                                                showDownloadFilters=page.intValue==9,onDownloadFilters={calls+="offline-filter"},
                                                onDownloadAnchor={},exploreRoot=false,rootExpanded=false,
                                                onRootOpen={calls+="options"},onRootAnchor={},
                                            )
                                        })
                                }
                                }
                            }
                        }
                    }
                }
            }
            ui.onAllNodesWithTag("native-library-category-row",useUnmergedTree=true).assertCountEquals(5)
            ui.onNodeWithContentDescription("Criar playlist").assertExists()
            save("$prefix-library-landing")
            ui.onNodeWithText("Álbuns").performClick()
            ui.runOnIdle { check(calls.last()=="category:ALBUMS") }
            ui.onNodeWithTag("native-detail-search-field").assertHeightIsEqualTo(48.dp)
                .assertLeftPositionInRootIsEqualTo(20.dp)
            ui.onNodeWithTag("native-detail-search-glyph",useUnmergedTree=true).assertExists()
            ui.onNodeWithTag("canonical-library-category-play-actions").assertExists()
            save("$prefix-library-albums")
            ui.onNodeWithTag("native-unified-library-body").performScrollToNode(hasText("Mar aberto"))
            ui.onNodeWithText("Mar aberto").performClick()
            ui.runOnIdle { check(calls.last()=="entity:fixture-album-0");page.intValue=0 }
            ui.onNodeWithText("Músicas").performClick()
            ui.runOnIdle { check(calls.last()=="category:SONGS") }
            ui.onNodeWithTag("canonical-library-category-play-actions").assertExists()
            ui.onNodeWithContentDescription("Fonte do catálogo").performClick()
            ui.onNodeWithContentDescription("Filtros da biblioteca").performClick()
            ui.runOnIdle { check(controls.sourceMenuOpen && controls.sortMenuOpen) }
            save("$prefix-library-songs")
            ui.onNodeWithText(context.getString(R.string.play)).performClick()
            ui.runOnIdle { check(calls.last()=="play");page.intValue=0 }
            ui.onNodeWithText("Artistas").performClick()
            ui.runOnIdle {check(calls.last()=="category:ARTISTS")}
            ui.onNodeWithTag("canonical-library-category-play-actions").assertDoesNotExist()
            ui.onNodeWithText("Lumina").assertExists()
            save("$prefix-library-artists-list")
            ui.onNodeWithText("Lumina").performClick()
            ui.runOnIdle {check(calls.last()=="entity:fixture-artist-0");page.intValue=11}
            ui.onNodeWithTag("canonical-library-category-play-actions").assertDoesNotExist()
            ui.onAllNodesWithTag("native-library-card-title",useUnmergedTree=true).onFirst().assertExists()
            save("$prefix-library-artists-grid")
            ui.runOnIdle {page.intValue=12}
            save("$prefix-library-albums-list")
            ui.runOnIdle {page.intValue=13}
            save("$prefix-library-songs-grid")
            ui.runOnIdle {page.intValue=0}
            ui.onNodeWithText("Adições Recentes").performClick()
            ui.runOnIdle {check(calls.last()=="recent-all")}
            ui.onNodeWithText("Playlists").performClick()
            ui.runOnIdle {check(calls.last()=="playlists")}
            try {
                ui.waitUntil(15000) {
                    ui.runOnIdle { playlistCount.intValue == 2 } &&
                        ui.onAllNodesWithText("Noite de jazz").fetchSemanticsNodes().isNotEmpty()
                }
            } catch (failed: androidx.compose.ui.test.ComposeTimeoutException) {
                // Distinguish missing Room emission, error/empty state and offscreen layout.
                val observed=ui.runOnIdle {playlistCount.intValue}
                val persisted=runBlocking(Dispatchers.IO) { playlistRepo.list().map { it.id } }
                val semantics=ui.onRoot(useUnmergedTree=true).printToString()
                throw AssertionError("Playlist list timeout: count=$observed persisted=$persisted\n$semantics",failed)
            }
            ui.onNodeWithTag("native-detail-search-field").assertLeftPositionInRootIsEqualTo(20.dp)
            save("$prefix-library-playlists")
            ui.onNodeWithText("3 faixas").assertExists()
            ui.onNodeWithText("Noite de jazz").performClick()
            ui.runOnIdle {check(calls.last()=="playlist:normal:fixture-playlist-a")}
            ui.waitUntil(10000) { ui.runOnIdle { detailRows.value?.map{it.id}==orderedFixtureIds } }
            ui.onNodeWithTag("native-playlist-detail-frame").assertExists()
            ui.onNodeWithTag("native-compact-playlist-play-pill").assertIsEnabled()
            save("$prefix-library-playlist-detail")
            ui.onNodeWithTag("native-compact-playlist-play-pill").performClick()
            ui.runOnIdle {check(calls.last()=="playlist-action:fixture-playlist-a:PLAY_NOW")}
            ui.onNodeWithTag("native-playlist-detail-frame").performScrollToNode(hasText(names[2]))
            ui.onNodeWithText(names[2]).performClick()
            ui.runOnIdle {check(calls.last()=="playlist-track:fixture-playlist-a:fixture-recording-2:PLAY_NOW")}
            ui.onNodeWithTag("apple-toolbar-back-button").performClick()
            ui.onNodeWithText("Horizontes").performClick()
            ui.waitUntil(10000) { ui.runOnIdle { detailRows.value?.isEmpty()==true } }
            ui.onNodeWithTag("native-compact-playlist-play-pill").assertIsNotEnabled()
            ui.onNodeWithTag("native-playlist-detail-frame").performScrollToNode(hasText("Adicionar músicas"))
            save("$prefix-library-playlist-empty")
            ui.onNodeWithText("Adicionar músicas").performClick()
            ui.runOnIdle {check(calls.last()=="add-songs:fixture-playlist-b");selectedPlaylist.value=null;detailRows.value=null;page.intValue=3}
            save("$prefix-settings-home")
            ui.onNodeWithTag("settings-category-DOWNLOADS").performScrollTo().performClick()
            ui.runOnIdle { check(calls.last()=="settings:DOWNLOADS");page.intValue=4 }
            ui.onNodeWithText("Servidores próprios").assertExists()
            ui.onNodeWithText("Provedores").assertDoesNotExist()
            ui.onNodeWithText("Catálogo").assertDoesNotExist()
            save("$prefix-source-servers")
            ui.onNodeWithTag("providers-remote-switch-webdav").assertIsOn().performClick().assertIsOff()
            ui.onNodeWithTag("providers-remote-smb").performClick()
            ui.runOnIdle { check(calls.last()=="smb-open");page.intValue=5 }
            ui.onNodeWithTag("providers-inline-field-url-do-servidor").performTextInput("https://example.invalid/dav")
            ui.onNodeWithTag("providers-server-save").assertIsEnabled()
            save("$prefix-server-form")
            ui.runOnIdle { page.intValue=6 }
            ui.onNodeWithContentDescription("Fechar downloads").performClick()
            ui.runOnIdle { check(calls.last()=="dismiss") }
            save("$prefix-downloads-active")
            ui.onAllNodesWithContentDescription(context.getString(R.string.cancel)).onFirst().performClick()
            ui.onNodeWithContentDescription(context.getString(R.string.retry)).performClick()
            ui.runOnIdle { check(calls.contains("cancel:fixture-download-0") && calls.last()=="retry:fixture-download-3");page.intValue=7 }
            save("$prefix-downloads-settled")
            ui.onNodeWithText(context.getString(R.string.clear)).performClick()
            ui.runOnIdle { check(calls.last()=="clear");page.intValue=8 }
            val toggle=ui.onNodeWithTag("settings-toggle-checked")
            toggle.assertIsOff().performClick().assertIsOn()
            ui.onNodeWithTag("settings-toggle-disabled").assertIsNotEnabled()
            save("$prefix-settings-controls")
            ui.runOnIdle { page.intValue=9 }
            ui.onNodeWithTag("native-download-category-tabs").assertExists()
            ui.onNodeWithContentDescription("Filtros de Downloads").performClick()
            ui.runOnIdle { check(calls.last()=="offline-filter") }
            save("$prefix-library-offline")
            ui.onNodeWithText("Artistas").performClick()
            ui.runOnIdle { check(calls.last()=="offline-tab:ARTISTS") }
        } finally {
            runBlocking(Dispatchers.IO) {
                playlistRepo.remove("fixture-playlist-a");playlistRepo.remove("fixture-playlist-b")
                for(i in 0..2) catalog.deleteMediaAsset("local-mediastore","fixture-source-$i")
            }
            playlistDatabase.close()
            playlistExecutor.shutdown()
            AppSettings.reduceDynamicBlur.value=oldBlur
            AppSettings.reduceAnimation.value=oldMotion
            prior?.let(AppUi::install)
        }
    }
}
