package com.music.aria.data.catalog.provider.applemusicweb

import java.text.Normalizer
import java.util.Locale

@kotlinx.serialization.Serializable
internal data class AppleMusicWebCuratorRef(
    val id: String, val storefront: String, val title: String, val shortName: String? = null,
)
@kotlinx.serialization.Serializable
internal data class AppleMusicWebCurator(val identity: AppleMusicWebCuratorRef, val rooms: List<AppleMusicWebRoomRef>)

private fun curatorFold(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKD)
    .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

/** Public storefront-specific references observed on music.apple.com/br.
 * These are nomination evidence, never proof of a valid runtime page.
 * The exact Apple resource type, ID and semantic name must be revalidated.
 * No cross-market ID reuse and no parent substitution for a subgenre.
 */
internal fun appleMusicWebPublicCuratorReference(storefront: String, tag: String): String? =
    if (storefront != "br") null else when (tag) {
        "pop" -> "976439548"
        "rock" -> "976439554"
        "hip-hop", "rap" -> "989061413"
        "reggae" -> "976439552"
        "soul" -> "976439585"
        "samba", "pagode" -> "982356287"
        "forro" -> "1586015196"
        "blues" -> "976439528"
        "indie" -> "976439541"
        "electronic" -> "989076708"
        "jazz" -> "976439542"
        "k-pop" -> "988658197"
        "metal" -> "976439543"
        "rnb" -> "976439551"
        "hard rock" -> "979231690"
        else -> null
    }

internal fun appleMusicWebCuratorQueries(tag: String): List<String> {
    val localized = when (tag) {
        "hip-hop", "rap" -> "hip-hop/rap"
        "electronic" -> "eletrônica"
        "rnb" -> "R&B"
        "forro" -> "forró"
        else -> tag
    }
    val shared = when (tag) {
        "soul" -> "soul e funk"
        "samba", "pagode" -> "pagode e samba"
        "forro" -> "forró e piseiro"
        else -> localized
    }
    return listOf(localized, "Apple Music " + localized, "Apple Music " + shared, "Apple Music " + tag).distinct()
}

/** Require the official resource type (enforced by the parser), exact brand
 * name/short name, same market, and an unambiguous identity. */
internal fun resolveAppleMusicWebGenreCurator(
    candidates: List<AppleMusicWebCuratorRef>, storefront: String, tag: String,
): AppleMusicWebCuratorRef? {
    fun matches(name: String): Boolean {
        val folded = curatorFold(name)
        val label = folded.removePrefix("apple music ").removeSuffix(" apple music")
            .removePrefix("musica ").removeSuffix(" music")
        return appleMusicWebGenreNameMatches(label, tag) ||
            (tag == "rnb" && label in setOf("r b", "r b soul", "r b and soul"))
    }
    return candidates.filter { it.storefront == storefront &&
        (matches(it.title) || it.shortName?.let(::matches) == true) }
        .distinctBy { it.id }.singleOrNull()
}

/** The source itself groups these categories. This proves editorial origin,
 * not exact genre membership. Only explicitly labeled albums qualify. */
internal fun appleMusicWebCuratorIsSharedForTag(ref: AppleMusicWebCuratorRef, tag: String): Boolean {
    fun matches(name: String): Boolean {
        val label = curatorFold(name).removePrefix("apple music ").removeSuffix(" apple music")
        return when (tag) {
            "soul" -> label in setOf("soul e funk", "soul funk", "soul and funk")
            "samba", "pagode" -> label in setOf("pagode e samba", "samba e pagode", "samba and pagode", "pagode and samba")
            "forro" -> label in setOf("forro e piseiro", "forro and piseiro")
            else -> false
        }
    }
    return matches(ref.title) || ref.shortName?.let(::matches) == true || amsVerifiedStyleParent(ref,tag)
}

