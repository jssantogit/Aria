package com.music.aria.ui.screens

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.music.aria.R
import com.music.aria.auth.AuthStore
import com.music.aria.data.settings.AppSettings
import com.music.aria.ui.LocalReduceAnimations
import com.music.aria.ui.components.FrostedTopBar
import com.music.aria.ui.components.topBarContentPadding
import com.music.aria.ui.theme.AriaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Mounts the actual SettingsScreen and the same compact Back chrome as MainActivity.
 * Preferences and callbacks are isolated in Robolectric; no account, downloads or playback. */
@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34],qualifiers="pt-rBR-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeSettingsRoutesPreviewTest {
    @get:Rule val ui=createComposeRule()
    private lateinit var host: View

    @Test fun darkRoutes() = routes(true)
    @Test @Config(qualifiers="pt-rBR-w360dp-h800dp-xxhdpi")
    fun lightRoutes() = routes(false)

    private fun routes(dark:Boolean) {
        val context=RuntimeEnvironment.getApplication()
        // A fresh test-local preference store, never a production account.
        AppSettings.init(context, AuthStore(context.getSharedPreferences("native_settings_fixture_auth",Context.MODE_PRIVATE)))
        AppSettings.setReduceAnimation(true)
        val section=mutableStateOf<SettingsSection?>(null)
        val prefix=if(dark) "dark" else "light"
        ui.setContent {
            host=LocalView.current
            AriaTheme(darkTheme=dark) {
                CompositionLocalProvider(LocalReduceAnimations provides true) {
                    Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize()) {
                            val current=section.value
                            SettingsScreen(windowWidth=LocalConfiguration.current.screenWidthDp.dp,selectedSection=current,
                                compactDetailChrome=current!=null,onSelectSection={section.value=it},
                                onAccountScrobbling={},onEqualizer={},onOpenReplay={},onOpenDiagnostics={},
                                onLyricsSources={},onTranslationLanguage={},onSources={},onSoulseek={},
                                onListenTogether={},onSpotifyCanvasAuth={},onAppLanguage={},onEditSignatureApi={},
                                contentPadding=PaddingValues(top=topBarContentPadding(),bottom=24.dp))
                            FrostedTopBar(title=current?.let{context.getString(it.titleRes)}.orEmpty(),
                                scrolled=current!=null,transparentBackdrop=true,artworkPageChrome=true,
                                onBack=if(current==null)null else ({section.value=null}),
                                showActions=false,alwaysShowCenteredTitle=current!=null)
                        }
                    }
                }
            }
        }
        val destinations=SettingsNavigation.groups.flatMap{it.sections}.filter{it!=SettingsSection.SOURCES}
        check(destinations.size==11)
        for(destination in destinations) {
            ui.onNodeWithTag("settings-category-${destination.name}").performScrollTo().performClick()
            ui.onNodeWithTag("native-settings-centered-title").assertTextEquals(context.getString(destination.titleRes))
            ui.onNodeWithTag("native-settings-detail-title").assertDoesNotExist()
            save("$prefix-settings-${destination.name.lowercase(java.util.Locale.ROOT)}")
            ui.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
            ui.onNodeWithTag("native-settings-root-title").assertExists()
        }
    }

    private fun save(name:String) {
        ui.waitForIdle()
        val target=File("build/settings-routes-preview/$name.png")
        checkNotNull(target.parentFile).mkdirs()
        val bitmap=ui.runOnIdle {
            check(host.isLaidOut && host.width>0 && host.height>0)
            Bitmap.createBitmap(host.width,host.height,Bitmap.Config.ARGB_8888).also { host.draw(Canvas(it)) }
        }
        val colors=mutableSetOf<Int>()
        for(y in 0 until bitmap.height step 8) for(x in 0 until bitmap.width step 8) colors.add(bitmap.getPixel(x,y))
        check(colors.size>16) { "Empty capture: $name" }
        target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        bitmap.recycle()
    }
}
