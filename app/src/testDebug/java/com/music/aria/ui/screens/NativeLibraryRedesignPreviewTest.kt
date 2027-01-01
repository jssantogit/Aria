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
import com.music.aria.UnifiedLibraryUiControls
import com.music.aria.nativeTopBarActionsOffset
import com.music.aria.nativeTopBarBackOffset
import com.music.aria.ui.components.FrostedTopBar
import com.music.aria.ui.components.topBarContentPadding
import dev.chrisbanes.haze.HazeState
import com.music.aria.data.listening.CanonicalSmartFilterContext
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
        return file.toURI().toString()
    }



    private fun save(name:String) {
        ui.waitForIdle()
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
        val rows=names.mapIndexed { i,n->V2DisplayRow(id="fixture-$i",title=n,artist="Lumina") }
        val progress=listOf(DownloadProgress.Running(.42f),DownloadProgress.Queued,DownloadProgress.Done,
            DownloadProgress.Failed("Conexão interrompida"))
        val downloads=progress.mapIndexed { i,p->DownloadSession.Item(
            "fixture-download-$i",Song("fixture-download-$i",names[i],"Lumina",covers[i]),
            p,"Horizontes",i.toLong(),
        ) }
        val page=mutableIntStateOf(0)
        val checked=mutableStateOf(true)
        val calls=mutableListOf<String>()
        val controls=UnifiedLibraryUiControls()
        val prefix=if(dark)"dark" else "light"
        val context=RuntimeEnvironment.getApplication()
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
                                            onOpenPlaylists={calls+="playlists"},
                                            onOpenLocalCategory={calls+="category:"+it.name},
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
                                    1 -> Column(Modifier.fillMaxSize()) {
                                        var q by remember { mutableStateOf("") }
                                        NativeUnifiedLibraryCategoryHeader("Álbuns",CanonicalSmartFilterContext.ALBUMS,q,{q=it},
                                            searching=false,palette=themeArtworkPalette(),hasPlayableTracks=false,onPlayAll={})
                                        LazyVerticalGrid(columns=GridCells.Fixed(2),contentPadding=PaddingValues(horizontal=20.dp),
                                            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                            items(names.indices.filter{names[it].contains(q,true)}){i->
                                                NativeLibraryEntityCard(names[i],"Lumina",covers[i],false,onClick={calls+="album:$i"})
                                            }
                                        }
                                    }
                                    2 -> Column(Modifier.fillMaxSize()) {
                                        var q by remember { mutableStateOf("") }
                                        NativeUnifiedLibraryCategoryHeader("Músicas",CanonicalSmartFilterContext.SONGS,q,{q=it},
                                            searching=false,palette=themeArtworkPalette(),hasPlayableTracks=true,
                                            onPlayAll={calls+=if(it)"shuffle" else "play"})
                                        for(i in names.indices) NativeArtistInformationalTrackRow(
                                            title=names[i],subtitle="Lumina",palette=themeArtworkPalette(),
                                            leading={com.music.aria.ui.components.NativeDetailTrackArtwork {
                                                Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(Color(palette[i]),Color(0xFF111820)))))
                                            }},
                                            onClick={calls+="track:$i"},
                                            modifier=Modifier.padding(horizontal=20.dp),
                                        )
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
                                if(page.intValue in listOf(0,1,2,9)) {
                                    val haze=remember{HazeState()}
                                    FrostedTopBar(title="",scrolled=false,transparentBackdrop=true,artworkPageChrome=true,
                                        onBack=if(page.intValue==0)null else ({calls+="library-back"}),
                                        separateActions=true,categoryBackButton=page.intValue!=0,
                                        rootActionsOffset=nativeTopBarActionsOffset(false,0.dp),
                                        backButtonOffset=nativeTopBarBackOffset(),
                                        actions={
                                            AppleLibraryRoundToolbarActions(
                                                hazeState=haze,showCreate=page.intValue==0,onCreate={calls+="create"},
                                                showCategoryFilters=page.intValue==1||page.intValue==2,unifiedControls=controls,
                                                showPlaylistFilters=false,onPlaylistFilters={},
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
            ui.onNodeWithText("Músicas").performClick()
            ui.runOnIdle { check(calls.last()=="category:SONGS") }
            ui.onNodeWithText("Adições Recentes").performClick()
            ui.runOnIdle { check(calls.last()=="recent-all");page.intValue=1 }
            ui.onNodeWithTag("native-detail-search-field").assertHeightIsEqualTo(48.dp)
            ui.onNodeWithTag("native-detail-search-glyph",useUnmergedTree=true).assertExists()
            save("$prefix-library-albums")
            ui.onNodeWithText("Mar aberto").performClick()
            ui.runOnIdle { check(calls.last()=="album:0");page.intValue=2 }
            ui.onNodeWithTag("canonical-library-category-play-actions").assertExists()
            ui.onNodeWithContentDescription("Fonte do catálogo").performClick()
            ui.onNodeWithContentDescription("Filtros da biblioteca").performClick()
            ui.runOnIdle { check(controls.sourceMenuOpen && controls.sortMenuOpen) }
            save("$prefix-library-songs")
            ui.onNodeWithText(context.getString(R.string.play)).performClick()
            ui.runOnIdle { check(calls.last()=="play");page.intValue=3 }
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
            prior?.let(AppUi::install)
        }
    }
}