/** Exact public parent anchor only. Every child item still needs child evidence. */
internal fun amsVerifiedStyleParent(ref: AppleMusicWebCuratorRef, tag: String): Boolean {
    val parent = amsEditorialStyleParents[tag] ?: return false
    return appleMusicWebPublicCuratorReference(ref.storefront,parent) == ref.id &&
        resolveAppleMusicWebGenreCurator(listOf(ref),ref.storefront,parent) == ref
}

/** Official curator playlist room plus a precisely named style playlist is
 * source evidence for the PLAYLIST, never for every album/artist in it. */
internal fun amsExactStylePlaylistTitle(title: String,tag: String): Boolean {
    if (tag !in amsEditorialStyleParents) return false
    val name = curatorFold(title)
    val labels = listOf(name, name.removeSuffix(" essenciais"), name.removeSuffix(" essentials"),
        name.removeSuffix(" essential"), name.removeSuffix(" hits"),
        name.removePrefix("essenciais de "), name.removePrefix("essenciais do "),
        name.removePrefix("essenciais da "),
        name.removePrefix("o melhor do "),name.removePrefix("o melhor da "),
        name.removePrefix("o melhor de "),name.removePrefix("best of "),
        name.removePrefix("pioneiros do "),
        name.removeSuffix(" joias ocultas"), name.removeSuffix(" hidden gems"),
        name.removePrefix("tendencias "), name.removePrefix("novidades "),
        name.removePrefix("trending "), name.removePrefix("new music "))
    return labels.any { appleMusicWebGenreNameMatches(it,tag) } ||
        (tag == "baroque" && labels.any { it in setOf("musica barroca","baroque music") }) ||
        (tag == "death metal" && labels.any { it == "technical death metal" }) ||
        (tag == "jazz fusion" && labels.any { it in setOf("fusion jazz", "fusion jazz rock in the 70s", "fusion jazz rock in the 70 s") }) ||
        (tag == "heavy metal" && labels.any { it in setOf("metal classico","classic metal") }) ||
        (tag == "thrash metal" && name == "thrash") ||
        (tag == "trap" && labels.any { it in setOf("trap stars brasil","trap stars brazil") }) ||
        (tag == "drill" && labels.any { it in setOf("drill de nova york","new york drill","drill atual") }) ||
        (tag == "alternative rock" && labels.any { it in setOf("rock alternativo para malhar",
            "rock alternativo da madrugada","as minas do rock alternativo","women of alternative rock",
            "rock alternativo natalino","alt rock christmas","alternative rock christmas") })
}

/** Explicit public Brazilian reference for traditional heavy metal, only a
 * nomination: runtime detail must prove exact ID, title, market and credit. */
internal fun amsStylePlaylistReference(tag: String, market: String): String? =
    if (tag == "heavy metal" && market == "br") "pl.cd0d991ea9b74d6298e094799ea94ee7" else null

internal fun amsVerifiedStylePlaylistReference(item: AppleMusicWebItem, tag: String, market: String): Boolean =
    item.kind == AppleMusicWebKind.PLAYLIST && item.storefront == market &&
        amsStylePlaylistReference(tag,market) == item.id &&
        curatorFold(item.artistName.orEmpty()) in setOf("apple music metal","metal apple music") &&
        amsExactStylePlaylistTitle(item.title,tag)

internal fun appleMusicWebCuratorMatches(ref: AppleMusicWebCuratorRef, storefront: String, tag: String): Boolean =
    ref.storefront == storefront &&
        (resolveAppleMusicWebGenreCurator(listOf(ref), storefront, tag) != null ||
            (appleMusicWebPublicCuratorReference(storefront, tag) == ref.id &&
                appleMusicWebCuratorIsSharedForTag(ref, tag)) || amsVerifiedStyleParent(ref,tag))

@kotlinx.serialization.Serializable
internal enum class AppleMusicWebCuratedAlbumEvidence {
    DEDICATED_CURATOR, EXACT_GENRE_LABEL, SOUL_COMBINED_LABEL, REJECTED,
}

