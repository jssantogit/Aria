package com.music.aria.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.music.aria.ui.icons.PlaylistEditorIcons
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest

// Original Aria cover treatments, using a shared palette for draft and persisted art.
// No screenshot or prototype asset is packaged.
private val composerCoverPalettes = listOf(
    listOf(Color(0xFF0B1735), Color(0xFF526280), Color(0xFFFFB546)),
    listOf(Color(0xFF612432), Color(0xFFC67362), Color(0xFFEFD4A4)),
    listOf(Color(0xFF132D30), Color(0xFF2D7A65), Color(0xFFA3C8A7)),
    listOf(Color(0xFF262043), Color(0xFF69588D), Color(0xFFD3B9CA)),
    listOf(Color(0xFF142F4D), Color(0xFF267F9E), Color(0xFFAFF1ED)),
    listOf(Color(0xFF39251E), Color(0xFF9B5736), Color(0xFFE9BA80)),
    listOf(Color(0xFF22242A), Color(0xFF585E69), Color(0xFFB4BDCD)),
)
private fun designColors(style:Int) = composerCoverPalettes[(style-1).coerceIn(0,composerCoverPalettes.lastIndex)]

/** Each selected design is materialized only when saving a playlist. */
internal fun persistComposerDesignedCover(context:Context, title:String, style:Int):String {
    val key=MessageDigest.getInstance("SHA-256").digest("aria-cover-v2:$style:$title".toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    val dir=File(context.filesDir,"playlist-covers").apply { mkdirs() }
    val file=File(dir,"$key.png")
    if(!file.exists()) {
        val bmp=Bitmap.createBitmap(720,720,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(bmp)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            val colors=designColors(style)
            paint.shader=LinearGradient(0f,0f,0f,720f,listOf(colors[0],colors[1],colors[1]).map{it.toArgb()}.toIntArray(),null,Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,720f,720f,paint)
            paint.shader=RadialGradient(720f*.14f,720f*1.04f,720f*.92f,
                intArrayOf(colors[2].toArgb(),colors[2].copy(alpha=0f).toArgb()),null,Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,720f,720f,paint)
            paint.shader=RadialGradient(720f*.90f,720f*.83f,720f*.72f,
                intArrayOf(colors[2].copy(alpha=.55f).toArgb(),colors[2].copy(alpha=0f).toArgb()),null,Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,720f,720f,paint)
            paint.shader=null;paint.color=android.graphics.Color.WHITE
            paint.textSize=70f;paint.typeface=Typeface.create("sans-serif",Typeface.BOLD)
            var remaining=title.trim().ifBlank{"Playlist"}
            var y=100f
            repeat(4) {
                if(remaining.isNotEmpty()) {
                    val count=paint.breakText(remaining,true,610f,null).coerceAtLeast(1)
                    val prefix=remaining.take(count)
                    val split=if(count<remaining.length && prefix.contains(' '))prefix.lastIndexOf(' ').coerceAtLeast(1) else count
                    canvas.drawText(remaining.take(split).trim(),50f,y,paint)
                    remaining=remaining.drop(split).trimStart();y+=78f
                }
            }
            val tmp=File.createTempFile("cover-",".png",dir)
            try {
                tmp.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) }
                if(!tmp.renameTo(file) && !file.exists()) error("Não foi possível salvar a capa")
            } finally { tmp.delete() }
        } finally { bmp.recycle() }
    }
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file).toString()
}

