package com.music.aria.download

import com.music.aria.acquisition.a0.A0V2ReceivedIdentityGate
import com.music.aria.acquisition.a0.A0CjkTitleAliases
import com.music.aria.acquisition.a0.A0ArtistCreditAliases
import com.music.aria.acquisition.a0.A0CandidateRank
import java.util.Locale
import kotlin.math.abs

/** Negative evidence only. Missing/poor tags are not evidence against a
 * candidate already selected and technically validated for a catalog request.
 */
internal object A4CatalogReceiptCompatibility {
    enum class Conflict { RECORDING_ID, TITLE, ARTIST, VERSION, DURATION, ALBUM, TRACK_POSITION, DISC_POSITION }

    private val versionMarkers=setOf("live","remix","acoustic","instrumental","karaoke",
        "demo","remaster","cover")
    private val audioNoise=Regex("""(?i)\b(?:mp3|flac|wav|aac|opus|ogg|hi[- ]?res|lossless|\d{2,4}\s*(?:kbps|kbit/s|khz|bit))\b""")
    private fun useful(value:String?):String? = value?.trim()?.takeIf {
        it.isNotBlank() && it.lowercase(Locale.ROOT) !in setOf("<unknown>","unknown","unknown artist","local audio")
    }
    private fun tokens(value:String)=A0CandidateRank.tokens(value).toSet()
    private fun variants(value:String,alias:String?):List<Set<String>> =
        listOfNotNull(value,alias).map(::tokens).filter { it.isNotEmpty() }.distinct()

    fun conflicts(
        reference:A4CatalogAcquisitionReference,recordingMbid:String?,
        tags:A0V2ReceivedIdentityGate.Tags?,
        embeddedMbids:List<String> = emptyList(),
        durationMs:Long?=null,
        expectedIsrc:String?=null,
        embeddedIsrcs:List<String> = emptyList(),
        exactSourceEdition:Boolean=false,
    ):Set<Conflict> {
        val result=linkedSetOf<Conflict>()
        val normalizer=com.music.aria.data.catalog.identity.IsrcNormalizer
        val isrc=normalizer.normalize(expectedIsrc)
        val observed=normalizer.normalizeDistinct(embeddedIsrcs)
        if((recordingMbid!=null && embeddedMbids.any { !it.equals(recordingMbid,true) }) ||
            embeddedMbids.map { it.lowercase(Locale.ROOT) }.distinct().size>1 ||
            observed.size>1 || (isrc!=null && observed.any { it!=isrc }))
            result.add(Conflict.RECORDING_ID)
        val expected=reference.durationMs
        // This supplements, not replaces, the existing transfer technical gate.
        if(expected!=null && expected>0 && durationMs!=null && durationMs>0 &&
            abs(durationMs.toDouble()-expected.toDouble())>maxOf(8000.0,expected*0.05))
            result.add(Conflict.DURATION)
        val title=useful(tags?.title)
        val artist=useful(tags?.artist)
        val titleExpected=variants(reference.title,A0CjkTitleAliases.latinAlias(reference.title))+
            variants(reference.recordingTitle,A0CjkTitleAliases.latinAlias(reference.recordingTitle))
        val artistExpected=variants(reference.artist,A0ArtistCreditAliases.latinAlias(reference.artist))+
            variants(reference.recordingArtist,A0ArtistCreditAliases.latinAlias(reference.recordingArtist))
        val artistTokens=artistExpected.flatten().toSet()
        val actualTitle=title?.let { tokens(it.replace(audioNoise," "))-artistTokens }.orEmpty()
        val actualArtist=artist?.let(::tokens).orEmpty()
        if(actualTitle.isNotEmpty()) {
            val expectedVersions=titleExpected.flatten().toSet().intersect(versionMarkers)
            val actualVersions=actualTitle.intersect(versionMarkers)
            if(actualVersions.any { it !in expectedVersions })result.add(Conflict.VERSION)
            val expectedTitles=titleExpected.map { it-artistTokens-versionMarkers }.filter { it.isNotEmpty() }
            val content=actualTitle-versionMarkers
            // Different writing systems and partial/noisy tags are not an
            // automatic mismatch. Reject clearly disjoint same-script titles.
            if(content.isNotEmpty() && expectedTitles.isNotEmpty() &&
                expectedTitles.none { it.any(content::contains) } &&
                sameScript(title.orEmpty(),reference.title))
                result.add(Conflict.TITLE)
        }
        if(actualArtist.isNotEmpty() && artistExpected.isNotEmpty() &&
            artistExpected.none { it.any(actualArtist::contains) } &&
            sameScript(artist.orEmpty(),reference.artist))
            result.add(Conflict.ARTIST)
        if(exactSourceEdition) {
            // The catalog is the requested edition; a peer file may have
            // missing or noisy tags. Only a positive incompatible album or
            // explicit numeric position vetoes the selected candidate.
            val suffix=Regex("(?i)\\s+[-–—]\\s+(?:Single|EP)$")
            val expectedAlbum=reference.album.replace(suffix,"")
            val observedAlbum=useful(tags?.album)?.replace(suffix,"")
            if(observedAlbum!=null && sameScript(observedAlbum,expectedAlbum)) {
                val assessed=com.music.aria.acquisition.a0.A0CanonicalAlbumPolicy.assess(
                    com.music.aria.acquisition.a0.A0CanonicalAlbumPolicy.Target(expectedAlbum),
                    com.music.aria.acquisition.a0.A0CanonicalAlbumPolicy.Claim(observedAlbum))
                if(assessed.status==com.music.aria.acquisition.a0.A0CanonicalAlbumPolicy.Status.CONFLICTING_CLAIM)
                    result.add(Conflict.ALBUM)
            }
            fun position(raw:String?):Int?=raw?.trim()?.takeIf {
                it.matches(Regex("[0-9]{1,4}(?:/[0-9]{1,4})?"))
            }?.substringBefore('/')?.toIntOrNull()?.takeIf { it>0 }
            val track=position(tags?.trackPosition)
            val disc=position(tags?.discPosition)
            if(reference.track!=null && track!=null && track!=reference.track)result.add(Conflict.TRACK_POSITION)
            if(reference.disc!=null && disc!=null && disc!=reference.disc)result.add(Conflict.DISC_POSITION)
        }
        return result
    }

    private fun sameScript(a:String,b:String):Boolean {
        fun scripts(value:String)=value.codePoints().toArray()
            .filter { Character.isLetter(it) }
            .map { Character.UnicodeScript.of(it) }
            .filter { it!=Character.UnicodeScript.COMMON && it!=Character.UnicodeScript.INHERITED }.toSet()
        return scripts(a).intersect(scripts(b)).isNotEmpty()
    }
}
