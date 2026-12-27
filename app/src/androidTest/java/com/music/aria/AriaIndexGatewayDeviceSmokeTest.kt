package com.music.aria

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.aria.data.catalog.metadata.*
import com.music.aria.ui.AriaPagedGenreModule
import com.music.aria.ui.appendAriaPagedModule
import com.music.aria.ui.ariaPagedGenreShelves
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Device-only integration. The CI injects a temporary access/refresh session into
 * the installed debug app's sandbox via run-as; no secrets are compiled into APKs. */
@RunWith(AndroidJUnit4::class)
class AriaIndexGatewayDeviceSmokeTest {
    @Test fun appRuntimeReadsRealSignedGenrePagesOnAndroid(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val sessionFile=File(context.filesDir,"aria-live-session.json")
        val vault=AriaIndexCredentialVault(context)
        try{
            assertTrue("temporary session not provided",sessionFile.isFile)
            val obj=Json.parseToJsonElement(sessionFile.readText()) as JsonObject
            fun str(k:String)=requireNotNull((obj[k] as? JsonPrimitive)?.takeIf{it.isString}?.content)
            fun long(k:String)=requireNotNull((obj[k] as? JsonPrimitive)?.longOrNull)
            assertTrue("session vault rejected",vault.storeGateway(AriaGatewaySession(str("token"),long("expires_at"),str("refresh_token"),long("refresh_expires_at"))))
            sessionFile.delete()
            MusicBrainzIndexAndroidRuntime.configure(context)
            val runtime=requireNotNull(MusicBrainzIndexAndroidRuntime.current())
            val session=runtime.prepareStaticGenre{true}
            assertNotNull("actual Android runtime channel admission failed",session)
            val reader=requireNotNull(session)
            for(label in listOf("k-pop","progressive metal")){
                val modules=mutableListOf<AriaPagedGenreModule>()
                for(kind in listOf("artists","albums","singles_eps","tracks")){
                    val route=requireNotNull(reader.route(null,label,kind))
                    val first=reader.page(route,null)
                    assertNotNull("$label/$kind first page",first)
                    val p=requireNotNull(first)
                    assertTrue("$label/$kind total",p.total>20)
                    val second=reader.page(route,requireNotNull(p.next))
                    assertNotNull("$label/$kind second page",second)
                    val m=requireNotNull(appendAriaPagedModule(null,route,kind,p))
                    modules+=requireNotNull(appendAriaPagedModule(m,route,kind,requireNotNull(second)))
                }
                val shelves=ariaPagedGenreShelves(emptyList(),modules)
                for(title in listOf("Artistas","Álbuns","Singles e EPs","Faixas")){
                    assertEquals("$label/$title visible",20,shelves.single{it.title==title}.items.size)
                }
            }
            android.util.Log.i("AriaIndexDeviceSmoke","ARIA_ANDROID_DEVICE_FRAMED_VERIFIED")
        }finally{
            sessionFile.delete()
            vault.clearGateway()
        }
    }
}
