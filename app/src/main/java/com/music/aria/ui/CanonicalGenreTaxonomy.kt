package com.music.aria.ui

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.ShelfItem
import java.text.Normalizer
import java.util.Locale

/**
 * Curated navigation taxonomy. These are well-established musical
 * styles, NOT provider records or proof that a source has matching releases.
 * Providers still need to return actual evidence for every editorial shelf.
 *
 * The parent edge is our editorial navigation relation; it is intentionally
 * not asserted as a MusicBrainz or Apple Music taxonomy relationship.
 */
internal val canonicalExploreSubgenres: List<CanonicalExploreGenre> = listOf(
    CanonicalExploreGenre("indie pop", "Indie Pop", "pop"),
    CanonicalExploreGenre("dance-pop", "Dance-pop", "pop"),
    CanonicalExploreGenre("art pop", "Art Pop", "pop"),
    CanonicalExploreGenre("synthpop", "Synthpop", "pop"),
    CanonicalExploreGenre("alternative rock", "Rock alternativo", "rock"),
    CanonicalExploreGenre("hard rock", "Hard Rock", "rock"),
    CanonicalExploreGenre("progressive rock", "Rock progressivo", "rock"),
    CanonicalExploreGenre("post-rock", "Post-rock", "rock"),
    CanonicalExploreGenre("trap", "Trap", "hip-hop"),
    CanonicalExploreGenre("drill", "Drill", "hip-hop"),
    CanonicalExploreGenre("boom bap", "Boom Bap", "hip-hop"),
    CanonicalExploreGenre("conscious hip hop", "Hip-hop consciente", "hip-hop"),
    CanonicalExploreGenre("house", "House", "electronic"),
    CanonicalExploreGenre("techno", "Techno", "electronic"),
    CanonicalExploreGenre("trance", "Trance", "electronic"),
    CanonicalExploreGenre("drum and bass", "Drum and Bass", "electronic"),
    CanonicalExploreGenre("neo soul", "Neo Soul", "rnb"),
    CanonicalExploreGenre("contemporary r&b", "R&B contemporâneo", "rnb"),
    CanonicalExploreGenre("alternative r&b", "R&B alternativo", "rnb"),
    CanonicalExploreGenre("bebop", "Bebop", "jazz"),
    CanonicalExploreGenre("cool jazz", "Cool Jazz", "jazz"),
    CanonicalExploreGenre("jazz fusion", "Jazz Fusion", "jazz"),
    CanonicalExploreGenre("smooth jazz", "Smooth Jazz", "jazz"),
    CanonicalExploreGenre("heavy metal", "Heavy Metal", "metal"),
    CanonicalExploreGenre("thrash metal", "Thrash Metal", "metal"),
    CanonicalExploreGenre("death metal", "Death Metal", "metal"),
    CanonicalExploreGenre("black metal", "Black Metal", "metal"),
    CanonicalExploreGenre("doom metal", "Doom Metal", "metal"),
    CanonicalExploreGenre("baroque", "Barroco", "classical"),
    CanonicalExploreGenre("chamber music", "Música de câmara", "classical"),
    CanonicalExploreGenre("opera", "Ópera", "classical"),
    CanonicalExploreGenre("bluegrass", "Bluegrass", "folk"),
    CanonicalExploreGenre("folk rock", "Folk Rock", "folk"),
    CanonicalExploreGenre("indie folk", "Indie Folk", "folk"),
    CanonicalExploreGenre("dark ambient", "Dark Ambient", "ambient"),
    CanonicalExploreGenre("drone", "Drone", "ambient"),
    CanonicalExploreGenre("ambient techno", "Ambient Techno", "ambient"),
    CanonicalExploreGenre("hardcore punk", "Hardcore Punk", "punk"),
    CanonicalExploreGenre("post-punk", "Post-punk", "punk"),
    CanonicalExploreGenre("pop punk", "Pop Punk", "punk"),
    // Reviewed editorial navigation expansion; never implies native provider identity.
    CanonicalExploreGenre("pop rock", "Pop Rock", "pop"),
    CanonicalExploreGenre("electropop", "Electropop", "pop"),
    CanonicalExploreGenre("dream pop", "Dream Pop", "pop"),
    CanonicalExploreGenre("baroque pop", "Baroque Pop", "pop"),
    CanonicalExploreGenre("power pop", "Power Pop", "pop"),
    CanonicalExploreGenre("teen pop", "Teen Pop", "pop"),
    CanonicalExploreGenre("hyperpop", "Hyperpop", "pop"),
    CanonicalExploreGenre("chamber pop", "Chamber Pop", "pop"),
    CanonicalExploreGenre("blues rock", "Blues Rock", "rock"),
    CanonicalExploreGenre("psychedelic rock", "Psychedelic Rock", "rock"),
    CanonicalExploreGenre("garage rock", "Garage Rock", "rock"),
    CanonicalExploreGenre("indie rock", "Indie Rock", "rock"),
    CanonicalExploreGenre("soft rock", "Soft Rock", "rock"),
    CanonicalExploreGenre("art rock", "Art Rock", "rock"),
    CanonicalExploreGenre("rock and roll", "Rock And Roll", "rock"),
    CanonicalExploreGenre("rockabilly", "Rockabilly", "rock"),
    CanonicalExploreGenre("surf rock", "Surf Rock", "rock"),
    CanonicalExploreGenre("grunge", "Grunge", "rock"),
    CanonicalExploreGenre("shoegaze", "Shoegaze", "rock"),
    CanonicalExploreGenre("noise rock", "Noise Rock", "rock"),
    CanonicalExploreGenre("britpop", "Britpop", "rock"),
    CanonicalExploreGenre("math rock", "Math Rock", "rock"),
    CanonicalExploreGenre("southern rock", "Southern Rock", "rock"),
    CanonicalExploreGenre("gothic rock", "Gothic Rock", "rock"),
    CanonicalExploreGenre("gangsta rap", "Gangsta Rap", "hip-hop"),
    CanonicalExploreGenre("jazz rap", "Jazz Rap", "hip-hop"),
    CanonicalExploreGenre("cloud rap", "Cloud Rap", "hip-hop"),
    CanonicalExploreGenre("alternative hip hop", "Alternative Hip Hop", "hip-hop"),
    CanonicalExploreGenre("east coast hip hop", "East Coast Hip Hop", "hip-hop"),
    CanonicalExploreGenre("west coast hip hop", "West Coast Hip Hop", "hip-hop"),
    CanonicalExploreGenre("southern hip hop", "Southern Hip Hop", "hip-hop"),
    CanonicalExploreGenre("memphis rap", "Memphis Rap", "hip-hop"),
    CanonicalExploreGenre("horrorcore", "Horrorcore", "hip-hop"),
    CanonicalExploreGenre("dubstep", "Dubstep", "electronic"),
    CanonicalExploreGenre("breakbeat", "Breakbeat", "electronic"),
    CanonicalExploreGenre("electro", "Electro", "electronic"),
    CanonicalExploreGenre("idm", "IDM", "electronic"),
    CanonicalExploreGenre("downtempo", "Downtempo", "electronic"),
    CanonicalExploreGenre("synthwave", "Synthwave", "electronic"),
    CanonicalExploreGenre("hardstyle", "Hardstyle", "electronic"),
    CanonicalExploreGenre("uk garage", "UK Garage", "electronic"),
    CanonicalExploreGenre("jungle", "Jungle", "electronic"),
    CanonicalExploreGenre("trip hop", "Trip Hop", "electronic"),
    CanonicalExploreGenre("eurodance", "Eurodance", "electronic"),
    CanonicalExploreGenre("industrial", "Industrial", "electronic"),
    CanonicalExploreGenre("deep house", "Deep House", "house"),
    CanonicalExploreGenre("tech house", "Tech House", "house"),
    CanonicalExploreGenre("progressive house", "Progressive House", "house"),
    CanonicalExploreGenre("acid house", "Acid House", "house"),
    CanonicalExploreGenre("afro house", "Afro House", "house"),
    CanonicalExploreGenre("electro house", "Electro House", "house"),
    CanonicalExploreGenre("chicago house", "Chicago House", "house"),
    CanonicalExploreGenre("french house", "French House", "house"),
    CanonicalExploreGenre("tropical house", "Tropical House", "house"),
    CanonicalExploreGenre("detroit techno", "Detroit Techno", "techno"),
    CanonicalExploreGenre("dub techno", "Dub Techno", "techno"),
    CanonicalExploreGenre("minimal techno", "Minimal Techno", "techno"),
    CanonicalExploreGenre("acid techno", "Acid Techno", "techno"),
    CanonicalExploreGenre("hard techno", "Hard Techno", "techno"),
    CanonicalExploreGenre("melodic techno", "Melodic Techno", "techno"),
    CanonicalExploreGenre("psytrance", "Psytrance", "trance"),
    CanonicalExploreGenre("progressive trance", "Progressive Trance", "trance"),
    CanonicalExploreGenre("uplifting trance", "Uplifting Trance", "trance"),
    CanonicalExploreGenre("goa trance", "Goa Trance", "trance"),
    CanonicalExploreGenre("liquid funk", "Liquid Funk", "drum and bass"),
    CanonicalExploreGenre("neurofunk", "Neurofunk", "drum and bass"),
    CanonicalExploreGenre("jump up", "Jump Up", "drum and bass"),
    CanonicalExploreGenre("darkstep", "Darkstep", "drum and bass"),
    CanonicalExploreGenre("new jack swing", "New Jack Swing", "rnb"),
    CanonicalExploreGenre("northern soul", "Northern Soul", "soul"),
    CanonicalExploreGenre("southern soul", "Southern Soul", "soul"),
    CanonicalExploreGenre("psychedelic soul", "Psychedelic Soul", "soul"),
    CanonicalExploreGenre("blue-eyed soul", "Blue-eyed Soul", "soul"),
    CanonicalExploreGenre("p-funk", "P-Funk", "funk"),
    CanonicalExploreGenre("jazz-funk", "Jazz-Funk", "funk"),
    CanonicalExploreGenre("funk rock", "Funk Rock", "funk"),
    CanonicalExploreGenre("deep funk", "Deep Funk", "funk"),
    CanonicalExploreGenre("go-go", "Go-go", "funk"),
    CanonicalExploreGenre("nu-disco", "Nu-disco", "disco"),
    CanonicalExploreGenre("italo disco", "Italo Disco", "disco"),
    CanonicalExploreGenre("euro disco", "Euro Disco", "disco"),
    CanonicalExploreGenre("swing", "Swing", "jazz"),
    CanonicalExploreGenre("hard bop", "Hard Bop", "jazz"),
    CanonicalExploreGenre("free jazz", "Free Jazz", "jazz"),
    CanonicalExploreGenre("modal jazz", "Modal Jazz", "jazz"),
    CanonicalExploreGenre("latin jazz", "Latin Jazz", "jazz"),
    CanonicalExploreGenre("soul jazz", "Soul Jazz", "jazz"),
    CanonicalExploreGenre("dixieland", "Dixieland", "jazz"),
    CanonicalExploreGenre("avant-garde jazz", "Avant-garde Jazz", "jazz"),
    CanonicalExploreGenre("vocal jazz", "Vocal Jazz", "jazz"),
    CanonicalExploreGenre("gypsy jazz", "Gypsy Jazz", "jazz"),
    CanonicalExploreGenre("acid jazz", "Acid Jazz", "jazz"),
    CanonicalExploreGenre("power metal", "Power Metal", "metal"),
    CanonicalExploreGenre("progressive metal", "Progressive Metal", "metal"),
    CanonicalExploreGenre("speed metal", "Speed Metal", "metal"),
    CanonicalExploreGenre("groove metal", "Groove Metal", "metal"),
    CanonicalExploreGenre("glam metal", "Glam Metal", "metal"),
    CanonicalExploreGenre("pop metal", "Pop Metal", "metal"),
    CanonicalExploreGenre("alternative metal", "Alternative Metal", "metal"),
    CanonicalExploreGenre("nu metal", "Nu Metal", "metal"),
    CanonicalExploreGenre("symphonic metal", "Symphonic Metal", "metal"),
    CanonicalExploreGenre("folk metal", "Folk Metal", "metal"),
    CanonicalExploreGenre("gothic metal", "Gothic Metal", "metal"),
    CanonicalExploreGenre("industrial metal", "Industrial Metal", "metal"),
    CanonicalExploreGenre("sludge metal", "Sludge Metal", "metal"),
    CanonicalExploreGenre("stoner metal", "Stoner Metal", "metal"),
    CanonicalExploreGenre("metalcore", "Metalcore", "metal"),
    CanonicalExploreGenre("deathcore", "Deathcore", "metal"),
    CanonicalExploreGenre("avant-garde metal", "Avant-garde Metal", "metal"),
    CanonicalExploreGenre("neoclassical metal", "Neoclassical Metal", "metal"),
    CanonicalExploreGenre("melodic death metal", "Melodic Death Metal", "death metal"),
    CanonicalExploreGenre("technical death metal", "Technical Death Metal", "death metal"),
    // Recognized editorial style; the signed index still needs an exact native descriptor.
    CanonicalExploreGenre("progressive death metal", "Progressive Death Metal", "death metal"),
    CanonicalExploreGenre("brutal death metal", "Brutal Death Metal", "death metal"),
    CanonicalExploreGenre("old school death metal", "Old School Death Metal", "death metal"),
    CanonicalExploreGenre("blackened death metal", "Blackened Death Metal", "death metal"),
    CanonicalExploreGenre("death 'n' roll", "Death 'n' Roll", "death metal"),
    CanonicalExploreGenre("melodic black metal", "Melodic Black Metal", "black metal"),
    CanonicalExploreGenre("atmospheric black metal", "Atmospheric Black Metal", "black metal"),
    CanonicalExploreGenre("symphonic black metal", "Symphonic Black Metal", "black metal"),
    CanonicalExploreGenre("raw black metal", "Raw Black Metal", "black metal"),
    CanonicalExploreGenre("blackgaze", "Blackgaze", "black metal"),
    CanonicalExploreGenre("funeral doom metal", "Funeral Doom Metal", "doom metal"),
    CanonicalExploreGenre("death-doom metal", "Death-doom Metal", "doom metal"),
    CanonicalExploreGenre("epic doom metal", "Epic Doom Metal", "doom metal"),
    CanonicalExploreGenre("technical thrash metal", "Technical Thrash Metal", "thrash metal"),
    CanonicalExploreGenre("crossover thrash", "Crossover Thrash", "thrash metal"),
    CanonicalExploreGenre("djent", "Djent", "progressive metal"),
    CanonicalExploreGenre("melodic metalcore", "Melodic Metalcore", "metalcore"),
    CanonicalExploreGenre("progressive metalcore", "Progressive Metalcore", "metalcore"),
    CanonicalExploreGenre("anarcho-punk", "Anarcho-punk", "punk"),
    CanonicalExploreGenre("street punk", "Street Punk", "punk"),
    CanonicalExploreGenre("crust punk", "Crust Punk", "punk"),
    CanonicalExploreGenre("oi", "Oi!", "punk"),
    CanonicalExploreGenre("ska punk", "Ska Punk", "punk"),
    CanonicalExploreGenre("horror punk", "Horror Punk", "punk"),
    CanonicalExploreGenre("garage punk", "Garage Punk", "punk"),
    CanonicalExploreGenre("post-hardcore", "Post-hardcore", "hardcore punk"),
    CanonicalExploreGenre("melodic hardcore", "Melodic Hardcore", "hardcore punk"),
    CanonicalExploreGenre("youth crew", "Youth Crew", "hardcore punk"),
    CanonicalExploreGenre("cold wave", "Cold Wave", "post-punk"),
    CanonicalExploreGenre("dark wave", "Dark Wave", "post-punk"),
    CanonicalExploreGenre("no wave", "No Wave", "post-punk"),
    CanonicalExploreGenre("dance-punk", "Dance-punk", "post-punk"),
    CanonicalExploreGenre("medieval", "Música medieval", "classical"),
    CanonicalExploreGenre("modern classical", "Clássica moderna", "classical"),
    CanonicalExploreGenre("contemporary classical", "Clássica contemporânea", "classical"),
    CanonicalExploreGenre("choral", "Música coral", "classical"),
    CanonicalExploreGenre("orchestral", "Música orquestral", "classical"),
    CanonicalExploreGenre("classical period", "Classicismo", "classical"),
    CanonicalExploreGenre("contemporary folk", "Contemporary Folk", "folk"),
    CanonicalExploreGenre("celtic folk", "Celtic Folk", "folk"),
    CanonicalExploreGenre("dark folk", "Dark Folk", "folk"),
    CanonicalExploreGenre("freak folk", "Freak Folk", "folk"),
    CanonicalExploreGenre("neofolk", "Neofolk", "folk"),
    CanonicalExploreGenre("space music", "Space Music", "ambient"),
    CanonicalExploreGenre("ambient dub", "Ambient Dub", "ambient"),
    CanonicalExploreGenre("drone ambient", "Drone Ambient", "ambient"),
    CanonicalExploreGenre("acoustic blues", "Blues acústico", "blues"),
    CanonicalExploreGenre("delta blues", "Delta Blues", "blues"),
    CanonicalExploreGenre("chicago blues", "Chicago Blues", "blues"),
    CanonicalExploreGenre("electric blues", "Blues elétrico", "blues"),
    CanonicalExploreGenre("piedmont blues", "Piedmont Blues", "blues"),
    CanonicalExploreGenre("texas blues", "Texas Blues", "blues"),
    CanonicalExploreGenre("country blues", "Country Blues", "blues"),
    CanonicalExploreGenre("soul blues", "Soul Blues", "blues"),
    CanonicalExploreGenre("country pop", "Country Pop", "country"),
    CanonicalExploreGenre("country rock", "Country Rock", "country"),
    CanonicalExploreGenre("outlaw country", "Outlaw Country", "country"),
    CanonicalExploreGenre("honky tonk", "Honky Tonk", "country"),
    CanonicalExploreGenre("alt-country", "Alt-country", "country"),
    CanonicalExploreGenre("western swing", "Western Swing", "country"),
    CanonicalExploreGenre("country folk", "Country Folk", "country"),
    CanonicalExploreGenre("countrypolitan", "Countrypolitan", "country"),
    CanonicalExploreGenre("country gospel", "Country Gospel", "country"),
    CanonicalExploreGenre("roots reggae", "Roots Reggae", "reggae"),
    CanonicalExploreGenre("dub", "Dub", "reggae"),
    CanonicalExploreGenre("dancehall", "Dancehall", "reggae"),
    CanonicalExploreGenre("rocksteady", "Rocksteady", "reggae"),
    CanonicalExploreGenre("lovers rock", "Lovers Rock", "reggae"),
    CanonicalExploreGenre("reggae fusion", "Reggae Fusion", "reggae"),
    CanonicalExploreGenre("traditional gospel", "Traditional Gospel", "gospel"),
    CanonicalExploreGenre("contemporary gospel", "Contemporary Gospel", "gospel"),
    CanonicalExploreGenre("southern gospel", "Southern Gospel", "gospel"),
    CanonicalExploreGenre("urban contemporary gospel", "Urban Contemporary Gospel", "gospel"),
    CanonicalExploreGenre("tropicália", "Tropicália", "mpb"),
    CanonicalExploreGenre("clube da esquina", "Clube da Esquina", "mpb"),
    CanonicalExploreGenre("pagode", "Pagode", "samba"),
    CanonicalExploreGenre("samba de roda", "Samba De Roda", "samba"),
    CanonicalExploreGenre("samba-enredo", "Samba-enredo", "samba"),
    CanonicalExploreGenre("samba-canção", "Samba-canção", "samba"),
    CanonicalExploreGenre("partido alto", "Partido Alto", "samba"),
    CanonicalExploreGenre("samba rock", "Samba Rock", "samba"),
    CanonicalExploreGenre("sertanejo universitário", "Sertanejo universitário", "sertanejo"),
    CanonicalExploreGenre("sertanejo romântico", "Sertanejo romântico", "sertanejo"),
    CanonicalExploreGenre("música caipira", "Música caipira", "sertanejo"),
    CanonicalExploreGenre("baião", "Baião", "forró"),
    CanonicalExploreGenre("xote", "Xote", "forró"),
    CanonicalExploreGenre("xaxado", "Xaxado", "forró"),
    CanonicalExploreGenre("forró eletrônico", "Forró Eletrônico", "forró"),
    CanonicalExploreGenre("funk melody", "Funk Melody", "funk carioca"),
    CanonicalExploreGenre("funk ostentação", "Funk Ostentação", "funk carioca"),
    CanonicalExploreGenre("funk mandelão", "Funk Mandelão", "funk carioca"),
    CanonicalExploreGenre("salsa dura", "Salsa Dura", "salsa"),
    CanonicalExploreGenre("salsa romántica", "Salsa Romántica", "salsa"),
    CanonicalExploreGenre("dembow", "Dembow", "reggaeton"),
    CanonicalExploreGenre("city pop", "City Pop", "j-pop"),
    CanonicalExploreGenre("shibuya-kei", "Shibuya-kei", "j-pop"),
    CanonicalExploreGenre("mandopop", "Mandopop", "c-pop"),
    CanonicalExploreGenre("cantopop", "Cantopop", "c-pop"),
    CanonicalExploreGenre("hokkien pop", "Hokkien Pop", "c-pop"),
    CanonicalExploreGenre("hindustani classical", "Clássica hindustani", "indian classical"),
    CanonicalExploreGenre("carnatic classical", "Clássica carnática", "indian classical"),
    CanonicalExploreGenre("banda", "Banda", "regional mexican"),
    CanonicalExploreGenre("norteño", "Norteño", "regional mexican"),
    CanonicalExploreGenre("mariachi", "Mariachi", "regional mexican"),
    CanonicalExploreGenre("ranchera", "Ranchera", "regional mexican"),
    CanonicalExploreGenre("corrido", "Corrido", "regional mexican"),
    CanonicalExploreGenre("corridos tumbados", "Corridos Tumbados", "corrido"),
    CanonicalExploreGenre("frevo de rua", "Frevo de rua", "frevo"),
    CanonicalExploreGenre("frevo de bloco", "Frevo de bloco", "frevo"),
    CanonicalExploreGenre("frevo-canção", "Frevo-canção", "frevo"),
    CanonicalExploreGenre("frevo elétrico", "Frevo elétrico", "frevo"),
    CanonicalExploreGenre("brega calypso", "Brega Calypso", "brega"),
    CanonicalExploreGenre("tecnobrega", "Tecnobrega", "brega"),
    CanonicalExploreGenre("fado de coimbra", "Fado de Coimbra", "fado"),
    CanonicalExploreGenre("bulería", "Bulería", "flamenco"),
    CanonicalExploreGenre("soleá", "Soleá", "flamenco"),
)

