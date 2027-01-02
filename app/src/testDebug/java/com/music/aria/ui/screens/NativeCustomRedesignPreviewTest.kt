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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.music.aria.data.listening.*
import com.music.aria.data.settings.LibrarySort
import com.music.aria.data.settings.LibraryViewType
import com.music.aria.ui.AppUi
import com.music.aria.ui.AppUiHost
import com.music.aria.ui.LocalReduceAnimations
import com.music.aria.ui.components.*
import com.music.aria.ui.theme.AriaTheme
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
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

/** Product composables, no catalog network requests or recording playback. */
@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34],qualifiers="pt-rBR-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeCustomRedesignPreviewTest {
    @get:Rule val ui=createComposeRule()
    private lateinit var host: View
    private val palette=listOf(0xFF234C61,0xFFB66F46,0xFF503E73,0xFF285D53)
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



    private fun save(name:String,fromDialog:Boolean=false) {
        ui.waitForIdle()
        val target=File("build/custom-redesign-preview/$name.png")
        checkNotNull(target.parentFile).mkdirs()
        // WindowCapture waits for a hardware redraw that Robolectric's separate
        // dialog window does not emit. Draw the actual laid-out Android views,
        // exactly as the other native M3 fixture captures do. No synthetic card.
        val bitmap=ui.runOnIdle {
            check(host.isLaidOut && host.width>0 && host.height>0)
            Bitmap.createBitmap(host.width,host.height,Bitmap.Config.ARGB_8888).also { image ->
                val canvas=Canvas(image)
                host.draw(canvas)
                if(fromDialog) {
                    val dialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()) {
                        "Modal dialog must own a real Android window"
                    }
                    val window=checkNotNull(dialog.window)
                    val decor=window.decorView
                    check(decor.isLaidOut && decor.width>0 && decor.height>0) {
                        "Modal dialog is not laid out"
                    }
                    val rootPosition=IntArray(2).also(host::getLocationOnScreen)
                    val dialogPosition=IntArray(2).also(decor::getLocationOnScreen)
                    if((window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
                        canvas.drawColor(android.graphics.Color.argb((window.attributes.dimAmount.coerceIn(0f,1f)*255).toInt(),0,0,0))
                    }
                    val samples=buildList {
                        for(y in image.height/3 until image.height*9/10 step 12)
                            for(x in image.width/8 until image.width*7/8 step 12) add(Triple(x,y,image.getPixel(x,y)))
                    }
                    canvas.save()
                    canvas.translate((dialogPosition[0]-rootPosition[0]).toFloat(),(dialogPosition[1]-rootPosition[1]).toFloat())
                    decor.draw(canvas)
                    canvas.restore()
                    check(samples.count { (x,y,pixel)->image.getPixel(x,y)!=pixel }>32) {
                        "Modal window did not paint into its actual window"
                    }
                }
            }
        }
        val colors=mutableSetOf<Int>()
        for(y in 0 until bitmap.height step 8) for(x in 0 until bitmap.width step 8) colors.add(bitmap.getPixel(x,y))
        check(colors.size>16) { "Empty capture: $name" }
        target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }


    @Test fun darkCustom()=screens(true)
    @Test @Config(qualifiers="pt-rBR-w360dp-h800dp-xxhdpi")
    fun lightCustom()=screens(false)

    private fun screens(dark:Boolean) {
        primeNativeArtworkDecoder()
        // Every condition remains reachable through exactly one category section.
        for(category in smartConditionCategories) {
            val actual=composerConditionSections(category).flatMap{it.fields}
            check(actual.size==category.fields.size && actual.toSet()==category.fields.toSet())
        }
        check(smartConditionCategories.flatMap{it.fields}.toSet()==SmartPlaylistRuleField.entries.toSet())
        val prior=AppUi.hostOrNull
        AppUi.install(object:AppUiHost {
            override val swipeToPlayNext=MutableStateFlow(false)
            override val homeRecentsViewType=MutableStateFlow(LibraryViewType.GRID)
            override fun setHomeRecentsViewType(value:LibraryViewType){homeRecentsViewType.value=value}
            override val pinnedPlaylists=MutableStateFlow(emptyList<String>())
            override val librarySort=MutableStateFlow(LibrarySort.DEFAULT)
            @Composable override fun downloadedIds():Set<String> = emptySet()
        })
        val rows=listOf("Mar aberto","Depois da luz","Céu de inverno").mapIndexed { i,title ->
            V2DisplayRow("fixture-custom-$i",title,"Lumina",localArtworkUri=artwork(i))
        }
        val contextRows=rows+listOf("Horizonte","Entre as folhas","Aurora","Brisa","Nuvens","Sol da manhã").mapIndexed { i,title ->
            V2DisplayRow("fixture-context-$i",title,"Lumina",localArtworkUri=artwork(i%3))
        }
        val baseRule=SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL,listOf(
            SmartPlaylistRule.Comparison(SmartPlaylistRuleField.GENRE,SmartPlaylistRuleOperator.CONTAINS,textValue="Jazz"),
            SmartPlaylistRule.Comparison(SmartPlaylistRuleField.TITLE,SmartPlaylistRuleOperator.IS_PRESENT)
        ))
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
                                if(page.intValue<=2) {
                                    var normal by remember { mutableStateOf(page.intValue==1) }
                                    var name by remember { mutableStateOf(if(normal)"Noite de jazz" else "Jazz essencial") }
                                    var rule by remember { mutableStateOf<SmartPlaylistRule>(baseRule) }
                                    var selected by remember { mutableStateOf(rows.take(2).map{it.id}) }
                                    var description by remember { mutableStateOf("Para ouvir com calma.") }
                                    var sort by remember { mutableStateOf(SmartPlaylistV2Sort.TITLE_ASC) }
                                    var limit by remember { mutableStateOf("100") }
                                    var normalSource by remember { mutableStateOf<String?>(null) }
                                    Box(Modifier.fillMaxSize()) {
                                        // The real Dialog leaves its originating library mounted.
                                        // Reproduce that context in this in-process capture; do
                                        // not expose duplicate accessibility nodes in the fixture.
                                        Column(Modifier.fillMaxSize().clearAndSetSemantics {}
                                            .padding(horizontal=20.dp,vertical=12.dp),
                                            verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                            Text("Biblioteca", style=MaterialTheme.typography.headlineLarge)
                                            contextRows.forEach { row ->
                                                Box(Modifier.fillMaxWidth().height(60.dp)) {
                                                    LibraryRow(title=row.title,subtitle=row.artist,imageUrl=null,horizontalPadding=0.dp,
                                                        artwork={SmartPlaylistPreviewArtwork(row,Modifier.fillMaxSize())})
                                                }
                                            }
                                        }
                                        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha=.40f)))
                                        SmartPlaylistV2WizardUi(name=name,rule=rule,sort=sort,limit=limit,seed="0",
                                        preview=rows,loading=false,error=null,
                                        editingId=null,editingFilterId=if(page.intValue==2)"fixture-filter" else null,
                                        savedDefinitions=emptyList(),description=description,
                                        onNameChange={name=it},onDescriptionChange={description=it},onChooseCover={calls+="cover"},
                                        onRuleChange={rule=it},onSortChange={sort=it},onLimitChange={limit=it},
                                        onSeedChange={},onPreview={},onConditionValues={_,_->listOf("Jazz","Pop","Rock")},onConditionPreviewCount={rows.size},onSave={calls+="smart"},onSaveFilter={calls+="filter"},
                                        normalMode=normal,normalRows=rows,normalSelectedRows=rows.filter{it.id in selected},
                                        normalSelectedIds=selected,onNormalModeChange={normal=it},
                                        onToggleNormalTrack={id->selected=if(id in selected)selected-id else selected+id},
                                        onSaveNormal={calls+="normal"},availableSourceKeys=listOf("local-mediastore"),
                                        normalSourceProviderKey=normalSource,
                                        onNormalSourceChange={normalSource=it;calls+="source:$it"},
                                        onPreviewAction=null,currentPreviewQuery=if(page.intValue==2)null else SmartPlaylistV2Query(rule,sort,limit.toInt()),
                                        onManage={calls+="manage"},onBack={calls+="back"})
                                    }
                                } else {
                                    val haze=remember { HazeState() }
                                    var held by remember { mutableStateOf<HeldItem?>(null) }
                                    var heldIndex by remember { mutableIntStateOf(0) }
                                    Box(Modifier.fillMaxSize()) {
                                        Column(Modifier.fillMaxSize().hazeSource(haze).padding(horizontal=20.dp,vertical=44.dp),
                                            verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                            Text("Músicas",style=MaterialTheme.typography.headlineLarge)
                                            contextRows.forEachIndexed{i,row->
                                                Box(Modifier.fillMaxWidth().height(60.dp)
                                                    .longPressMenuClickable(onClick={},onLongClick={heldIndex=i;held=LongPressOrigin.consume()})
                                                    .testTag("held-fixture-$i")) {
                                                    LibraryRow(title=row.title,subtitle=row.artist,imageUrl=null,horizontalPadding=0.dp,
                                                        artwork={SmartPlaylistPreviewArtwork(row,Modifier.fillMaxSize())})
                                                }
                                            }
                                        }
                                        if(page.intValue==3) HeldContextMenu(item=if(held!=null)contextRows[heldIndex] else null,held=held,
                                            entity={ row -> BrowseTarget(null,row.title,row.artist,row.localArtworkUri,fromCard=false) },
                                        hazeState=haze,onDismiss={held=null},onPreviewClick=null) {
                                            CanonicalTrackContextMenu(catalogTrackMenuEntries(
                                                onPlayNext={calls+="next";held=null},onAddToQueue={calls+="queue";held=null},
                                                onAddToPlaylist={calls+="playlist";held=null},onEditRating={calls+="rating";held=null},
                                                onOpen={calls+="open";held=null},openAlbum=true,onShare={calls+="share";held=null}
                                            ),scrollableMenu=true)
                                        }
                        if(page.intValue==4) CanonicalRecordingFeedbackPanel(rating=3.5,title=rows.first().title,artist=rows.first().artist,
                                            onSave={calls+="score:$it"},onDismiss={calls+="dismiss"},hazeState=haze)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            ui.onNodeWithTag("playlist-composer-save").assertIsEnabled()
            ui.onNodeWithTag("playlist-wizard-large-heading", useUnmergedTree = true).assertExists()
            ui.onNodeWithTag("playlist-kind-smart").assertExists()
            ui.onNodeWithText("Concluir regras").assertDoesNotExist()
            save("$prefix-smart-composer")
            ui.onNodeWithTag("playlist-cover-edit-action").performClick()
            ui.runOnIdle { check(calls.last()=="cover") }
            ui.onNodeWithTag("smart-playlist-wizard-list").performScrollToNode(hasText("Prévia"))
            save("$prefix-smart-preview")
            ui.onNodeWithTag("playlist-composer-save").performClick()
            ui.runOnIdle {check(calls.last()=="smart");page.intValue=1}
            ui.onNodeWithText("Fontes de origem").assertDoesNotExist()
            ui.onNodeWithText("Opções da playlist").assertDoesNotExist()
            val mainBounds=ui.onNodeWithTag("playlist-adaptive-sheet",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
            val titleBounds=ui.onNodeWithTag("playlist-wizard-large-heading",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
            val saveBounds=ui.onNodeWithTag("playlist-composer-save",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
            check(kotlin.math.abs(titleBounds.center.y-saveBounds.center.y)<4f) { "Title/actions not aligned" }
            check(mainBounds.top > 100f) { "Main composer hides origin: $mainBounds" }
            save("$prefix-normal-composer")
            ui.onNodeWithTag("playlist-creator-overflow").performClick()
            ui.onNodeWithText("Fontes").performClick()
            ui.onNodeWithTag("playlist-choice-option-Música local").performClick()
            ui.runOnIdle { check(calls.last()=="source:local-mediastore") }
            ui.onNodeWithTag("smart-playlist-wizard-list").performScrollToNode(hasTestTag("playlist-composer-contents"))
            ui.onNodeWithTag("playlist-composer-contents").performClick()
            ui.onNodeWithText("Adicionar músicas").assertExists()
            save("$prefix-normal-selection")
            ui.onNodeWithTag("playlist-commit-Concluir seleção").performClick()
            ui.onNodeWithTag("playlist-composer-save").performClick()
            ui.runOnIdle {check(calls.last()=="normal");page.intValue=2}
            save("$prefix-filter-composer")
            ui.onNodeWithTag("smart-playlist-wizard-list").performScrollToNode(hasTestTag("playlist-composer-contents"))
            ui.onNodeWithTag("playlist-composer-contents").performClick()
            ui.onNodeWithText("Regras do filtro").assertExists()
            save("$prefix-filter-rules")
            ui.onNodeWithTag("playlist-commit-Concluir regras").performClick()
            ui.onNodeWithTag("playlist-composer-save").performClick()
            ui.runOnIdle { check(calls.last()=="filter") }
            ui.onNodeWithTag("smart-playlist-wizard-list").performScrollToNode(hasTestTag("playlist-composer-contents"))
            ui.onNodeWithTag("playlist-composer-contents").performClick()
            ui.onNodeWithTag("smart-playlist-wizard-list").performScrollToNode(hasContentDescription("Adicionar grupo"))
            ui.onNodeWithContentDescription("Adicionar grupo").performClick()
            ui.onNodeWithTag("playlist-composer-category-list").assertExists()
            ui.onNodeWithText("Adicionar condição").assertExists()
            save("$prefix-filter-categories")
            ui.onNodeWithText("Músicas e metadados").performClick()
            ui.onNodeWithText("Identidade").assertExists() 
            save("$prefix-filter-music-category")
            ui.onNodeWithTag("smart-playlist-wizard-list").performScrollToNode(hasText("Tipo de lançamento"))
            ui.onNodeWithText("Tipo de lançamento").assertExists()
            ui.onNodeWithContentDescription("Voltar").performClick()
            ui.onNodeWithTag("smart-playlist-wizard-list").performScrollToNode(hasText("Datas e lançamentos"))
            ui.onNodeWithText("Datas e lançamentos").performClick()
            fun assertCompactSheet() {
                val viewport=ui.onNodeWithTag("playlist-sheet-viewport",useUnmergedTree=true)
                    .fetchSemanticsNode().boundsInRoot
                val panel=ui.onNodeWithTag("playlist-adaptive-sheet",useUnmergedTree=true)
                    .fetchSemanticsNode().boundsInRoot
                check(panel.height < viewport.height * .72f) { "Short sheet filled viewport: $panel / $viewport" }
                check(kotlin.math.abs(panel.bottom-viewport.bottom) < 4f) { "Sheet not anchored: $panel / $viewport" }
            }
            assertCompactSheet()
            save("$prefix-filter-fields")
            ui.onNodeWithTag("playlist-sheet-drag-handle").performTouchInput {
                swipe(center, center + Offset(0f, 320f))
            }
            ui.onNodeWithTag("playlist-composer-category-list").assertExists()
            ui.onNodeWithTag("smart-playlist-wizard-list").performScrollToNode(hasText("Datas e lançamentos"))
            ui.onNodeWithText("Datas e lançamentos").performClick()
            ui.onNodeWithText("Ano da edição").performClick()
            ui.onNodeWithTag("playlist-wizard-large-heading", useUnmergedTree = true).assertExists()
            assertCompactSheet()
            save("$prefix-filter-condition")
            ui.onNodeWithTag("composer-condition-value").performTextInput("2024")
            ui.onNodeWithTag("playlist-commit-Adicionar condição").assertIsEnabled()
            ui.waitUntil(timeoutMillis=5000) { ui.onAllNodesWithText("3 músicas para esta condição").fetchSemanticsNodes().isNotEmpty() }
            save("$prefix-filter-condition-filled")
            ui.onNodeWithContentDescription("Voltar").performClick()
            ui.onNodeWithContentDescription("Voltar").performClick()
            ui.onNodeWithTag("playlist-wizard-search").performTextInput("zxyzz")
            ui.onNodeWithText("Nenhuma condição encontrada").assertExists()
            ui.onNodeWithContentDescription("Limpar busca").performClick()
            ui.onNodeWithTag("playlist-wizard-search").performTextInput("gênero")
            ui.onNodeWithText("Gênero musical").assertExists()
            ui.onNodeWithText("Gênero do arquivo local").assertExists()
            assertCompactSheet()
            save("$prefix-filter-condition-search")
            ui.onNodeWithText("Gênero musical").performClick()
            ui.onNodeWithText("Jazz").performClick()
            ui.onNodeWithText("Pop").performClick()
            ui.waitUntil(timeoutMillis=5000) { ui.onAllNodesWithText("3 músicas para esta condição").fetchSemanticsNodes().isNotEmpty() }
            save("$prefix-filter-genre-choices")
            ui.onNodeWithTag("playlist-commit-Adicionar condição").assertIsEnabled().performClick()
            ui.runOnIdle {page.intValue=3}
            ui.onNodeWithTag("held-fixture-0").performTouchInput { longClick() }
            ui.waitForIdle()
            ui.onNodeWithTag("native-entity-sheet").assertExists()
            ui.onNodeWithTag("native-solid-browse-header",useUnmergedTree=true).assertExists()
            ui.onAllNodesWithTag("native-action-menu-trailing-icon",useUnmergedTree=true).assertCountEquals(0)
            ui.onAllNodesWithTag("native-entity-leading-icon",useUnmergedTree=true).onFirst().assertExists()
            save("$prefix-held-menu",fromDialog=true)
            ui.onNodeWithText("Editar avaliação",substring=true).performClick()
            ui.onNodeWithTag("native-entity-sheet").assertDoesNotExist()
            ui.waitForIdle()
            ui.onNodeWithTag("held-fixture-7").performTouchInput{longClick()}
            ui.waitForIdle()
            ui.onNodeWithTag("held-context-actions").assertExists()
            save("$prefix-held-menu-bottom",fromDialog=true)
            ui.onNodeWithText("Editar avaliação",substring=true).assertExists()
            ui.onNodeWithText("Editar avaliação",substring=true).performClick()
            ui.runOnIdle { check(calls.count { it == "rating" } == 2) }
            ui.runOnIdle { page.intValue=4 }
            ui.onNodeWithTag("native-rating-modal").assertExists()
            save("$prefix-rating",fromDialog=true)
            ui.onNodeWithTag("rating-editor-save-action").performClick()
            ui.runOnIdle {check(calls.last()=="score:3.5")}
        } finally { prior?.let(AppUi::install) }
    }
}