/** A combined R&B/Soul label is evidence only inside a verified release
 * room of the official Soul/Funk curator. It is not an alias for Soul
 * in generic search or other curators. Preserve the distinction in reports. */
internal enum class AppleMusicWebCuratedAlbumRejectionReason {
    WRONG_KIND, WRONG_STOREFRONT, CURATOR_MISMATCH, ROOM_MISMATCH, NO_EXACT_GENRE, UNKNOWN,
}

/** Explain why a curator candidate cannot be admitted without weakening the
 * evidence rules. Reasons are aggregate diagnostics, never raw item metadata. */
internal fun appleMusicWebCuratedAlbumRejection(
    ref: AppleMusicWebCuratorRef, tag: String, item: AppleMusicWebItem,
    room: AppleMusicWebRoomRef? = null,
): AppleMusicWebCuratedAlbumRejectionReason? {
    if (item.kind != AppleMusicWebKind.ALBUM) return AppleMusicWebCuratedAlbumRejectionReason.WRONG_KIND
    if (item.storefront != ref.storefront) return AppleMusicWebCuratedAlbumRejectionReason.WRONG_STOREFRONT
    if (!appleMusicWebCuratorMatches(ref, ref.storefront, tag))
        return AppleMusicWebCuratedAlbumRejectionReason.CURATOR_MISMATCH
    if (room != null && (room.curatorId != ref.id || room.storefront != ref.storefront ||
        room.genreId != null || !isAppleMusicWebCuratorReleaseRoom(room)))
        return AppleMusicWebCuratedAlbumRejectionReason.ROOM_MISMATCH
    if (!appleMusicWebCuratorIsSharedForTag(ref, tag)) return null
    if (item.genreNames.any { appleMusicWebGenreNameMatches(it, tag) }) return null
    // R&B alone is not equivalent; only Apple's explicit combined label.
    if (tag == "soul" && room != null &&
        item.genreNames.any { curatorFold(it) in setOf("r b soul", "r b e soul", "r b and soul") }) return null
    return AppleMusicWebCuratedAlbumRejectionReason.NO_EXACT_GENRE
}

internal fun appleMusicWebCuratedAlbumEvidence(
    ref: AppleMusicWebCuratorRef, tag: String, item: AppleMusicWebItem,
    room: AppleMusicWebRoomRef? = null,
): AppleMusicWebCuratedAlbumEvidence {
    if (appleMusicWebCuratedAlbumRejection(ref, tag, item, room) != null)
        return AppleMusicWebCuratedAlbumEvidence.REJECTED
    if (!appleMusicWebCuratorIsSharedForTag(ref, tag))
        return AppleMusicWebCuratedAlbumEvidence.DEDICATED_CURATOR
    if (item.genreNames.any { appleMusicWebGenreNameMatches(it, tag) })
        return AppleMusicWebCuratedAlbumEvidence.EXACT_GENRE_LABEL
    if (tag == "soul" && room != null &&
        item.genreNames.any { curatorFold(it) in setOf("r b soul", "r b e soul", "r b and soul") })
        return AppleMusicWebCuratedAlbumEvidence.SOUL_COMBINED_LABEL
    return AppleMusicWebCuratedAlbumEvidence.REJECTED
}

internal fun appleMusicWebCuratedAlbumMatches(
    ref: AppleMusicWebCuratorRef, tag: String, item: AppleMusicWebItem,
    room: AppleMusicWebRoomRef? = null,
): Boolean = appleMusicWebCuratedAlbumEvidence(ref, tag, item, room) !=
    AppleMusicWebCuratedAlbumEvidence.REJECTED

/** Only the source's explicit playlist room, never a global playlist search. */
internal fun isAppleMusicWebCuratorPlaylistRoom(room: AppleMusicWebRoomRef): Boolean =
    room.curatorId != null && curatorFold(room.title) in setOf(
        "playlists","featured playlists","essential playlists",
        "playlists em destaque","playlists essenciais","playlists a la une",
    )

