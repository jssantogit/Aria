package com.music.aria.data.catalog.provider.spotify

import kotlinx.serialization.json.*
import java.net.URI

internal data class Entry(
    val key: Key, val title: String, val image: String? = null, val credit: String? = null,
    val date: String? = null, val durationMs: Long? = null, val plays: Long? = null,
    val number: Int? = null, val disc: Int? = null, val explicit: Boolean = false,
    val albumType: String? = null, val position: Int? = null, val added: String? = null,
    val label: String? = null, val description: String? = null, val followers: Long? = null,
    val listeners: Long? = null, val rank: Long? = null, val owner: Key? = null,
    val available: Boolean? = null, val precision: String? = null, val occurrence: String? = null,
    val artistNativeId: String? = null, val albumNativeId: String? = null,
    val recordingIsrc: String? = null,
)
internal enum class Section {
    TRACKS, ARTISTS, ALBUMS, SINGLES, PLAYLISTS, SHOWS, EPISODES, TOP, RELATED,
    DISCOGRAPHY, RECOMMENDED, EVENTS, RECENT_ARTISTS, MEMBERS, PICK, LATEST, POPULAR,
    COMPILATIONS, APPEARS, FEATURING, DISCOVERED, CURATED, MORE_ALBUMS, EDITIONS
}
internal data class Page(
    val subject: Entry? = null,
    val groups: Map<Section,List<Entry>> = emptyMap(),
    val notes: List<String> = emptyList(),
    val next: Query? = null,
    val raw: Int = 0,
    val total: Int? = null,
    val partial: Boolean = false,
    val rejected: Int = 0,
    val revision: String? = null, val request: Query? = null,
    val searchSlices: Map<Section,SearchSlice> = emptyMap(),
)
/** Each search bucket has its own physical positions. The general mixed
 * page cursor cannot be reused for a single kind. */