internal val canonicalAllExploreGenres: List<CanonicalExploreGenre> =
    canonicalExploreGenres + canonicalExploreSubgenres

/**
 * Explicit source spelling crosswalk. These are NOT parent/child synonyms,
 * nor evidence that the official genre or a signed descriptor exists.
 * The editorial inventory reads this same table instead of maintaining a
 * second list. Keep provider-native identities untouched.
 */
internal val canonicalMusicBrainzGenreLabels = mapOf(
    "hip-hop" to "hip hop",
    "rnb" to "r&b",
    "alt-country" to "alternative country",
    "regional mexican" to "regional mexicano",
    "corridos tumbados" to "corrido tumbado",
    "cold wave" to "coldwave",
    "euro disco" to "euro-disco",
    "italo disco" to "italo-disco",
    "nu-disco" to "nu disco",
    "samba rock" to "samba-rock",
    "synthpop" to "synth-pop",
    "uplifting trance" to "melodic trance",
)

internal fun canonicalMusicBrainzGenreLabel(tag: String): String? =
    canonicalAllExploreGenres.firstOrNull { it.tag == tag }?.let {
        canonicalMusicBrainzGenreLabels[it.tag] ?: it.tag
    }

/** Frozen #227 matrix. Do not replace sparse categories after observing live results. */
internal val idmParityMainGenres = listOf(
    "pop", "rock", "hip-hop", "electronic", "jazz", "k-pop", "metal", "rnb", "folk",
)
internal val idmParitySubgenres = listOf(
    "hard rock", "house", "techno", "trance", "smooth jazz", "bluegrass",
)
internal val idmParityCapacityGenres = listOf("rock", "electronic", "jazz")