internal fun appleMusicWebCuratedPlaylistMatches(
    ref: AppleMusicWebCuratorRef, tag: String, item: AppleMusicWebItem, room: AppleMusicWebRoomRef,
): Boolean = item.kind == AppleMusicWebKind.PLAYLIST && item.storefront == ref.storefront &&
    appleMusicWebCuratorMatches(ref,ref.storefront,tag) && room.curatorId == ref.id &&
    room.storefront == ref.storefront && room.genreId == null &&
    isAppleMusicWebCuratorPlaylistRoom(room) &&
    (!appleMusicWebCuratorIsSharedForTag(ref,tag) ||
        item.genreNames.any { appleMusicWebGenreNameMatches(it,tag) } ||
        (amsVerifiedStyleParent(ref,tag) && amsExactStylePlaylistTitle(item.title,tag)))

/** Native genre-curator album shelves only; never fill from unrelated playlists. */
internal fun isAppleMusicWebCuratorReleaseRoom(room: AppleMusicWebRoomRef): Boolean =
    room.curatorId != null && curatorFold(room.title) in setOf(
        "new releases", "recent releases", "latest releases", "new albums", "new this week",
        "lancamentos", "lancamentos recentes", "novidades da semana", "novos albuns",
        "nouveautes", "sorties recentes", "nouveaux albums", "nouveautes de la semaine",
    )

/** Additional typed editorial rails, not release classification or a generic search. */
internal data class AmsCuratorExtraShelf(val heading: String, val kind: AppleMusicWebKind)

internal fun amsCuratorExtraShelf(room: AppleMusicWebRoomRef): AmsCuratorExtraShelf? {
    if (room.curatorId == null || room.genreId != null) return null
    return when (curatorFold(room.title)) {
        "faixas em destaque", "featured songs" -> AmsCuratorExtraShelf("Faixas em destaque", AppleMusicWebKind.SONG)
        "melhores musicas novas", "best new songs" -> AmsCuratorExtraShelf("Melhores músicas novas", AppleMusicWebKind.SONG)
        "os 100 melhores albuns destaques", "100 best albums highlights" -> AmsCuratorExtraShelf("Álbuns em destaque", AppleMusicWebKind.ALBUM)
        "se aprofunde mais", "deep cuts" -> AmsCuratorExtraShelf("Se aprofunde mais", AppleMusicWebKind.PLAYLIST)
        "set lists", "setlists" -> AmsCuratorExtraShelf("Setlists", AppleMusicWebKind.PLAYLIST)
        "rock do mundo", "rock around the world" -> AmsCuratorExtraShelf("Rock do mundo", AppleMusicWebKind.PLAYLIST)
        "albuns essenciais", "essential albums" -> AmsCuratorExtraShelf("Álbuns essenciais", AppleMusicWebKind.ALBUM)
        "artistas que amamos", "artists we love" -> AmsCuratorExtraShelf("Artistas que amamos", AppleMusicWebKind.ARTIST)
        "playlists de artistas", "essenciais de artistas", "artist playlists", "artist essentials" -> AmsCuratorExtraShelf("Playlists de artistas", AppleMusicWebKind.PLAYLIST)
        "sucessos por decada", "hits by decade" -> AmsCuratorExtraShelf("Sucessos por década", AppleMusicWebKind.PLAYLIST)
        "sucessos por ano", "hits by year" -> AmsCuratorExtraShelf("Sucessos por ano", AppleMusicWebKind.PLAYLIST)
        "estacoes", "stations", "radio stations" -> AmsCuratorExtraShelf("Estações", AppleMusicWebKind.STATION)
        "musica ao vivo", "live music" -> AmsCuratorExtraShelf("Música ao vivo", AppleMusicWebKind.ALBUM)
        "em breve", "coming soon" -> AmsCuratorExtraShelf("Em breve", AppleMusicWebKind.ALBUM)
        "artistas emergentes de r b e soul" -> AmsCuratorExtraShelf("Artistas emergentes de R&B e soul", AppleMusicWebKind.ARTIST)
        else -> null
    }
}

