package com.music.aria.acquisition.a0

import java.text.Normalizer
import java.util.Locale

/**
 * A read-only album-claim gate. A peer's metadata or folder is not a
 * MusicBrainz Release identity and cannot authenticate the actual audio.
 *
 * It is deliberately separate from the #178 catalogue adapter and from
 * the existing live/manual preflight-v4. No networking or transfers here.
 */
internal object A0CanonicalAlbumPolicy {
    data class Target(
        val requestedAlbum: String?,
        val exactReleaseMbid: String? = null,
        val expectedArtist: String? = null,
    )
    enum class ClaimSource { EXPLICIT_ALBUM_FIELD, DIRECTORY_HINT }
    data class Claim(
        /** Untrusted, peer-declared album label or immediate album folder. */
        val advertisedAlbum: String?,
        val source: ClaimSource = ClaimSource.EXPLICIT_ALBUM_FIELD,
    )
    enum class Status {
        UNCONSTRAINED,
        MATCHING_CLAIM_UNVERIFIED,
        INCONCLUSIVE_MANUAL,
        CONFLICTING_CLAIM,
    }
    enum class Reason {
        NO_ALBUM_CONSTRAINT,
        MATCHING_NAME_IS_UNVERIFIED,
        ALBUM_NOT_ADVERTISED,
        ALBUM_CLAIM_CONFLICT,
        ALBUM_HINT_GENERIC, ALBUM_HINT_COMPOSITE,
        UNTRUSTED_FORMAT_CONTROL,
        EXACT_RELEASE_NOT_PROVEN,
    }
    data class Assessment(
        val status: Status,
        val reason: Reason,
    ) {
        /** Scoring decisions never authorize any P/F or SAF operation. */
        val authorizesTransfer: Boolean get() = false
    }

