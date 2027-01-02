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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.aria.data.model.*
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.settings.LibrarySort
import com.music.aria.data.settings.LibraryViewType
import com.music.aria.data.catalog.metadata.AppleChartSong
import com.music.aria.data.catalog.metadata.AppleCountryChart
import com.music.aria.data.catalog.metadata.knownAppleChartTerritory
import com.music.aria.NativeCollectionOverflowAction
import com.music.aria.NativeDetailAlbumTopBarActions
import com.music.aria.CanonicalPlaylistToolbarActions
import com.music.aria.nativeTopBarBackOffset
import com.music.aria.nativeTopBarActionsOffset
import com.music.aria.ui.AppUi
import com.music.aria.ui.components.FrostedTopBar
import com.music.aria.ui.components.AppleMusicBottomBar
import com.music.aria.ui.components.BottomTab
import com.music.aria.ui.icons.AriaIcons
import dev.chrisbanes.haze.HazeState
import com.music.aria.ui.AppUiHost
import com.music.aria.ui.LocalReduceAnimations
import com.music.aria.ui.components.NativeDetailTrackRowLayout
import com.music.aria.ui.components.NativeDetailTrackNumber
import com.music.aria.ui.components.NativeDetailTrackArtwork
import com.music.aria.ui.theme.AriaTheme
import com.music.aria.ui.theme.ArtworkPalette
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

/** Original offline fixtures, real artist/release/playlist frames, chart and station routes. */
@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34],qualifiers="pt-rBR-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class)
class NativeDetailRedesignPreviewTest {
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
        val file=File(RuntimeEnvironment.getApplication().cacheDir,"m3-detail-fixture-$i.png")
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


    @Composable private fun Art(index:Int,modifier:Modifier=Modifier) {
        Box(modifier.background(Brush.linearGradient(listOf(Color(palette[index%palette.size]),Color(0xFF111820)))))
    }