/** Explicit curator spatial-audio room, not a local playback capability. */
internal fun amsCuratorSpatialRoom(room:AppleMusicWebRoomRef):Boolean = room.curatorId!=null&&room.genreId==null&&
    curatorFold(room.title).let{it.endsWith(" in spatial audio")||it.endsWith(" em audio espacial")||it in setOf("spatial audio","audio espacial")}

/** Search terms nominate candidates only. They never authorize a style label. */
internal fun amsStyleDiscoveryQueries(tag: String): List<String> {
    val localized = when (tag) {
        "dance-pop" -> "pop dance"
        "art pop" -> "art-pop"
        "synthpop" -> "synth pop"
        "alternative rock" -> "rock alternativo"
        "progressive rock" -> "rock progressivo"
        "post-rock" -> "pós-rock"
        "trap" -> "trap brasileiro"
        "drill" -> "drill rap"
        "boom bap" -> "boom-bap"
        "indie folk" -> "folk indie"
        "jazz fusion" -> "fusion jazz"
        "dark ambient" -> "dark ambient music"
        "drone" -> "drone ambient"
        "ambient techno" -> "ambient techno music"
        "hardcore punk" -> "punk hardcore"
        "post-punk" -> "pós-punk"
        "pop punk" -> "punk pop"
        "arabic pop" -> "pop árabe"
        "uplifting trance" -> "uplifting & euphoric trance"
        "música caipira" -> "musica caipira"
        else -> tag
    }
    return listOf(tag,localized).distinct()
}

/** Extra query spellings for sparse subgenres. Exact title and editorial
 * credit checks still gate admission; these strings only nominate candidates. */
internal fun amsStylePlaylistDiscoveryQueries(tag: String): List<String> {
    val alternatives = when (tag) {
        "death metal" -> listOf("death metal hits", "technical death metal")
        "jazz fusion" -> listOf("fusion jazz", "jazz fusion hits", "jazz rock essentials")
        else -> emptyList()
    }
    return (amsStyleDiscoveryQueries(tag) + alternatives).distinct()
}

/** Explicit public BR seeds; a positive detail requires the original ID,
 * exact editorial title and credit, type and storefront. Enhanced Music is
 * a single professional playlist nomination, not a general credit allowlist.
 */
private data class AmsExpandedPlaylistSeed(
    val id: String, val title: String, val credit: String, val playlistType: String = "editorial",
)
private val amsExpandedPlaylistSeeds = mapOf(
    "arabic pop" to listOf(
        // music.apple.com/br/playlist/pop-arabe-essenciais/pl.13ed4275930a49a3840a9ea81913cc63
        AmsExpandedPlaylistSeed("pl.13ed4275930a49a3840a9ea81913cc63","pop arabe essenciais","apple music arabe"),
        // music.apple.com/br/playlist/pop-arabe-hits/pl.6fcb091df0ea47ba8226a0c45ec3a060
        AmsExpandedPlaylistSeed("pl.6fcb091df0ea47ba8226a0c45ec3a060","pop arabe hits","apple music arabe"),
    ),
    "uplifting trance" to listOf(
        // Professional external playlist; exact identity only, never a general external-curator allowlist.
        // music.apple.com/br/playlist/uplifting-euphoric-trance/pl.11e22f7be86b45e5aa78071fad254c08
        AmsExpandedPlaylistSeed("pl.11e22f7be86b45e5aa78071fad254c08","uplifting euphoric trance","enhanced music","external"),
        // music.apple.com/br/playlist/uplifting-trance-pure-euphoria-energy/pl.9267a69da5b845a5a6ab6bb3278bc6da
        AmsExpandedPlaylistSeed("pl.9267a69da5b845a5a6ab6bb3278bc6da","uplifting trance pure euphoria energy","black hole recordings","external"),
    ),
    "música caipira" to listOf(
        // music.apple.com/br/playlist/musica-caipira-essenciais/pl.49e0acaa794846e5b339eabe5cacdc4e
        AmsExpandedPlaylistSeed("pl.49e0acaa794846e5b339eabe5cacdc4e","musica caipira essenciais","apple music"),
    ),
)

