package com.music.aria.ui.screens

import android.app.Application
import com.music.aria.data.providers.*
import com.music.aria.data.providers.ProviderCapability.*
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.UiState
import com.music.aria.ui.musicShelves
import kotlinx.coroutines.runBlocking
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.music.aria.ui.theme.AriaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34],qualifiers="pt-rBR-w393dp-h852dp-xxhdpi")
// Offline UI fixture. The Android app bundles conscrypt-android, not a host JNI library.
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusicExperiencePreviewTest {
    @get:Rule val ui=createComposeRule()

    private lateinit var host:View

    private fun save(name:String) {
        ui.waitForIdle()
        val target=File("build/music-preview/$name.png")
        checkNotNull(target.parentFile).mkdirs()
        // Robolectric has no physical display callback for PixelCopy.
        val bitmap=ui.runOnIdle {
            check(host.isLaidOut && host.width>0 && host.height>0)
            Bitmap.createBitmap(host.width,host.height,Bitmap.Config.ARGB_8888).also {
                host.draw(Canvas(it))
            }
        }
        val colors=mutableSetOf<Int>()
        for(y in 0 until bitmap.height step 5) for(x in 0 until bitmap.width step 5) {
            colors.add(bitmap.getPixel(x,y))
        }
        check(colors.size>16) { "Empty frame: $name" }
        val dark=name.startsWith("dark-")
        val background=if(dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        val edge=bitmap.getPixel(2,bitmap.height/2)
        check(contrast(edge,background)<1.12) { "Wrong root background: $name, pixel=${Integer.toHexString(edge)}" }
        if(name.endsWith("DOWNLOADS") || name.endsWith("ORDER")) {
            requireInk(bitmap,"music-experience-header-title",background)
            val group=android.graphics.Color.parseColor(if(dark) "#1C1C1E" else "#F2F2F7")
            if(name.endsWith("DOWNLOADS")) {
                requireInk(bitmap,"music-status-Qualidade",group)
                requireInk(bitmap,"music-status-Destino",group)
            } else requireInk(bitmap,"music-priority-Spotify",group)
        }
        target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }

    private fun contrast(a:Int,b:Int):Double {
        fun luminance(c:Int):Double {
            fun channel(x:Int):Double {
                val v=x/255.0
                return if(v<=0.04045) v/12.92 else Math.pow((v+0.055)/1.055,2.4)
            }
            return 0.2126*channel(android.graphics.Color.red(c))+
                0.7152*channel(android.graphics.Color.green(c))+
                0.0722*channel(android.graphics.Color.blue(c))
        }
        val x=luminance(a);val y=luminance(b)
        return (maxOf(x,y)+0.05)/(minOf(x,y)+0.05)
    }

    private fun requireInk(bitmap:Bitmap,tag:String,background:Int) {
        val r=ui.onNodeWithTag(tag,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        val x0=r.left.toInt().coerceIn(0,bitmap.width-1)
        val y0=r.top.toInt().coerceIn(0,bitmap.height-1)
        val x1=r.right.toInt().coerceIn(x0+1,bitmap.width)
        val y1=r.bottom.toInt().coerceIn(y0+1,bitmap.height)
        var count=0
        for(y in y0 until y1) for(x in x0 until x1) {
            if(contrast(bitmap.getPixel(x,y),background)>=4.5) count++
        }
        check(count>=12) { "Missing legible rendered text: $tag ($count contrast pixels)" }
    }

    @Test fun featuresRetainGrantsAndRevokeOnlyAffectedTickets()=runBlocking {
        val prefs=org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("music-test",0)
        val a=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val b=BuiltInProviderKeys.SPOTIFY
        val c=BuiltInProviderKeys.YOUTUBE_MUSIC
        val caps=setOf(CATALOG_SEARCH,ARTIST_ARTWORK,EDITORIAL_DISCOGRAPHY)
        val descriptors=listOf(a,b,c).map{ProviderDescriptor(it,caps,ProviderReadiness.READY)}
        val original=listOf(ProviderChoice(b,true,0),ProviderChoice(c,false,1),ProviderChoice(a,true,2))
        var saved=setOf(MusicFeature.AUTO)
        fun create()=ProviderCapabilitySession(ProviderPreferenceStore(prefs),descriptors,saved,
            saveFeatures={saved=it;true})
        val session=create()
        check(session.initialize(mapOf(CATALOG_SEARCH to original,ARTIST_ARTWORK to original,
            EDITORIAL_DISCOGRAPHY to emptyList())))
        fun keys()=session.gate.ordered(CATALOG_SEARCH).map{it.key}
        check(keys()==listOf(b,a))
        val art=checkNotNull(session.gate.open(ARTIST_ARTWORK,a))
        val search=checkNotNull(session.gate.open(CATALOG_SEARCH,a))
        check(session.setFeature(MusicFeature.PORTRAITS,false))
        check(!session.gate.accept(art) && session.gate.accept(search))
        check(session.setFeature(MusicFeature.AUTO,true))
        check(keys()==listOf(a,b))
        check(session.gate.ordered(EDITORIAL_DISCOGRAPHY).isEmpty())
        check(session.state.value.configured[CATALOG_SEARCH]==original)
        val reloaded=create()
        check(reloaded.initialize(emptyMap()))
        check(reloaded.gate.open(ARTIST_ARTWORK,a)==null)
        check(reloaded.gate.open(CATALOG_SEARCH,c)==null)
        check(reloaded.setFeature(MusicFeature.AUTO,false))
        check(reloaded.gate.ordered(CATALOG_SEARCH).first().key==b)
        check(!reloaded.prioritize(CATALOG_SEARCH,c))
        check(reloaded.prioritize(CATALOG_SEARCH,a))
        check(reloaded.gate.ordered(CATALOG_SEARCH).first().key==a)
    }

    @Test fun sectionFiltersPreserveUnrelatedSections(){
        val roles=listOf(CatalogShelfRole.HOME_STATIONS,CatalogShelfRole.GENRE_STATIONS,
            CatalogShelfRole.HOME_DISCOVERY,CatalogShelfRole.HOME_RELEASES)
        val all=UiState.Success(roles.map{HomeShelf(it.name,emptyList(),catalogRole=it)})
        val visible=all.musicShelves(setOf(MusicFeature.STATIONS,MusicFeature.DISCOVERY))
        check(visible is UiState.Success && visible.data.single().catalogRole==CatalogShelfRole.HOME_RELEASES)
    }

    @Test fun downloadSettingsUseNativeRoute() {
        var destination:String?=null
        ui.setContent {
            AriaTheme(darkTheme=true) {
                MusicExperienceContent(MusicPanel.ROOT,emptySet(),{},{},MusicChoice.entries.toSet(),
                    emptyList(),onNavigate={destination=it;true}) { _,_ -> error("Unexpected nested page") }
            }
        }
        ui.onNodeWithTag("open-LIBRARY").performScrollTo().performClick()
        ui.onNodeWithText("Opções de download").performScrollTo().performClick()
        ui.runOnIdle { check(destination=="Opções de download") }
    }

    @Test fun darkPanels() = panels(true)

    @Test @Config(qualifiers="pt-rBR-w360dp-h800dp-xxhdpi")
    fun compactLight() = panels(false)

    private fun panels(dark:Boolean) {
        val page=androidx.compose.runtime.mutableStateOf(MusicPanel.ROOT)
        val prefix=if(dark) "dark-" else "light-"
        ui.setContent {
            host=LocalView.current
            AriaTheme(darkTheme=dark) {
                androidx.compose.runtime.key(page.value) { MusicExperiencePreview(page.value) }
            }
        }
        MusicPanel.entries.forEach { panel ->
            ui.runOnIdle { page.value=panel }
            ui.onNodeWithText(panel.title).assertExists()
            if(panel==MusicPanel.ART) ui.onNodeWithTag("PORTRAITS").performScrollTo()
            if(panel==MusicPanel.RADIO) ui.onNodeWithTag("CONTINUE").performScrollTo()
            save(prefix+panel.name)
            if(panel==MusicPanel.LIBRARY) {
                ui.onNodeWithText("Opções de download").performScrollTo().performClick()
                ui.onNodeWithTag("WIFI").assertExists()
                save(prefix+"DOWNLOADS")
            }
            if(panel==MusicPanel.ADVANCED) {
                ui.onNodeWithText("Automática").assertDoesNotExist()
                ui.onNodeWithTag("AUTO").performClick()
                ui.onNodeWithText("Busca").assertExists()
                save(prefix+"CUSTOM")
                ui.onNodeWithText("Discografia").performScrollTo().performClick()
                ui.onNodeWithText("Spotify").performClick()
                save(prefix+"ORDER")
            }
        }
    }

    @Test fun quickStation() = checkShortcut("STATIONS","RADIO")
    @Test fun quickDiscovery() = checkShortcut("DISCOVERY","CATALOG")
    @Test fun sharedStrategy() = checkShortcut("AUTO","ADVANCED")

    private fun checkShortcut(option:String,page:String) {
        ui.setContent { AriaTheme(darkTheme=true) { MusicExperiencePreview() } }
        ui.onNodeWithTag("quick-"+option).assertIsOn().performClick()
        ui.onNodeWithTag("open-"+page).performScrollTo().performClick()
        ui.onNodeWithTag(option).performScrollTo().assertIsOff()
    }

}