@Composable
internal fun ComposerCoverCarousel(title:String, uri:String?, rows:List<V2DisplayRow>,
    design:Int?, onDesignChange:(Int?)->Unit, onChoosePhoto:()->Unit,onChooseAutomatic:()->Unit) {
    val autoIndex=composerCoverPalettes.size+1
    val initial=design?.coerceIn(1,composerCoverPalettes.size) ?: if(uri!=null)0 else autoIndex
    val pager=rememberPagerState(initialPage=initial,pageCount={autoIndex+1})
    val scope=rememberCoroutineScope()
    var lastSettled by remember{mutableIntStateOf(initial)}
    val latestChange by rememberUpdatedState(onDesignChange)
    val latestAutomatic by rememberUpdatedState(onChooseAutomatic)
    var previousUri by remember{mutableStateOf(uri)}
    LaunchedEffect(pager.settledPage) {
        if(pager.settledPage!=lastSettled) {
            lastSettled=pager.settledPage
            if(pager.settledPage==autoIndex)latestAutomatic()
            else latestChange(pager.settledPage.takeIf { it in 1..composerCoverPalettes.size })
        }
    }
    LaunchedEffect(uri) {
        if(uri!=null && uri!=previousUri && design==null && pager.currentPage!=0) {
            // Newly selected photo from the document picker becomes visible.
            pager.scrollToPage(0)
        }
        previousUri=uri
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=18.dp)) {
        val size=minOf(180.dp,maxWidth*.65f)
        val railWidth=maxWidth+32.dp
        HorizontalPager(state=pager,pageSize=PageSize.Fixed(size), modifier=Modifier.requiredWidth(railWidth),
            pageSpacing=16.dp,contentPadding=PaddingValues(horizontal=(railWidth-size)/2)) { i ->
            Box(Modifier.size(size).clip(RoundedCornerShape(10.dp))
                .background(if(i==0) MaterialTheme.colorScheme.onSurface.copy(alpha=.09f)
                    else MaterialTheme.colorScheme.surfaceVariant)
                .clickable {
                    if(i==0)onChoosePhoto() else scope.launch{pager.animateScrollToPage(i)}
                }.semantics{contentDescription=if(i==0)"Escolher imagem" else if(i==autoIndex)"Capa automática" else "Design de capa $i"},
                contentAlignment=Alignment.Center) {
                if(i==0) {
                    if(uri!=null)AsyncImage(model=uri,contentDescription=null,modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                    Box(Modifier.size(62.dp).clip(CircleShape).background(Color.Black),contentAlignment=Alignment.Center) {
                        Icon(PlaylistEditorIcons.Artwork,null,tint=Color.White,modifier=Modifier.size(28.dp))
                    }
                } else if(i==autoIndex) {
                    if(rows.isNotEmpty())CanonicalPlaylistCoverArt(rows=rows,modifier=Modifier.fillMaxSize())
                    else Icon(PlaylistEditorIcons.Music,null,modifier=Modifier.size(50.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    ComposeCanvas(Modifier.fillMaxSize()) {
                        val colors=designColors(i)
                        drawRect(Brush.verticalGradient(listOf(colors[0],colors[1],colors[1])))
                        drawRect(Brush.radialGradient(listOf(colors[2],colors[2].copy(alpha=0f)),
                            center=Offset(this.size.width*.14f,this.size.height*1.04f),radius=this.size.width*.92f))
                        drawRect(Brush.radialGradient(listOf(colors[2].copy(alpha=.55f),colors[2].copy(alpha=0f)),
                            center=Offset(this.size.width*.90f,this.size.height*.83f),radius=this.size.width*.72f))
                    }
                    Text(title.ifBlank{"Playlist"},modifier=Modifier.align(Alignment.TopStart).padding(13.dp),
                        style=MaterialTheme.typography.titleLarge.copy(fontSize=20.sp,fontWeight=FontWeight.Bold,lineHeight=22.sp),
                        color=Color.White,maxLines=4,overflow=TextOverflow.Ellipsis)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.Center) {
        Box(Modifier.size(24.dp).clickable{onChoosePhoto()}.testTag("playlist-cover-edit-action")
            .semantics{contentDescription="Escolher capa"},contentAlignment=Alignment.Center) {
            Icon(PlaylistEditorIcons.Artwork,null,modifier=Modifier.size(14.dp),tint=MaterialTheme.colorScheme.onSurface)
        }
        (1..autoIndex).forEach { i ->
            Box(Modifier.size(18.dp).clickable{scope.launch{pager.animateScrollToPage(i)}}.semantics{selected=pager.currentPage==i},
                contentAlignment=Alignment.Center) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha=if(pager.currentPage==i)1f else .32f)))
            }
        }
    }
}