internal fun amsExpandedStylePlaylistCandidateIds(tag: String, market: String): List<String> =
    if (market == "br") amsExpandedPlaylistSeeds[tag].orEmpty().map { it.id } else emptyList()

internal fun amsIsExpandedStylePlaylistSeed(id: String): Boolean =
    amsExpandedPlaylistSeeds.values.flatten().any { it.id == id }

internal fun amsVerifiedExpandedStylePlaylist(item: AppleMusicWebItem, tag: String, market: String): Boolean =
    market == "br" && item.storefront == market && item.kind == AppleMusicWebKind.PLAYLIST &&
        amsExpandedPlaylistSeeds[tag].orEmpty().any { seed ->
            item.id == seed.id && item.playlistType == seed.playlistType &&
                curatorFold(item.title) == seed.title &&
                curatorFold(item.artistName.orEmpty()) == seed.credit
        }

/** Search hits are nominations only. General matches require Apple's
 * editorial type and exact semantic title; the handful of expanded seeds above
 * may use a specifically verified professional external playlist. In either
 * case, detail identity, credit, type and storefront are rechecked, and
 * playlist membership never becomes a genre assertion. */
internal fun amsVerifiedSearchedStylePlaylist(item: AppleMusicWebItem, tag: String, market: String): Boolean {
    if (amsIsExpandedStylePlaylistSeed(item.id)) return amsVerifiedExpandedStylePlaylist(item,tag,market)
    val relatedJazzRock = tag == "jazz fusion" && market == "br" &&
        item.id == "pl.f20c60696db248228236e39cf75fd440" &&
        curatorFold(item.title) == "jazz rock essenciais"
    if (item.kind != AppleMusicWebKind.PLAYLIST || item.storefront != market ||
        item.playlistType != "editorial" ||
        (!amsExactStylePlaylistTitle(item.title,tag) && !relatedJazzRock)) return false
    val credit = curatorFold(item.artistName.orEmpty())
    if (relatedJazzRock && credit != "apple music jazz") return false
    val parent = amsEditorialStyleParents[tag] ?: return false
    val label = credit.removePrefix("apple music ").removeSuffix(" apple music")
    return credit == "apple music" || (credit != label &&
        (appleMusicWebGenreNameMatches(label,parent) ||
            appleMusicWebGenreNameMatches(label,tag) ||
            (parent == "rock" && label in setOf("alternative","alternativo","rock classico","classic rock","indie")) ||
            (parent == "pop" && label in setOf("pop","dance")) ||
            (parent == "rap" && label in setOf("hip hop","hip hop rap","hip hop nacional")) ||
            (parent == "ambient" && label in setOf("electronic","eletronica","ambient","ambiente")) ||
            (parent == "punk" && label in setOf("rock","punk","alternative","alternativo","indie","alternative indie")) ||
            (parent == "folk" && label in setOf("folk","indie","cantores compositores")) ||
            (tag == "indie pop" && label == "alternative")))
}

/** Additional public editorial nominations for a release deficit.
 * These are verified public BR playlist identities, not release IDs. Runtime
 * still requires exact title, editorial type, curator credit and native links.
 * The holiday list is optional: its tracks do not bypass the release window.
 */