    @Composable private fun Track(index:Int,p:ArtworkPalette,numbered:Boolean,onOpen:()->Unit,onOptions:()->Unit) {
        NativeDetailTrackRowLayout(
            onClick=onOpen,onLongPress=onOptions,onMore=null,
            modifier=Modifier.testTag("detail-fixture-track-$index"),
            leading={
                if(numbered) NativeDetailTrackNumber(index+1,p.onBackgroundVariant)
                else NativeDetailTrackArtwork { Art(index,Modifier.matchParentSize().clip(RoundedCornerShape(7.dp))) }
            },
            title={Text(names[index],color=p.onBackground,style=MaterialTheme.typography.bodyLarge.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Normal))},
            subtitle={if(!numbered) Text("Lumina",color=p.onBackgroundVariant,style=MaterialTheme.typography.bodyMedium)},
            showRatingSlot=false,rating={},
        )
    }

    private fun save(name:String) {
        ui.waitForIdle()
        val target=File("build/detail-redesign-preview/$name.png")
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

    @Test fun darkDetails() = screens(true)
    @Test @Config(qualifiers="pt-rBR-w360dp-h800dp-xxhdpi")
    fun lightDetails() = screens(false)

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
        val territory=checkNotNull(knownAppleChartTerritory("br"))
        val rows=names.mapIndexed { i,n->AppleChartSong(i+1,(i+1).toLong(),"br",n,"Lumina",covers[i],
            "https://music.apple.com/br/album/fixture/1?i="+(i+1)) }
        val stationItems=listOf("Jazz","Soul","Clássica","Rock","MPB","K-pop").mapIndexed { i,n ->
            ShelfItem(n,"Estação",covers[i],null,"fixture:station:$i")
        }
        val page=mutableIntStateOf(0)
        val calls=mutableListOf<String>()
        val prefix=if(dark)"dark" else "light"
        var sleeve:Dp=0.dp
        val oldBlur=AppSettings.reduceDynamicBlur.value
        val oldMotion=AppSettings.reduceAnimation.value
        AppSettings.reduceDynamicBlur.value=true
        AppSettings.reduceAnimation.value=true
        try {
            ui.setContent {
                host=LocalView.current
                AriaTheme(darkTheme=dark) {
                    CompositionLocalProvider(LocalReduceAnimations provides true) {
                        val p=themeArtworkPalette().let {
                            if(dark) it.copy(background=Color(0xFF1D2E38),wash=Color(0xFF233944),elevated=Color(0xFF344B56))
                            else it.copy(background=Color(0xFFE5ECF0),wash=Color(0xFFD8E1E6),elevated=Color(0xFFC6D3DB))
                        }
                        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background,
                            contentColor=MaterialTheme.colorScheme.onBackground) {
                            Box(Modifier.fillMaxSize()) {
                            key(page.intValue) {
                                when(page.intValue) {
                                    0 -> NativeArtistDetailFrame(
                                        palette=p,artHeight=270.dp,listState=rememberLazyListState(),
                                        contentPadding=PaddingValues(bottom=140.dp),heroUrl=covers[0],
                                    ) {
                                        item {
                                            ArtistHeader("Lumina",p,270.dp,null,null)
                                            ActionRow(onPlay={calls+="artist-play"},onShuffle={calls+="artist-shuffle"},
                                                isSubscribed=false,onToggleSubscription={calls+="follow"})
                                        }
                                        item {
                                            NativeArtistTopReleaseCard("Mar aberto","Novo lançamento","Álbum",p,
                                                onClick={calls+="featured"},artwork={Art(1,Modifier.fillMaxSize())},
                                                modifier=Modifier.testTag("detail-featured-release"))
                                        }
                                        item {
                                            NativeArtistTracksShelf("Músicas em destaque",names.indices.toList(),p) { i ->
                                                Track(i,p,false,{calls+="artist-track:$i"},{calls+="artist-menu:$i"})
                                            }
                                        }
                                    }
                                    1,2,3 -> BoxWithConstraints(Modifier.fillMaxSize()) {
                                        val size=if(page.intValue==1) nativeReleaseSleeveSize(maxWidth,maxHeight)
                                        else personalPlaylistSleeveSize(maxWidth,maxHeight)
                                        SideEffect { sleeve=size }
                                        val playlist=page.intValue!=1
                                        val allowed=page.intValue!=3
                                        val content: androidx.compose.foundation.lazy.LazyListScope.()->Unit = {
                                            item {
                                                if(playlist) NativePlaylistDetailHeader(
                                                    "Horizontes","Aria","Playlist",p,size,
                                                    artwork={Art(4,Modifier.matchParentSize())},
                                                    actions={NativePlaylistHeroActions(allowed,false,{calls+="playlist-pin"},
                                                        {calls+="playlist-play"},{calls+="playlist-shuffle"})},
                                                ) else NativeReleaseHeaderLayout(
                                                    "Mar aberto","Lumina","2027 · 6 músicas",p,
                                                    sleeveSize=size,inlineAlbumMetadata=true,
                                                    onCreditClick={calls+="credit"},
                                                    artwork={Art(2,Modifier.matchParentSize())},
                                                    actions={NativeAlbumHeroActions(true,false,{calls+="album-pin"},
                                                        {calls+="album-play"},{calls+="album-shuffle"})},
                                                )
                                            }
                                            items(names.indices.toList()) { i ->
                                                Track(i,p,!playlist,{calls+="release-track:$i"},{calls+="release-menu:$i"})
                                            }
                                            if(playlist) item { NativePlaylistDetailFooter("6 músicas",p) }
                                        }
                                        if(playlist) NativePlaylistDetailFrame(p,rememberLazyListState(),140.dp,content=content)
                                        else NativeAlbumDetailFrame(p,rememberLazyListState(),PaddingValues(bottom=140.dp),content=content)
                                    }
                                    4 -> AppleCountryChartScreen(
                                        territory,UiState.Success(AppleCountryChart(territory,rows,1L,6)),
                                        onBack={calls+="chart-back"},onRetry={},contentPadding=PaddingValues(0.dp),
                                        onSongClick={calls+="chart:"+it.position},
                                    )
                                    else -> HomeScreen(
                                        state=UiState.Success(listOf(HomeShelf("Estações",stationItems,catalogRole=CatalogShelfRole.HOME_STATIONS))),
                                        listState=rememberLazyListState(),onItemClick={i,_->calls+=i.browseId.orEmpty()},
                                        onRetry={},refreshing=false,onRefresh={},pullState=rememberPullToRefreshState(),
                                        contentPadding=PaddingValues(0.dp),title="Início",leadHero=false,
                                    )
                                }
                                if(page.intValue in 0..3) {
                                    // Mount the same host toolbar and route action functions used by MainActivity.
                                    // The artist photograph intentionally bleeds under the floating controls.
                                    FrostedTopBar(title=when(page.intValue){0->"Lumina";1->"Mar aberto";else->"Horizontes"},
                                        scrolled=false,transparentBackdrop=true,artworkPageChrome=true,
                                        onBack={calls+="detail-back"},
                                        rootActionsOffset=nativeTopBarActionsOffset(false,0.dp),
                                        backButtonOffset=nativeTopBarBackOffset(),
                                        actions={
                                            when(page.intValue) {
                                                0 -> NativeCollectionOverflowAction("Opções do artista",{calls+="artist-toolbar"})
                                                1 -> NativeDetailAlbumTopBarActions(isReleaseDetail=true,isLocalDetail=false,
                                                    browseId="catalog:RELEASE:fixture",title="Mar aberto",subtitle="Lumina",
                                                    thumbnailUrl=null,plateTint=p.elevated,songs=emptyList(),searching=false,
                                                    onToggleSearch={calls+="album-search"},onSort={calls+="album-sort"},
                                                    catalogOverflowExpanded=false,onOpenCatalogOverflow={calls+="album-toolbar"},
                                                    onDismissCatalogOverflow={},onAlbumActions={calls+="album-toolbar"})
                                                else -> CanonicalPlaylistToolbarActions(hasDetail=true,showCreate=false,
                                                    searching=false,onCreate={},onSearch={calls+="playlist-search"},
                                                    onSortOrFilter={calls+="playlist-sort"},onOverflow={calls+="playlist-toolbar"})
                                            }
                                        })
                                    val haze=remember { HazeState() }
                                    val tabs=listOf(BottomTab("Início",AriaIcons.Home),BottomTab("Explorar",AriaIcons.TabExplore),
                                        BottomTab("Biblioteca",AriaIcons.TabLibrary),BottomTab("Buscar",AriaIcons.TabSearch))
                                    Box(Modifier.align(Alignment.BottomCenter)) {
                                        AppleMusicBottomBar(tabs,selectedIndex=if(page.intValue>=2)2 else 3,
                                            onTabSelected={calls+="detail-tab:$it"},hazeState=haze)
                                    }
                                }
                            }
                            }
                        }
                    }
                }
            }
            ui.onNodeWithTag("native-artist-play-action").assertWidthIsEqualTo(72.dp)
            ui.onNodeWithTag("apple-toolbar-back-button").assertWidthIsEqualTo(40.dp).performClick()
            ui.onNodeWithContentDescription("Opções do artista").performClick()
            ui.runOnIdle { check(calls.takeLast(2)==listOf("detail-back","artist-toolbar")) }
            ui.onAllNodesWithTag("apple-toolbar-action-circle",useUnmergedTree=true).assertCountEquals(1)
            save("$prefix-artist")
            ui.onNodeWithTag("native-artist-play-action").performClick()
            ui.onNodeWithTag("detail-featured-release").performClick()
            ui.runOnIdle { check(calls.containsAll(listOf("artist-play","featured")));page.intValue=1 }
            ui.onNodeWithTag("native-album-detail-frame").assertExists()
            ui.waitForIdle()
            ui.onNodeWithTag("native-release-sleeve").assertWidthIsEqualTo(sleeve)
            ui.onAllNodesWithTag("apple-toolbar-action-circle",useUnmergedTree=true).assertCountEquals(3)
            ui.onNodeWithTag("native-bottom-navigation").assertHeightIsEqualTo(62.dp)
            ui.onNodeWithContentDescription("Opções de "+names.first()).assertDoesNotExist()
            ui.onNodeWithTag("detail-fixture-track-0").performTouchInput { longClick() }
            ui.runOnIdle { check(calls.last()=="release-menu:0") }
        save("$prefix-album")
            ui.onNodeWithTag("native-compact-album-play-pill").performClick()
            ui.runOnIdle { check(calls.last()=="album-play");page.intValue=2 }
            ui.onNodeWithTag("native-playlist-detail-frame").assertExists()
            ui.onAllNodesWithTag("apple-toolbar-action-circle",useUnmergedTree=true).assertCountEquals(3)
            ui.onNodeWithContentDescription("Opções da playlist").performClick()
            ui.runOnIdle { check(calls.last()=="playlist-toolbar") }
            save("$prefix-playlist")
            ui.onNodeWithTag("native-compact-playlist-play-pill").performClick()
            ui.runOnIdle { check(calls.last()=="playlist-play");page.intValue=3 }
            ui.onNodeWithTag("native-compact-playlist-play-pill").assertIsNotEnabled()
            save("$prefix-playlist-metadata-only")
            ui.onNodeWithContentDescription("Fixar playlist na Biblioteca").performClick()
            ui.runOnIdle { check(calls.last()=="playlist-pin");page.intValue=4 }
            ui.onAllNodesWithTag("native-ranked-collection-row").onFirst().assertHeightIsEqualTo(56.dp)
            save("$prefix-chart")
            ui.onNodeWithText("1. Mar aberto").performClick()
            ui.runOnIdle { check(calls.last()=="chart:1");page.intValue=5 }
            ui.onNodeWithTag("native-home-rail-STATION_COLUMNS").assertExists()
            ui.onAllNodesWithTag("native-station-tile",useUnmergedTree=true).assertCountEquals(6)
            save("$prefix-stations")
            ui.onNodeWithText("Jazz").performClick()
            ui.runOnIdle { check(calls.last()=="fixture:station:0") }
        } finally {
            AppSettings.reduceDynamicBlur.value=oldBlur
            AppSettings.reduceAnimation.value=oldMotion
            prior?.let(AppUi::install)
        }
    }
}