    fun assess(target: Target, claim: Claim): Assessment {
        val expected = normalize(target.requestedAlbum)
        if (expected.isEmpty()) {
            return Assessment(Status.UNCONSTRAINED, Reason.NO_ALBUM_CONSTRAINT)
        }
        if (claim.advertisedAlbum.orEmpty().any(::hasDisplayControl)) {
            return Assessment(Status.INCONCLUSIVE_MANUAL, Reason.UNTRUSTED_FORMAT_CONTROL)
        }
        val observed = normalize(claim.advertisedAlbum)
        // Canonical bilingual artist credit can use its complete Latin
        // name as a narrowly bounded spelling, never a generic substring.
        val latinAlias = target.expectedArtist?.let(
            A0ArtistCreditAliases::latinAlias)?.let(::normalize).orEmpty()
        if (observed.isEmpty()) {
            return Assessment(Status.INCONCLUSIVE_MANUAL, Reason.ALBUM_NOT_ADVERTISED)
        }
        if (claim.source == ClaimSource.DIRECTORY_HINT &&
            (observed == normalize(target.expectedArtist) ||
                (latinAlias.isNotEmpty() && observed==latinAlias) ||
                observed in genericFolders ||
                observed.matches(Regex("(?:cd|disc|disk) ?[0-9]{1,2}")) ||
                observed.matches(Regex("(?:vinyl|side) ?[a-d]")) ||
                observed.matches(Regex("[0-9]{1,2}")))
        ) {
            // A folder named after the artist, codec or collection is not an
            // affirmative claim that the file belongs to a different album.
            return Assessment(Status.INCONCLUSIVE_MANUAL, Reason.ALBUM_HINT_GENERIC)
        }
        // "Album - Single" is a common display descriptor, not a distinct
        // MusicBrainz Release claim. Never use this weak name equivalence as
        // evidence of an exact edition or acoustic master.
        val singleDescriptor = claim.source == ClaimSource.DIRECTORY_HINT &&
            observed == "$expected single"
        // "ILLIT - BREAK EVEN" names the exact requested artist and album,
        // without year, codec, alternate edition or other extra labels.
        // It is the same UNVERIFIED hint as a plain "BREAK EVEN" folder,
        // never an authenticated release/master identity.
        val artist=normalize(target.expectedArtist)
        val exactArtistAlbum=claim.source == ClaimSource.DIRECTORY_HINT &&
            artist.isNotEmpty() && observed == "$artist $expected"
        val exactBilingualAliasArtistAlbum=
            claim.source==ClaimSource.DIRECTORY_HINT &&
                latinAlias.isNotEmpty() && observed=="$latinAlias $expected"
        // A canonical multiword credit may be printed without word spaces:
        // BLACK PINK -> BLACKPINK. Require a COMPLETE artist+album directory
        // with no arbitrary suffixes. Explicit album fields never gain this
        // exception, and this is still an unverified release-name hint.
        val artistWords=artist.split(' ').filter(String::isNotEmpty)
        val compactArtist=artistWords.takeIf {
            it.size in 2..4 && it.all { word ->
                word.length>=2 && word.all { character ->
                    character.isDigit() ||
                        Character.UnicodeScript.of(character.code)==
                            Character.UnicodeScript.LATIN
                }
            }
        }?.joinToString("")?.takeIf { it.length>=6 }
        val exactCompactArtistAlbum=claim.source==ClaimSource.DIRECTORY_HINT &&
            compactArtist!=null && observed=="$compactArtist $expected"
        // Catalog display titles sometimes include a marketing prefix:
        // Artist 2nd EP 'Album'. Derive a short *folder hint* only from a
        // fully quoted title and the SAME complete artist credit. Do not
        // rewrite the requested edition, accept arbitrary substrings, or
        // reinterpret an explicit peer album tag.
        val shortTitle = if (claim.source == ClaimSource.DIRECTORY_HINT)
            quotedReleaseDisplayTitle(target) else null
        val exactQuotedTitleFolder = shortTitle != null &&
            (observed == shortTitle || observed == "$artist $shortTitle")
        // Directory decorations such as "(2026)" and "[EP]" describe a
        // calendar year/release type, not a new title or alternate master.
        // Accept only the exact requested album (optionally exact artist)
        // after removing these narrowly allowlisted edge descriptors.
        // This remains an UNVERIFIED folder claim, never release identity.
        val neutralYearEpFolder=claim.source==ClaimSource.DIRECTORY_HINT &&
            run {
                val words=observed.split(' ').toMutableList()
                fun annotation(token:String):Boolean=
                    token=="ep" || token.matches(Regex("(?:19|20)[0-9]{2}"))
                while(words.isNotEmpty() && annotation(words.first()))
                    words.removeAt(0)
                while(words.isNotEmpty() && annotation(words.last()))
                    words.removeAt(words.lastIndex)
                val cleaned=words.joinToString(" ")
                cleaned==expected || (artist.isNotEmpty() &&
                    cleaned=="$artist $expected") ||
                    (compactArtist!=null && cleaned=="$compactArtist $expected")
            }
        if (observed != expected && !singleDescriptor &&
            !exactArtistAlbum && !exactBilingualAliasArtistAlbum &&
            !exactCompactArtistAlbum && !exactQuotedTitleFolder &&
            !neutralYearEpFolder) {
            // A peer's folder often combines artist, release, year and codec,
            // e.g. "ILLIT - BREAK EVEN [FLAC]". Exact album matching must
            // remain STRICT, but the composite hint cannot prove a conflict.
            // Return review-only: never promote editions/masters from text.
            // Explicit album fields remain conflicting if not equal.
            if (claim.source == ClaimSource.DIRECTORY_HINT) {
                val words=observed.split(' ')
                val albumWords=expected.split(' ')
                val includesOrderedAlbum=albumWords.isNotEmpty() &&
                    words.windowed(albumWords.size).any { it==albumWords }
                val suffixVersionWords=setOf(
                    "live", "remix", "remixed", "remaster", "remastered",
                    "demo", "acoustic", "instrumental", "karaoke",
                    "nightcore", "slowed", "sped", "cover", "bootleg",
                    "rerecorded", "re", "recorded"
                )
                val extras=words.filter { it !in albumWords.toSet() }
                if(includesOrderedAlbum && extras.none { it in suffixVersionWords }) {
                    return Assessment(Status.INCONCLUSIVE_MANUAL,
                        Reason.ALBUM_HINT_COMPOSITE)
                }
            }
            // Incompatible with the album *claim*. The actual file is not
            // proven wrong; the manual choice still remains available.
            return Assessment(Status.CONFLICTING_CLAIM, Reason.ALBUM_CLAIM_CONFLICT)
        }
        if (!target.exactReleaseMbid.isNullOrBlank()) {
            // Same release name is insufficient to prove a release edition or
            // master. An MBID must come from a trusted canonical contract,
            // not text supplied by a Soulseek peer.
            return Assessment(Status.INCONCLUSIVE_MANUAL, Reason.EXACT_RELEASE_NOT_PROVEN)
        }
        return Assessment(Status.MATCHING_CLAIM_UNVERIFIED,
            Reason.MATCHING_NAME_IS_UNVERIFIED)
    }