internal fun amsStyleFreshnessPlaylistCandidates(tag: String, market: String): List<String> =
    if (market == "br" && tag == "alternative rock") listOf(
        // music.apple.com/br/playlist/rock-alternativo-natalino/
        "pl.0f28c7e423884554bb1e2e74e2145d30",
        // music.apple.com/br/playlist/rock-alternativo-da-madrugada/
        "pl.e8f2eadb14584ec2a614b273ef819c57",
        // music.apple.com/br/playlist/as-minas-do-rock-alternativo/
        "pl.8b2ed13a411a46b38cb306362d2b4b7b",
    ) else emptyList()

/** The holiday curator is normally not a style curator; allow only this
 * independently observed exact public resource, never generic festive lists. */
internal fun amsVerifiedFreshnessPlaylist(item: AppleMusicWebItem,tag: String,market: String): Boolean =
    item.kind == AppleMusicWebKind.PLAYLIST && item.storefront == market &&
        item.playlistType == "editorial" && tag == "alternative rock" && market == "br" &&
        item.id == "pl.0f28c7e423884554bb1e2e74e2145d30" &&
        amsExactStylePlaylistTitle(item.title,tag) &&
        curatorFold(item.artistName.orEmpty()) in setOf("apple music musica de natal","apple music christmas")

/** Public BR nominations, used only if dynamic exact discovery is underfilled.
 * Resource type, title, credit, identity and market still need live validation.
 * Professional external seeds are individually allowlisted by ID; arbitrary
 * external/user playlists remain rejected. These are optional seeds, not a
 * style taxonomy or a guarantee. Sources: music.apple.com/br/playlist/{slug}/{id}.
 */
internal fun amsStylePublicPlaylistCandidates(tag: String, market: String): List<String> =
    if (market != "br") emptyList() else when (tag) {
        "progressive rock" -> listOf("pl.573d5d1c54c34bee884fe83de0dfa548")
        "dark ambient" -> listOf("pl.63e840fa5b544de49f20421e5e80e7ee")
        "trap" -> listOf("pl.9b1b842f97254ed6a8bcbcba73f48643")
        "drill" -> listOf("pl.7a9e72bd385a4b6aa46695159978c847")
        "alternative rock" -> listOf("pl.82f8a66b185f4e94a3aa7e6afd2f648b")
        // classical.music.apple.com/br/playlist/pl.4f94ca7ffe7d48538bd0e2606f1d3bbb
        "baroque" -> listOf("pl.4f94ca7ffe7d48538bd0e2606f1d3bbb")
        // music.apple.com/br/playlist/death-metal-essenciais/pl.018ddac105ed408187a8f1297570a08d
        "death metal" -> listOf(
            // music.apple.com/br/playlist/death-metal-essenciais/pl.018ddac105ed408187a8f1297570a08d
            "pl.018ddac105ed408187a8f1297570a08d",
            // music.apple.com/br/playlist/technical-death-metal-essenciais/pl.09be37a1c57d408ca9308e6fe0b640c7
            "pl.09be37a1c57d408ca9308e6fe0b640c7",
        )
        // music.apple.com/br/playlist/indie-folk/pl.ad5fb94a637445e7913da978dbe91e55
        "indie folk" -> listOf("pl.ad5fb94a637445e7913da978dbe91e55")
        // music.apple.com/br/playlist/indie-pop-essentials/pl.9d8a8fd0612545f88a509e396c4f1d12
        "indie pop" -> listOf("pl.9d8a8fd0612545f88a509e396c4f1d12")
        // music.apple.com/br/playlist/pioneiros-do-jazz-fusion/pl.9679c739b5bd40dc847bd212c03d5567
        "jazz fusion" -> listOf(
            // music.apple.com/br/playlist/pioneiros-do-jazz-fusion/pl.9679c739b5bd40dc847bd212c03d5567
            "pl.9679c739b5bd40dc847bd212c03d5567",
            // music.apple.com/br/playlist/fusion-jazz-rock-in-the-70s/pl.a0d04141a1a54fb7981090431f6e60c3
            "pl.a0d04141a1a54fb7981090431f6e60c3",
            // Related Jazz-Rock fallback; exact ID/title/Apple Music Jazz credit required.
            // music.apple.com/br/playlist/jazz-rock-essenciais/pl.f20c60696db248228236e39cf75fd440
            "pl.f20c60696db248228236e39cf75fd440",
        )
        // Observed in Apple's CH/US public editorial catalog, NOT yet proven in BR.
        // The BR detail must still certify identity, title, credit and type.
        "drone" -> listOf("pl.0ce234a90e744532b0561dbbb7b21d4f")
        else -> amsExpandedStylePlaylistCandidateIds(tag,market)
    }

