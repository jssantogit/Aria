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
import com.music.aria.data.listening.*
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

/** Actual listening-history, rating and rediscovery surfaces. Original artwork fixtures; callbacks only. */
@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34],qualifiers="pt-rBR-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class)
class NativeListeningRedesignPreviewTest {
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
        val file=File(RuntimeEnvironment.getApplication().cacheDir,"m3-listening-fixture-$i.png")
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
        val target=File("build/listening-redesign-preview/$name.png")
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


    @Test fun darkListening() = screens(true)
    @Test @Config(qualifiers="pt-rBR-w360dp-h800dp-xxhdpi")
    fun lightListening() = screens(false)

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
        val tracks=names.mapIndexed { index,title -> Song("fixture-listening-$index",title,"Lumina",artwork(index)) }
        val local=listOf(
            MyRatingsRow("rec-a",4.5,"Mar aberto","Lumina"),
            MyRatingsRow("rec-b",3.0,"Depois da luz","Lumina"),
            MyRatingsRow("rec-c",5.0,"Céu de inverno","Lumina"),
            MyRatingsRow("missing",2.5,null,null),
        )
        val remote=RemoteRatingsUiState.Ready(listOf(
            RemoteRatingUiRow("rec-b","Depois da luz","Lumina",
                listOf(RemoteRatingUiEvidence("asset-b",5,false,false))),
            RemoteRatingUiRow("remote-only","Horizonte","Lumina",
                listOf(RemoteRatingUiEvidence("asset-r",4,false,true))),
        ))
        val rediscovery=tracks.take(5).mapIndexed { index,track ->
            val days=90L-index*11L
            RediscoveryShelfRow(
                RediscoveryPresentationItem("rediscovery-$index",index+1,index+1,42L,null,
                    days*86_400_000L,days,
                    listOf(RediscoveryReason.POSITIVE_EXPLICIT_PREFERENCE,RediscoveryReason.LONG_ABSENCE),
                    RediscoveryPresentationAvailability.AVAILABLE_AT_SNAPSHOT),
                track.title,track.artist)
        }
        val page=mutableIntStateOf(0)
        val calls=mutableListOf<String>()
        val prefix=if(dark)"dark" else "light"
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
                                        0,1,2 -> {
                                            HistoryScreen(
                                                state=when(page.intValue) {
                                                    0 -> UiState.Success(tracks)
                                                    1 -> UiState.Success(emptyList())
                                                    else -> UiState.Error("Conexão interrompida")
                                                },
                                                listState=rememberLazyListState(),
                                                onSongClick={list,index->calls+="history:${list[index].videoId}:$index"},
                                                onSongLongPress={calls+="hold:${it.videoId}"},
                                                onSongSwipe={calls+="swipe:${it.videoId}"},
                                                onRetry={calls+="retry"},
                                                contentPadding=PaddingValues(top=92.dp,bottom=24.dp),
                                                currentSong=tracks.firstOrNull(),isPlaying=false,
                                                artworkModel={it.thumbnailUrl},
                                            )
                                            FrostedTopBar(title="Histórico",scrolled=true,transparentBackdrop=true,
                                                onBack={calls+="history-back"},showActions=false,actions={})
                                        }
                                        3 -> CanonicalMyRatingsContent(
                                            state=MyRatingsUiState.Content(local,hasMore=false),remoteState=remote,
                                            onBack={calls+="ratings-back"},onEdit={calls+="rating:$it"})
                                        4 -> CanonicalMyRatingsContent(
                                            state=MyRatingsUiState.Empty,onBack={calls+="ratings-back"},onEdit={calls+="rating:$it"})
                                        5 -> Column(Modifier.fillMaxSize().padding(top=68.dp)) {
                                            Text("Biblioteca",style=MaterialTheme.typography.headlineLarge,
                                                modifier=Modifier.padding(horizontal=20.dp,vertical=14.dp))
                                            LibraryRediscoveryShelf(RediscoveryShelfUiState.Ready(rediscovery),
                                                onRecordingClick={calls+="rediscovery:$it"},
                                                texts=RediscoveryShelfTexts("Redescobrir","Buscando músicas…",
                                                    "dias desde a última reprodução","Você gostou desta música","Reproduzida várias vezes"))
                                        }
                                        6 -> CanonicalRediscoveryRecordingContent(
                                            state=CanonicalRediscoveryRecordingState.Ready("rediscovery-0","Mar aberto","Lumina"),
                                            onBack={calls+="detail-back"},
                                            feedback={id->CanonicalRecordingFeedbackAction(onClick={calls+="feedback:$id"})})
                                        7 -> CanonicalRediscoveryRecordingContent(
                                            state=CanonicalRediscoveryRecordingState.MetadataOnly("fixture-mbid","Céu de inverno","Lumina"),
                                            onBack={calls+="metadata-back"},
                                            feedback={id->CanonicalRecordingFeedbackAction(onClick={calls+="forbidden:$id"})})
                                        8 -> CanonicalRediscoveryRecordingContent(
                                            state=CanonicalRediscoveryRecordingState.Unavailable,
                                            onBack={calls+="unavailable-back"})
                                    }
                                }
                            }
                        }
                    }
                }
            }
            ui.onNodeWithText("Mar aberto").assertExists()
            save("$prefix-history")
            ui.onNodeWithText("Depois da luz").performClick()
            ui.runOnIdle { check(calls.last()=="history:fixture-listening-1:1") }
            ui.onNodeWithText("Céu de inverno").performTouchInput { longClick() }
            ui.runOnIdle { check(calls.last()=="hold:fixture-listening-2");page.intValue=1 }
            save("$prefix-history-empty")
            ui.runOnIdle { page.intValue=2 }
            ui.onNodeWithText("Conexão interrompida").assertExists()
            ui.onNodeWithText("Tentar novamente",ignoreCase=true).performClick()
            ui.runOnIdle { check(calls.last()=="retry");page.intValue=3 }
            ui.onNodeWithTag("my-rating-row-rec-a").assertHasClickAction()
            ui.onNodeWithTag("my-rating-row-missing").assert(
                SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsActions.OnClick))
            save("$prefix-ratings")
            ui.onNodeWithTag("my-rating-row-rec-a").performClick()
            ui.runOnIdle { check(calls.last()=="rating:rec-a") }
            ui.onNodeWithTag("my-rating-row-remote-only").performClick()
            ui.runOnIdle { check(calls.last()=="rating:remote-only");page.intValue=4 }
            save("$prefix-ratings-empty")
            ui.runOnIdle { page.intValue=5 }
            ui.onNodeWithText("Mar aberto").assertExists()
            save("$prefix-rediscovery-shelf")
            ui.onNodeWithText("Depois da luz").performClick()
            ui.runOnIdle { check(calls.last()=="rediscovery:rediscovery-1");page.intValue=6 }
            ui.onNodeWithText("Mar aberto").assertExists()
            save("$prefix-rediscovery-detail")
            ui.onNodeWithText("Editar avaliação",ignoreCase=true).performClick()
            ui.runOnIdle { check(calls.last()=="feedback:rediscovery-0");page.intValue=7 }
            ui.onNodeWithText("Céu de inverno").assertExists()
            ui.onNodeWithText("Editar avaliação",ignoreCase=true).assertDoesNotExist()
            save("$prefix-metadata-detail")
            ui.runOnIdle { page.intValue=8 }
            ui.onNodeWithText("Céu de inverno").assertDoesNotExist()
            ui.onNodeWithText("Editar avaliação",ignoreCase=true).assertDoesNotExist()
        } finally {
            prior?.let(AppUi::install)
        }
    }
}