    private fun quotedReleaseDisplayTitle(target: Target): String? {
        val raw = target.requestedAlbum?.trim() ?: return null
        if (raw.any(::hasDisplayControl)) return null
        val artist = normalize(target.expectedArtist)
        if (artist.isBlank()) return null
        // Match a complete title, not a substring or arbitrary unquoted suffix.
        val pattern = Regex("""^(.+?)\s+[0-9]{1,2}(?:st|nd|rd|th)\s+EP\s+(['‘"])(.+)(['’"])$""",
            RegexOption.IGNORE_CASE)
        val match = pattern.matchEntire(raw) ?: return null
        if (normalize(match.groupValues[1]) != artist) return null
        val opener = match.groupValues[2]
        val closer = match.groupValues[4]
        if (closer != when (opener) { "‘" -> "’"; else -> opener }) return null
        return normalize(match.groupValues[3]).takeIf { it.isNotBlank() && it != artist }
    }

    /** Privacy-safe structural audit: no peer-supplied words or path text. */
    internal fun diagnosticShape(target:Target,claim:Claim):String {
        val expected=normalize(target.requestedAlbum).split(' ').filter(String::isNotEmpty)
        val observed=normalize(claim.advertisedAlbum).split(' ').filter(String::isNotEmpty)
        if(expected.isEmpty())return "UNCONSTRAINED"
        if(claim.advertisedAlbum.orEmpty().any(::hasDisplayControl))return "UNSAFE"
        if(observed.isEmpty())return "ABSENT"
        val missing=expected.toSet()-observed.toSet()
        val extras=observed.toSet()-expected.toSet()-
            normalize(target.expectedArtist).split(' ').toSet()
        val ordered=observed.windowed(expected.size).any { it==expected }
        val shape=when {
            observed==expected -> "EXACT"
            ordered -> "ORDERED_WITH_EXTRA"
            missing.isEmpty() -> "REORDERED"
            missing.size==expected.toSet().size -> "DISJOINT"
            else -> "PARTIAL"
        }
        val kinds=linkedSetOf<String>()
        for(word in extras) kinds.add(when {
            word in setOf("flac","mp3","wav","aac","ogg","opus","lossless","kbps","khz","bit") -> "TECHNICAL"
            word.matches(Regex("(?:19|20)[0-9]{2}")) -> "YEAR"
            word in setOf("album","ep","single","repackage","deluxe","edition","version","remaster","remastered","live","remix","soundtrack","original","limited","bonus") -> "EDITION_DESCRIPTOR"
            else -> "OTHER"
        })
        return shape+":MISSING_"+missing.size.coerceAtMost(128)+
            ":EXTRA_"+extras.size.coerceAtMost(128)+
            ":"+kinds.sorted().joinToString(",").ifEmpty { "NONE" }
    }

    private val genericFolders = setOf(
        "music", "downloads", "general", "unknown", "unknown album",
        "other", "misc", "tracks", "flac", "mp3", "lossless",
        // Ogg/Opus/AAC can be technical leaf directories, never standalone
        // proof of release identity. A selection may only skip ONE such
        // folder when the direct parent is the exact requested album.
        "ogg", "ogg vorbis", "vorbis", "opus", "aac",
    )

    private fun hasDisplayControl(ch: Char): Boolean =
        ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069' ||
            ch in '\u200B'..'\u200F' || ch == '\u2060' || ch == '\uFEFF'

    private fun normalize(value: String?): String {
        if (value.isNullOrBlank()) return ""
        // Blind NFKD + mark stripping destroys Indic vowel distinctions
        // (for example गीत vs गत). Fold accents on LATIN letters only,
        // preserving non-Latin canonical combining marks and script words.
        val composed=A0CjkOrthography.widthOnlyNfc(value)
        val latinMarks=Regex("\\p{M}+")
        val folded=buildString(composed.length) {
            for(ch in composed) {
                if(Character.UnicodeScript.of(ch.code)==
                    Character.UnicodeScript.LATIN)
                    append(Normalizer.normalize(ch.toString(),
                        Normalizer.Form.NFKD).replace(latinMarks,""))
                else append(ch)
            }
        }.lowercase(Locale.ROOT)
        return folded.split(Regex("[^\\p{L}\\p{N}\\p{M}]+"))
            .filter(String::isNotEmpty).joinToString(" ")
    }
}