/** Sparse editorial styles get a wider bounded candidate pool; this is a
 * request ceiling, not a promise that every candidate will be fetched. */
internal fun amsStylePrimaryPlaylistCandidateLimit(tag: String): Int = when (tag) {
    "death metal" -> 6
    "jazz fusion" -> 5
    else -> 4
}

internal const val AMS_STYLE_PLAYLIST_HYDRATION_ID_BUDGET = 150

private fun amsStylePublicEraPlaylistCandidates(tag: String, market: String): List<String> =
    if (market != "br") emptyList() else when (tag) {
        "art pop" -> listOf("pl.6fe4a4e93ef74634a1ce3967570edf11")
        "boom bap" -> listOf("pl.29c71375c30d4c0e9433decbebbcc56b")
        "death metal" -> listOf(
            "pl.1056bc6abc6c40f396e35b6a836679b9",
            "pl.642867a8628840ac89b53163dcd4ad91",
        )
        "alternative rock" -> listOf("pl.b4de572d4291497089de07bead01ef0d")
        "drone" -> listOf("pl.61c6956ec0f848dda593a2405a989ead")
        else -> emptyList()
    }

/** Keep search nominations first, then exact public seeds, then remaining
 * search hits. Sparse styles widen only the bounded candidate ceiling. */
internal fun amsStylePrimaryPlaylistCandidates(
    tag: String, market: String, searchedIds: List<String>, existing: Set<String>,
): List<String> =
    (searchedIds.take(2) + amsStylePublicPlaylistCandidates(tag,market) +
        amsStylePublicEraPlaylistCandidates(tag,market) + searchedIds.drop(2))
        .distinct()
        .filterNot { "apple_music_web:$market:playlist:$it" in existing }
        .take(amsStylePrimaryPlaylistCandidateLimit(tag))

/** A playlist card alone is not useful acquisition yield. Stop probing primary
 * candidates only after both track and linked-album floors are represented. */
internal fun amsStylePlaylistYieldSatisfied(
    playlistCount: Int, distinctTrackCount: Int, distinctAlbumCount: Int,
    minimumPlaylists: Int = 2,
): Boolean = playlistCount >= minimumPlaylists &&
    distinctTrackCount >= 12 && distinctAlbumCount >= 12

/** Full stop condition for playlist probing: track/album cards alone cannot
 * hide missing artist or recent-release coverage in a sparse style. */
/** A single exceptionally broad, exact public Caipira playlist may satisfy
 * the source-count floor only when every independent content floor also passes. */
internal fun amsStylePlaylistMinimumCount(tag: String): Int =
    if (tag == "música caipira") 1 else 2

internal fun amsStylePlaylistCoverageSatisfied(
    playlistCount: Int, distinctTrackCount: Int, distinctAlbumCount: Int,
    distinctArtistCount: Int, distinctReleaseCount: Int,
    minimumPlaylists: Int = 2,
): Boolean = amsStylePlaylistYieldSatisfied(
    playlistCount,distinctTrackCount,distinctAlbumCount,minimumPlaylists,
) && distinctArtistCount >= 8 && distinctReleaseCount >= 4
