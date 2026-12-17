package com.music.aria.download

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** The catalog supplies names and positions; a peer filename supplies neither.
 * Each directory is a separately validated segment, not a relative path.
 */
internal object A4CatalogStorageLayout {
    private val extensions=setOf("mp3","flac","wav","aac","m4a","opus","ogg")
    private val reserved=Regex("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?$")
    private val unsafe=Regex("""[\\/:*?"<>|\p{Cc}\p{Cf}]""")
    private fun digest(value:String)=MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8)).take(6)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun segment(raw:String?,fallback:String):String {
        val original=Normalizer.normalize(raw.orEmpty(),Normalizer.Form.NFC).trim()
        var clean=original.replace(unsafe,"_").trim().trimEnd('.',' ')
        if(clean.isBlank() || clean=="." || clean=="..")clean=fallback
        if(reserved.matches(clean) || clean.startsWith("."))clean="_$clean"
        // Truncation/sanitization must not silently collapse distinct labels.
        val changed=clean!=original && original.isNotBlank()
        val suffix=if(changed || clean.toByteArray(Charsets.UTF_8).size>120)
            " [${digest(original)}]" else ""
        val limit=120-suffix.toByteArray(Charsets.UTF_8).size
        val out=StringBuilder()
        var bytes=0
        for(cp in clean.codePoints().toArray()) {
            val value=String(Character.toChars(cp))
            val n=value.toByteArray(Charsets.UTF_8).size
            if(bytes+n>limit)break
            out.append(value);bytes+=n
        }
        return out.toString().trimEnd('.',' ')+suffix
    }

    fun validSegment(value:String):Boolean =
        value.isNotBlank() && value.length<=150 && value.toByteArray(Charsets.UTF_8).size<=150 &&
            value==value.trim() && !value.startsWith(".") && !value.endsWith(".") &&
            !unsafe.containsMatchIn(value) && !reserved.matches(value)

    data class Release(
        val genre:String?,
        val subgenre:String?,
        val artist:String,
        val type:String?,
        val title:String,
        val multiDisc:Boolean,
    ) {
        fun directories():List<String> = listOf(
            segment(genre,"Sem gênero"),
            segment(subgenre,"Sem subgênero"),
            segment(artist,"Artista desconhecido"),
            when(type?.lowercase(Locale.ROOT)) {
                "album" -> "Álbuns"
                "ep" -> "EPs"
                "single" -> "Singles"
                else -> "Lançamentos"
            },
            segment(title,"Lançamento desconhecido"),
        )
    }

    data class Plan(val directories:List<String>,val fileName:String) {
        init {
            require(directories.size<=6 && directories.all(::validSegment))
            require(fileName.length in 1..180 && validSegment(fileName) &&
                fileName.substringAfterLast('.').lowercase(Locale.ROOT) in extensions)
        }
        fun relativePath(root:String):String {
            require(root.endsWith("/") && root.split('/').dropLast(1).all(::validSegment))
            return root+directories.joinToString("/",postfix=if(directories.isEmpty())"" else "/")
        }
    }

    fun plan(release:Release,title:String,track:Int?,disc:Int?,extension:String,
        assignedDirectories:List<String> = release.directories()):Plan {
        val ext=extension.lowercase(Locale.ROOT)
        require(ext in extensions)
        require(assignedDirectories.size==5 && assignedDirectories.all(::validSegment))
        val prefix=track?.takeIf { it in 1..9999 }?.toString()?.padStart(2,'0')?.let { "$it - " }.orEmpty()
        val dirs=if(release.multiDisc || (disc?:1)>1) {
            assignedDirectories+("Disco "+requireNotNull(disc?.takeIf { it in 1..999 }))
        } else assignedDirectories
        return Plan(dirs,prefix+segment(title,"Faixa sem título")+"."+ext)
    }
}