internal data class SearchSlice(val rawCount:Int,val nextOffset:Int?,val incomplete:Boolean)
internal typealias Obj = JsonObject
internal fun Obj.child(key: String) = get(key) as? JsonObject
private fun Obj.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun Obj.rows(key: String = "items") = (get(key) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
private fun Obj.count() = text("totalCount")?.toIntOrNull()?.takeIf { it >= 0 }
private fun Obj.number(key: String) = text(key)?.toLongOrNull()?.takeIf { it >= 0 }
private fun Obj.person() = child("profile")?.text("name") ?: text("name")
private fun Obj.art(): String? {
    val sources = child("coverArt") ?: child("visuals")?.child("avatarImage")
        ?: child("images")?.rows()?.firstOrNull() ?: child("avatarImage")
    val link = sources?.rows("sources")?.maxByOrNull { it.number("width") ?: it.number("maxWidth") ?: 0L }?.text("url")
        ?: text("image_url") ?: return null
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    return link.takeIf { uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
        (uri.host?.endsWith(".scdn.co") == true || uri.host?.endsWith(".spotifycdn.com") == true) }
}
private fun Obj.artists() = listOf("firstArtist", "otherArtists", "artists")
    .flatMap { child(it)?.rows().orEmpty() }.distinctBy { it.text("uri") ?: it.person() }
/** Exact typed metadata only; artist names and images never synthesize IDs. */
private fun Obj.exactKey(kind:Kind):Key? {
    val main=text("uri");val alternate=text("_uri")
    if(main!=null&&alternate!=null&&main!=alternate)return null
    val key=Key.parse(main?:alternate)?:return null
    return key.takeIf{it.kind==kind&&text("id")?.let{id->id==it.id}!=false}
}
private fun Obj.recordingCode():String? {
    val raw=listOfNotNull(text("isrc"),child("externalIds")?.text("isrc"),child("external_ids")?.text("isrc"))
    val normalized=raw.map{it.replace("-","").uppercase(java.util.Locale.ROOT)}
    if(normalized.any{!it.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}"))})return null
    return normalized.distinct().singleOrNull()
}
private fun Obj.releaseDate(): String? {
    val iso = text("isoString")?.substringBefore('T')
    val year = text("year")?.toIntOrNull() ?: iso?.take(4)?.toIntOrNull() ?: return null
    if (year !in 1..9999) return null
    val y = year.toString().padStart(4,'0')
    if (text("precision") == "YEAR") return y
    val m = text("month")?.toIntOrNull() ?: iso?.split('-')?.getOrNull(1)?.toIntOrNull() ?: return y
    val month = runCatching { java.time.YearMonth.of(year,m) }.getOrNull() ?: return null
    if (text("precision") == "MONTH") return month.toString()
    val d = text("day")?.toIntOrNull() ?: iso?.split('-')?.getOrNull(2)?.toIntOrNull() ?: return month.toString()
    return runCatching { month.atDay(d).toString() }.getOrNull()
}
private fun Obj.entry(kind: Kind): Entry? {
    if (text("mediaType") == "VIDEO" || (get("mediaTypes") as? JsonArray)?.let { it.isNotEmpty() && JsonPrimitive("AUDIO") !in it } == true) return null
    val main = text("uri")
    val alternate = text("_uri")
    if (main != null && alternate != null && main != alternate) return null
    val key = Key.parse(main ?: alternate) ?: return null
    if (key.kind != kind || text("id")?.let { it != key.id } == true) return null
    val title = person() ?: text("title") ?: key.id.takeIf { kind == Kind.USER } ?: return null
    val album = child("albumOfTrack")
    val profile = child("profile")
    val stats = child("stats")
    val date = child("date") ?: child("releaseDate") ?: album?.child("date")
    val owner = child("ownerV2")?.child("data")
    val credits=artists()
    val by = credits.mapNotNull { it.person() }.joinToString(", ").ifBlank { null }
    return Entry(key, title, art() ?: album?.art(),
        by ?: owner?.text("name") ?: text("owner_name") ?: child("publisher")?.text("name") ?: child("location")?.text("city"),
        date?.releaseDate() ?: text("startDateIsoString"),
        (child("duration") ?: child("trackDuration"))?.number("totalMilliseconds"),
        number("playcount"), text("trackNumber")?.toIntOrNull(), text("discNumber")?.toIntOrNull(),
        child("contentRating")?.text("label") == "EXPLICIT", text("type"),
        label = text("label"), description = profile?.child("biography")?.text("text") ?: text("description"),
        followers = stats?.number("followers") ?: number("followers") ?: number("followers_count"),
        listeners = stats?.number("monthlyListeners"), rank = stats?.number("worldRank")?.takeIf { it > 0 },
        owner = Key.parse(owner?.text("uri") ?: text("owner_uri"))?.takeIf { it.kind == Kind.USER },
        available = child("playability")?.text("playable")?.toBooleanStrictOrNull(),
        precision = date?.text("precision"),
        artistNativeId=credits.singleOrNull()?.exactKey(Kind.ARTIST)?.id,
        albumNativeId=album?.exactKey(Kind.ALBUM)?.id,
        recordingIsrc=if(kind==Kind.TRACK)recordingCode() else null)
}

internal fun decode(q: Query, response: Obj): Page {
    val groups = linkedMapOf<Section,List<Entry>>()
    val searchSlices = linkedMapOf<Section,SearchSlice>()
    val notes = mutableListOf<String>()
    var rejected = 0
    var next: Query? = null
    var raw = 0
    var total: Int? = null
    var incomplete = false
    val data = if (q.op in setOf(Operation.PROFILE,Operation.CREDITS)) response
        else requireNotNull(response.child("data"))
    if (q.op == Operation.COLORS) {
        val first = data.rows(q.op.root).first()
        return Page(notes = listOf("colorRaw","colorDark","colorLight").map {
            requireNotNull(first.child(it)?.text("hex")).also { hex -> require(hex.matches(Regex("#[a-fA-F0-9]{6}"))) }
        })
    }
    if (q.op == Operation.ARTIST_CONCERTS && data.child("artistUnion")?.text("uri") != null)
        require(Key.parse(data.child("artistUnion")?.text("uri")) == q.key)
    val node = if (q.op == Operation.PROFILE || q.op == Operation.CREDITS) data else requireNotNull(data.child(q.op.root))
    val subject = q.key?.takeIf { it.kind.op == q.op }?.let { key ->
        requireNotNull(node.entry(key.kind)).also { require(it.key == key) }
    }
    if (q.key != null && node.text("uri") != null) require(Key.parse(node.text("uri")) == q.key)
    fun add(section: Section, entries: List<Entry>) {
        if (entries.isNotEmpty()) groups[section] = if (section == Section.MEMBERS) entries else entries.distinctBy { it.key }
    }
    fun list(section: Section, rows: List<Obj>, kind: Kind) {
        add(section, rows.mapNotNull { row -> row.entry(kind).also { if (it == null) rejected++ } })
    }
    fun page(container: Obj): List<Obj> {
        val items = requireNotNull(container["items"] as? JsonArray)
        val size = items.size
        val n = container.count()
        total = maxOf(total ?: 0, n ?: 0).takeIf { n != null || total != null }
        val end = q.offset + size
        val pending = if (n != null) end < n else size >= q.limit
        if (pending && size == 0) incomplete = true
        if (pending && size > 0 && end <= 1_000_000) {
            if (next == null || end < requireNotNull(next).offset) next = q.copy(offset = end)
        } else if (pending) incomplete = true
        raw = maxOf(raw, size)
        return items.map { it as? Obj ?: JsonObject(emptyMap()) }
    }
    fun releases(rows: List<Obj>) = rows.flatMap { it.child("releases")?.rows().orEmpty() }
    when (q.op) {
        Operation.SEARCH -> {
            val mapping = listOf(
                Triple("tracksV2", Section.TRACKS, Kind.TRACK), Triple("artists",Section.ARTISTS,Kind.ARTIST),
                Triple("albumsV2",Section.ALBUMS,Kind.ALBUM), Triple("playlists",Section.PLAYLISTS,Kind.PLAYLIST),
                Triple("podcasts",Section.SHOWS,Kind.SHOW), Triple("episodes",Section.EPISODES,Kind.EPISODE))
            require(mapping.any { node.child(it.first) != null })
            for ((key, section, kind) in mapping) {
                val container = node.child(key) ?: continue
                val physicalRows=page(container)
                val count=physicalRows.size
                val end=q.offset+count
                val declared=container.count()
                val pending=declared?.let{end<it} ?: (count>=q.limit)
                val nextOffset=end.takeIf{pending&&count>0&&end<=1_000_000}
                searchSlices[section]=SearchSlice(count,nextOffset,pending&&nextOffset==null)
                list(section,physicalRows.mapNotNull { (it.child("item") ?: it).child("data") },kind)
            }
        }
        Operation.TRACK -> {
            list(Section.ARTISTS,node.artists(),Kind.ARTIST)
            list(Section.ALBUMS,listOfNotNull(node.child("albumOfTrack")),Kind.ALBUM)
        }
        Operation.ARTIST -> {
            val disc = node.child("discography")
            val related = node.child("relatedContent")
            val profile = node.child("profile")
            val pin = profile?.child("pinnedItem")?.child("itemV2")?.child("data")
            val pinKind = Key.parse(pin?.text("uri"))?.kind
            if (pin != null && pinKind != null) list(Section.PICK,listOf(pin),pinKind)
            list(Section.LATEST,listOfNotNull(disc?.child("latest")),Kind.ALBUM)
            list(Section.POPULAR,disc?.child("popularReleasesAlbums")?.rows().orEmpty(),Kind.ALBUM)
            add(Section.TOP,disc?.child("topTracks")?.rows().orEmpty().mapNotNull { it.child("track")?.entry(Kind.TRACK) })
            list(Section.ALBUMS,releases(disc?.child("albums")?.rows().orEmpty()),Kind.ALBUM)
            list(Section.SINGLES,releases(disc?.child("singles")?.rows().orEmpty()),Kind.ALBUM)
            list(Section.COMPILATIONS,releases(disc?.child("compilations")?.rows().orEmpty()),Kind.ALBUM)
            list(Section.APPEARS,releases(related?.child("appearsOn")?.rows().orEmpty()),Kind.ALBUM)
            list(Section.CURATED,profile?.child("playlistsV2")?.rows().orEmpty().mapNotNull { it.child("data") },Kind.PLAYLIST)
            list(Section.FEATURING,related?.child("featuringV2")?.rows().orEmpty().mapNotNull { it.child("data") },Kind.PLAYLIST)
            list(Section.DISCOVERED,related?.child("discoveredOnV2")?.rows().orEmpty().mapNotNull { it.child("data") },Kind.PLAYLIST)
            list(Section.RELATED,related?.child("relatedArtists")?.rows().orEmpty(),Kind.ARTIST)
            list(Section.EVENTS,node.child("goods")?.child("concerts")?.rows().orEmpty().mapNotNull { it.child("data") },Kind.CONCERT)
            val cities = node.child("stats")?.child("topCities")?.rows().orEmpty().mapNotNull {
                val city = it.text("city") ?: return@mapNotNull null
                listOfNotNull(city,it.text("country"),it.number("numberOfListeners")?.toString()).joinToString(" · ")
            }
            if (cities.isNotEmpty()) notes += "Ouvintes por cidade\n" + cities.joinToString("\n")
        }
        Operation.ALBUM, Operation.PLAYLIST -> {
            val playlist = q.op == Operation.PLAYLIST
            val rows = page(requireNotNull(node.child(if (playlist) "content" else "tracksV2")))
            add(Section.MEMBERS,rows.mapIndexedNotNull { i, item ->
                val row = if (playlist) item.child("itemV2")?.child("data")
                    ?: item.child("itemV3")?.child("data") else item.child("track")
                val entry = row?.entry(Kind.TRACK)
                if (entry == null) rejected++
                entry?.copy(position = q.offset + i + 1, occurrence = item.text("uid").takeIf { playlist }, added = item.child("addedAt")?.text("isoString"),
                    image = entry.image ?: subject?.image?.takeUnless { playlist })
            })
            if (!playlist && q.offset == 0) {
                list(Section.ARTISTS,node.artists(),Kind.ARTIST)
                list(Section.EDITIONS,node.child("releases")?.rows().orEmpty().filter { it.text("uri") != subject?.key?.uri },Kind.ALBUM)
                list(Section.MORE_ALBUMS,node.child("moreAlbumsByArtist")?.rows().orEmpty().flatMap {
                    it.child("discography")?.child("popularReleasesAlbums")?.rows().orEmpty()
                }.filter { it.text("uri") != subject?.key?.uri },Kind.ALBUM)
            }
        }
        Operation.ARTIST_RELATED -> list(Section.RELATED,
            requireNotNull(node.child("relatedContent")?.child("relatedArtists")).rows(),Kind.ARTIST)
        Operation.ARTIST_DISCOGRAPHY -> list(Section.DISCOGRAPHY,
            releases(page(requireNotNull(node.child("discography")?.child("all")))),Kind.ALBUM)
        Operation.SIMILAR_ALBUMS -> {
            require(node["items"] is JsonArray)
            list(Section.RECOMMENDED,node.rows().mapNotNull { it.child("data") }, Kind.ALBUM)
        }
        Operation.ARTIST_CONCERTS -> list(Section.EVENTS,requireNotNull(node.child("concerts")).rows().mapNotNull { it.child("data") },Kind.CONCERT)
        Operation.EPISODE -> list(Section.SHOWS,listOfNotNull(node.child("podcastV2")?.child("data")),Kind.SHOW)
        Operation.SHOW -> {
            node.child("publisher")?.text("name")?.let { notes += it }
            val topics = node.child("topics")?.rows().orEmpty().mapNotNull { it.text("title") }
            if (topics.isNotEmpty()) notes += topics.joinToString(" · ")
            node.child("rating")?.child("averageRating")?.takeIf { it.text("showAverage") == "true" }
                ?.text("average")?.toDoubleOrNull()?.takeIf { it in 0.0..5.0 }?.let { notes += "★ %.1f".format(it) }
            // Overview links can be URI-only. SHOW_EPISODES supplies the full first page.
            list(Section.EPISODES,node.child("episodesV2")?.rows().orEmpty().mapNotNull {
                it.child("entity")?.child("data")?.takeIf { episode -> episode.text("name") != null }
            },Kind.EPISODE)
            next = Query(Operation.SHOW_EPISODES,q.value)
        }
        Operation.SHOW_EPISODES -> list(Section.EPISODES,page(requireNotNull(node.child("episodesV2")))
            .mapNotNull { it.child("entity")?.child("data") }, Kind.EPISODE)
        Operation.CREDITS -> {
            require(Key.parse(node.text("trackUri")) == q.key && node["roleCredits"] is JsonArray)
            val people = mutableListOf<Obj>()
            for (role in node.rows("roleCredits")) {
                val artists = role.rows("artists")
                people += artists.filter { it.text("uri") != null }
                val names = artists.mapNotNull { it.person() }
                if (names.isNotEmpty()) notes += listOfNotNull(role.text("roleTitle"),names.joinToString(", ")).joinToString(" · ")
            }
            list(Section.ARTISTS, people, Kind.ARTIST)
        }
        Operation.PROFILE -> {
            list(Section.PLAYLISTS,node.rows("public_playlists"),Kind.PLAYLIST)
            list(Section.RECENT_ARTISTS,node.rows("recently_played_artists"),Kind.ARTIST)
            incomplete = (node.number("total_public_playlists_count") ?: 0) > node.rows("public_playlists").size
        }
        Operation.COLORS -> error("palette")
    }
    if (q.op == Operation.ARTIST) {
        // The artist pick often lacks the release date present on the same latest album.
        // Enrich only by exact typed identity. A role still owns just one visible card.
        val variants = groups.values.flatten().groupBy { it.key }
        val seen = mutableSetOf<Key>()
        for ((section, entries) in groups.toMap()) {
            val unique = entries.filter { seen.add(it.key) }.map { item ->
                val rows = variants.getValue(item.key)
                val dated = rows.filter { it.date != null }.distinctBy { it.date }.singleOrNull()
                item.copy(image = item.image ?: rows.firstNotNullOfOrNull { it.image },
                    credit = item.credit ?: rows.firstNotNullOfOrNull { it.credit },
                    date = dated?.date, precision = dated?.precision,
                    label = item.label ?: rows.mapNotNull { it.label }.distinct().singleOrNull())
            }
            if (unique.isEmpty()) groups.remove(section) else groups[section] = unique
        }
    }
    return Page(subject,groups,notes,next,raw,total,incomplete || rejected > 0,rejected,node.text("revisionId"),q,searchSlices)
}

internal fun decodePublic(query: Query, node: Obj): Page {
    val key = requireNotNull(query.key)
    val entity = requireNotNull(Key.parse(node.text("uri")))
    val showPreview = key.kind == Kind.SHOW && entity.kind == Kind.EPISODE &&
        Key.parse(node.text("relatedEntityUri")) == key
    require((key == entity || showPreview) && node.text("id") == entity.id)
    fun read(row: Obj): Entry? {
        val id = Key.parse(row.text("uri")) ?: return null
        val name = row.text("name") ?: row.text("title") ?: return null
        val sources = row.child("visualIdentity")?.get("image")
        val art = sources?.let { buildJsonObject { putJsonObject("coverArt") { put("sources", it) } }.art() }
        val by = row.rows("artists").mapNotNull { it.text("name") }.joinToString(", ")
        return Entry(id,name,art,by.ifBlank { row.text("subtitle") },row.child("releaseDate")?.releaseDate(),
            row.number("duration"),explicit = row.text("isExplicit") == "true")
    }
    val item = requireNotNull(read(node))
    if (showPreview) return Page(groups = mapOf(Section.EPISODES to listOf(item)),
        notes = listOf("Episódio em destaque"),partial = true)
    val groups = linkedMapOf<Section,List<Entry>>()
    val artists = node.rows("artists").mapNotNull { it.entry(Kind.ARTIST) }
    if (artists.isNotEmpty()) groups[Section.ARTISTS] = artists
    val members = node.rows("trackList").mapIndexedNotNull { i, row ->
        read(row)?.takeIf { it.key.kind == Kind.TRACK }?.copy(position = i+1,
            image = item.image?.takeIf { key.kind == Kind.ALBUM })
    }
    if (members.isNotEmpty()) groups[if (key.kind == Kind.ARTIST) Section.TOP else Section.MEMBERS] = members
    return Page(item,groups,notes = listOf("Prévia pública do catálogo"),raw = members.size,
        partial = key.kind in setOf(Kind.PLAYLIST,Kind.ARTIST,Kind.ALBUM))
}
