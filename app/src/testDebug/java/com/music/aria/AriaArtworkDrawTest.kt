package com.music.aria

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.decode.Decoder
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34],qualifiers="pt-rBR-w393dp-h852dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AriaArtworkDrawTest {
    @get:Rule val ui=createComposeRule()
    private lateinit var host:View
    private fun now()=System.nanoTime()/1_000_000L
    private val providers=listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB,BuiltInProviderKeys.SPOTIFY,
        BuiltInProviderKeys.YOUTUBE_MUSIC,BuiltInProviderKeys.ITUNES,BuiltInProviderKeys.COVER_ART_ARCHIVE)
    @Test fun coldAndWarm(){
        val dir=System.getenv("ARIA_ART_SAMPLE")
        Assume.assumeTrue(dir!=null)
        val files=File(checkNotNull(dir)).listFiles().orEmpty().filter{it.name.startsWith("case-")}.sorted()
        check(files.isNotEmpty())
        val report=File("build/cover-report/timing.tsv")
        report.parentFile.mkdirs()
        report.writeText("case\tmode\trows\tdrawn\tfirst_ms\tall_ms\terrors\tfallbacks\n")
        val detail=File("build/cover-report/attempts.tsv")
        detail.writeText("case\tmode\tsource\tcache\tload_ms\tbefore_decode_ms\tdecode_to_success_ms\n")
        val context=org.robolectric.RuntimeEnvironment.getApplication()
        var label=""
        // Initialise the native decoder on the Android test thread before
        // the first concurrent set of real Coil requests.
        val bytes=java.io.ByteArrayOutputStream()
        val sample=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888)
        // Exercise the JNI NIO bridge as well as BitmapFactory. Decoding
        // a byte array alone does not initialise the direct buffer path.
        val pixels=java.nio.ByteBuffer.allocateDirect(sample.byteCount)
        sample.copyPixelsToBuffer(pixels)
        pixels.rewind()
        sample.copyPixelsFromBuffer(pixels)
        check(sample.compress(Bitmap.CompressFormat.JPEG,90,bytes))
        val encoded=bytes.toByteArray()
        checkNotNull(android.graphics.BitmapFactory.decodeByteArray(encoded,0,encoded.size))
        val buffer=java.nio.ByteBuffer.allocateDirect(encoded.size)
        buffer.put(encoded)
        buffer.flip()
        val nioSource=android.graphics.ImageDecoder.createSource(buffer)
        val decoded=android.graphics.ImageDecoder.decodeBitmap(nioSource){decoder,_,_->
            decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }
        check(decoded.width==8 && decoded.height==8)
        val client=artworkHttpClient()
        // Test-only: isolate Robolectric native decodes, keeping HTTP parallel.
        val loader=ImageLoader.Builder(context)
            .decoderCoroutineContext(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1))
            .components{
            add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory={client}))
        }.eventListenerFactory(object:coil3.EventListener.Factory{
            override fun create(request:ImageRequest)=object:coil3.EventListener(){
                val run=label
                val start=now()
                var decode=-1L
                override fun decodeStart(request:ImageRequest,decoder:Decoder,options:Options){decode=now()}
                override fun onError(request:ImageRequest,result:coil3.request.ErrorResult){
                    val code=com.music.aria.data.catalog.metadata.catalogCoverFailureCategory(result.throwable)
                    val size=if(request.data.toString().contains("100x100"))"thumb" else "normal"
                    synchronized(detail){detail.appendText(listOf(run,source(request),code+"_"+size,now()-start,-1,-1).joinToString("\t")+"\n")}
                }
                private fun source(request:ImageRequest):String {
                    val hostName=runCatching{java.net.URI(request.data.toString()).host}.getOrNull().orEmpty()
                    return when{
                        hostName.endsWith(".mzstatic.com")->"apple"
                        hostName.endsWith(".scdn.co")||hostName.endsWith(".spotifycdn.com")->"spotify"
                        hostName.endsWith(".googleusercontent.com")||hostName.endsWith(".ytimg.com")->"ytm"
                        hostName.endsWith("archive.org")||hostName.endsWith("coverartarchive.org")->"caa"
                        else->"other"
                    }
                }
                override fun onSuccess(request:ImageRequest,result:SuccessResult){
                    val finish=now()
                    synchronized(detail){detail.appendText(listOf(run,source(request),result.dataSource,finish-start,
                        if(decode<0)-1 else decode-start,if(decode<0)-1 else finish-decode).joinToString("\t")+"\n")}
                }
            }
        }).build()
        var screen by mutableStateOf<@Composable ()->Unit>({})
        ui.setContent{host=LocalView.current;screen()}
        val canvas=Canvas(Bitmap.createBitmap(1100,1650,Bitmap.Config.ARGB_8888))
        var total=0
        try {
            files.forEachIndexed{_,file->
                val case=file.name.removePrefix("case-")
                searchCoverBackoff.reset()
                val rows=file.readLines().map{line->line.split('\t').mapNotNull{field->
                    val p=providers.singleOrNull{it.providerId==field.substringBefore('=')}?:return@mapNotNull null
                    SearchArtworkSource(p,field.substringAfter('='))
                }}
                if(rows.isEmpty())return@forEachIndexed
                loader.memoryCache?.clear()
                loader.diskCache?.clear()
                for(mode in listOf("cold","warm","disk")){
                    if(mode=="disk"){loader.memoryCache?.clear();searchCoverBackoff.reset()}
                    label="$case\t$mode"
                    val draws=ConcurrentHashMap<Int,Long>()
                    val errors=AtomicInteger()
                    val retries=AtomicInteger()
                    val failures=AtomicInteger()
                    val start=now()
                    ui.runOnIdle{
                        screen={
                            key(case,mode){
                                Column {
                                    rows.forEachIndexed{i,sources->
                                        val image by produceState<coil3.BitmapImage?>(null){
                                            var attempts=0
                                            value=firstDecodedCover(sources,providers,{true},{null}){url->
                                                if(attempts++>0)retries.incrementAndGet()
                                                loadRowImage(context,loader,url).also{if(it==null)errors.incrementAndGet()}
                                            }
                                            if(value==null)failures.incrementAndGet()
                                        }
                                        Box(Modifier.size(52.dp)){
                                            image?.let{Image(it.bitmap.asImageBitmap(),null,Modifier.fillMaxSize().drawWithContent{
                                                drawContent()
                                                draws.putIfAbsent(i,now()-start)
                                            })}
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ui.waitUntil(timeoutMillis=30000){
                        if(draws.size+failures.get()<rows.size)ui.runOnUiThread{host.draw(canvas)}
                        draws.size+failures.get()==rows.size
                    }
                    report.appendText(listOf(case,mode,rows.size,draws.size,draws.values.minOrNull()?:-1,
                        if(draws.size==rows.size)draws.values.maxOrNull() else -1,errors.get(),retries.get()).joinToString("\t")+"\n")
                    total+=draws.size
                    ui.runOnIdle{screen={}}
                    ui.waitForIdle()
                }
            }
            check(total>0){"No image reached draw"}
        }finally{loader.shutdown()}
    }
}
