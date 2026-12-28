package com.music.aria.ui.screens

import android.app.Application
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
        target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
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