internal fun canonicalGenreBrowseId(genre: CanonicalExploreGenre): String =
    "catalog:GENRE:" + genre.tag

internal fun canonicalExploreGenreRelationsShelf(
    genre: CanonicalExploreGenre,
    discovered: List<CanonicalExploreGenre> = emptyList(),
    covers: Map<String, String> = emptyMap(),
): HomeShelf? {
    val categories = (canonicalAllExploreGenres + discovered).distinctBy { it.tag }
    // Resolve again against the current snapshot, not an obsolete navigation object.
    val current = categories.firstOrNull { it.tag == genre.tag } ?: return null
    // Exactly one edge: never recursively flatten descendants into this shelf.
    val children = categories.filter { it.parentTag == current.tag && it.tag != current.tag }
    val neighbours = children.ifEmpty {
        val parent = current.parentTag?.takeIf { tag -> categories.any { it.tag == tag } }
            ?: return null
        categories.filter { it.parentTag == parent && it.tag != current.tag }
    }
    if (neighbours.isEmpty()) return null
    val label = if (children.isNotEmpty()) "Subgêneros" else "Estilos relacionados"
    return HomeShelf(label, neighbours.map { related ->
        ShelfItem(
            title = related.title,
            subtitle = "",
            thumbnailUrl = covers[related.tag],
            videoId = null,
            browseId = canonicalGenreBrowseId(related),
        )
    }, catalogRole = CatalogShelfRole.GENRE_RELATIONS)
}

private val genreQueryAccents = Regex("\\p{M}+")
private val genreQueryWhitespace = Regex("\\s+")
private val genreQueryDashes = Regex("[-‐‑‒–—−]")
private val genreSearchAliases = mapOf(
    "k-pop" to setOf("kpop"),
    "j-pop" to setOf("jpop"),
    "c-pop" to setOf("cpop"),
    "t-pop" to setOf("tpop"),
    "v-pop" to setOf("vpop"),
    "p-pop" to setOf("ppop"),
    "hip-hop" to setOf("hiphop"),
    "rnb" to setOf("r&b", "r and b", "rhythm and blues"),
)
private fun normalizedGenreQuery(value: String): String =
    Normalizer.normalize(value.trim(), Normalizer.Form.NFD)
        .replace(genreQueryAccents, "")
        .lowercase(Locale.ROOT)
        .replace(genreQueryDashes, " ")
        .replace(genreQueryWhitespace, " ")
        .trim()

/** Search result categories are local navigation metadata, never music matches. */
internal fun canonicalExploreGenreSearchHits(
    query: String,
    limit: Int = 6,
    discovered: List<CanonicalExploreGenre> = emptyList(),
    covers: Map<String, String> = emptyMap(),
): List<ShelfItem> {
    val term = normalizedGenreQuery(query)
    if (term.length < 2) return emptyList()
    // Match only at a word boundary, not the suffix of alternative/progressive.
    fun matches(normalized: String): Boolean {
        return normalized == term || normalized.startsWith(term) ||
            normalized.indices.any { index ->
                index > 0 && !normalized[index-1].isLetterOrDigit() &&
                    normalized.startsWith(term,index)
            }
    }
    return (canonicalAllExploreGenres + discovered).distinctBy { it.tag }.asSequence()
        .mapNotNull { genre ->
            val title = normalizedGenreQuery(genre.title)
            val tag = normalizedGenreQuery(genre.tag)
            val aliases = (genreSearchAliases[genre.tag].orEmpty() +
                listOfNotNull(canonicalMusicBrainzGenreLabels[genre.tag]))
                .map(::normalizedGenreQuery)
            // Exact route first; an alternate spelling is never another route.
            when {
                tag == term -> genre to 0
                title == term -> genre to 1
                term in aliases -> genre to 2
                title.startsWith(term) || tag.startsWith(term) -> genre to 3
                matches(title) || matches(tag) -> genre to 4
                else -> null
            }
        }
        .sortedWith(compareBy<Pair<CanonicalExploreGenre, Int>> { it.second }
            .thenBy { if (it.first.parentTag == null) 0 else 1 }.thenBy { it.first.title })
        .take(limit.coerceIn(0, 12))
        .map { (genre, _) ->
            ShelfItem(
                title = genre.title,
                // Both parent genres and child styles are category destinations.
                // Their taxonomy relationship lives on the genre page,
                // not in a second gray label in Apple-style Search.
                subtitle = "Categoria",
                thumbnailUrl = covers[genre.tag],
                videoId = null,
                browseId = canonicalGenreBrowseId(genre),
            )
        }
        .toList()
}
