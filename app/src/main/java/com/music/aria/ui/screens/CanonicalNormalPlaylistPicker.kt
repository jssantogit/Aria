package com.music.aria.ui.screens

import android.content.Context
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.catalog.OpenSubsonicLibraryProviderConfigurationReader
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.provider.opensubsonic.AndroidKeystoreOpenSubsonicCredentialStore
import com.music.aria.data.catalog.provider.opensubsonic.OpenSubsonicAccountRepository
import com.music.aria.data.catalog.provider.opensubsonic.SharedPrefsOpenSubsonicAccountPersistence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A new playlist on a genuinely local-only catalog should not present a
 * misleading multi-source choice. Existing persisted null (all-sources) values
 * are never migrated or replaced when opening an editor.
 */
internal fun defaultCanonicalNormalPlaylistSource(keys: List<String>): String? =
    "local-mediastore".takeIf { keys == listOf(it) }

/** Preserves the user's hand-picked order, with no implicit duplicate members. */
internal fun toggleCanonicalStaticMember(ids: List<String>, id: String): List<String> =
    if (id in ids) ids.filterNot { it == id } else ids + id

/** The group's full, current RecordingIds determine its checked state. */
internal fun allCanonicalGroupMembersSelected(
    members: List<String>, selected: List<String>,
): Boolean = members.isNotEmpty() && members.all { it in selected }

/** One tap on an album or artist toggles its complete verified set, preserving order. */
internal fun toggleCanonicalGroupMembers(
    members: List<String>, selected: List<String>,
): List<String> = if (allCanonicalGroupMembersSelected(members, selected)) {
    selected.filterNot { it in members }
} else {
    (selected + members).distinct()
}

/** Reorders one selected RecordingId without fabricating any media identity. */
internal fun moveCanonicalStaticMember(
    ids: List<String>, id: String, towardStart: Boolean,
): List<String> {
    val from = ids.indexOf(id)
    val to = from + if (towardStart) -1 else 1
    if (from !in ids.indices || to !in ids.indices) return ids
    return ids.toMutableList().apply {
        this[from] = ids[to]
        this[to] = ids[from]
    }
}

/** Typed canonical artist/release navigation, not text-based grouping of songs. */
internal enum class CanonicalPlaylistBrowseType { TRACKS, ALBUMS, ARTISTS }

internal data class CanonicalPlaylistBrowseGroup(
    val id: String,
    val title: String,
    val type: CanonicalPlaylistBrowseType,
    val artworkRow: V2DisplayRow? = null,
)

private const val DISPLAY_ARTIST_PREFIX = "browse-display-artist:"

internal fun playlistDisplayArtistGroupId(name: String) = DISPLAY_ARTIST_PREFIX + name

/** Browse-only group IDs never masquerade as canonical ArtistIds. */
internal fun playlistDisplayArtistNameFromGroupId(id: String): String? =
    id.takeIf { it.startsWith(DISPLAY_ARTIST_PREFIX) }
        ?.removePrefix(DISPLAY_ARTIST_PREFIX)

internal fun filterCanonicalPlaylistBrowseGroups(
    groups: List<CanonicalPlaylistBrowseGroup>, term: String,
): List<CanonicalPlaylistBrowseGroup> =
    groups.filter { it.title.contains(term.trim(), ignoreCase = true) }
        .distinctBy { it.type to it.id }
        .sortedWith(compareBy({ it.title.lowercase() }, { it.id }))
        .take(100)

/**
 * Releases use actual ReleaseIds. Artists prefer verified canonical ArtistIds;
 * incompletely credited provider libraries also expose exact display-name
 * browse groups. These groups are UI-only and resolve to real RecordingIds
 * backed by the currently selected provider, never a fabricated ArtistId.
 */
internal suspend fun canonicalNormalPlaylistBrowseGroups(
    context: Context,
    term: String,
    type: CanonicalPlaylistBrowseType,
    sourceProviderKey: String? = null,
): List<CanonicalPlaylistBrowseGroup> = withContext(Dispatchers.IO) {
    if (type == CanonicalPlaylistBrowseType.TRACKS) return@withContext emptyList()
    val app = context.applicationContext
    val keys = activeCanonicalPlaylistProviderKeys(app, sourceProviderKey)
    val dao = CanonicalCatalogDatabase.get(app).catalogDao()
    val groups = keys.flatMap { provider ->
        when (type) {
            CanonicalPlaylistBrowseType.ALBUMS ->
                dao.searchProviderScopedReleases(provider, term.trim()).map {
                    CanonicalPlaylistBrowseGroup(it.id, it.title, type)
                }
            CanonicalPlaylistBrowseType.ARTISTS -> {
                val credited = dao.searchProviderScopedArtists(provider, term.trim()).map {
                    CanonicalPlaylistBrowseGroup(it.id, it.name, type)
                }
                val creditedNames = credited.mapTo(HashSet()) { it.title.lowercase() }
                val displayOnly = dao.playlistDisplayArtistNames(provider, term.trim())
                    .filterNot { it.lowercase() in creditedNames }
                    .map { CanonicalPlaylistBrowseGroup(
                        playlistDisplayArtistGroupId(it), it, type,
                    ) }
                credited + displayOnly
            }
            else -> emptyList()
        }
    }
    val filtered = filterCanonicalPlaylistBrowseGroups(groups, term)
    if (filtered.isEmpty()) return@withContext filtered
    val coverRecords = when (type) {
        CanonicalPlaylistBrowseType.ALBUMS ->
            dao.playlistAlbumCoverRecordingIds(keys, filtered.map { it.id })
        CanonicalPlaylistBrowseType.ARTISTS -> {
            val credited = filtered.filterNot { it.id.startsWith(DISPLAY_ARTIST_PREFIX) }
            val display = filtered.filter { it.id.startsWith(DISPLAY_ARTIST_PREFIX) }
            val creditArt = if (credited.isEmpty()) emptyList() else
                dao.playlistCreditedArtistCoverRecordingIds(keys, credited.map { it.id })
            val displayArt = if (display.isEmpty()) emptyList() else
                dao.playlistDisplayArtistCoverRecordingIds(
                    keys, display.map { it.id.removePrefix(DISPLAY_ARTIST_PREFIX) },
                ).map { it.copy(groupId = playlistDisplayArtistGroupId(it.groupId)) }
            creditArt + displayArt
        }
        CanonicalPlaylistBrowseType.TRACKS -> emptyList()
    }
    val byId = coverRecords.map { it.recordingId }.distinct().chunked(400)
        .flatMap { dao.recordingsByIds(it) }.associateBy { it.id }
    val artwork = canonicalNormalRows(
        dao, coverRecords.mapNotNull { byId[it.recordingId] }, keys,
    ).associateBy { it.id }
    val artByGroup = coverRecords.associate { it.groupId to artwork[it.recordingId] }
    filtered.map { it.copy(artworkRow = artByGroup[it.id]) }
}

internal suspend fun canonicalNormalPlaylistGroupTracks(
    context: Context,
    group: CanonicalPlaylistBrowseGroup,
    sourceProviderKey: String? = null,
): List<V2DisplayRow> = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val keys = activeCanonicalPlaylistProviderKeys(app, sourceProviderKey)
    val dao = CanonicalCatalogDatabase.get(app).catalogDao()
    val ids = keys.flatMap { provider ->
        when (group.type) {
            CanonicalPlaylistBrowseType.ALBUMS ->
                dao.providerScopedReleaseRecordingIds(provider, group.id)
            CanonicalPlaylistBrowseType.ARTISTS ->
                if (group.id.startsWith(DISPLAY_ARTIST_PREFIX)) {
                    dao.playlistDisplayArtistRecordingIds(
                        provider, group.id.removePrefix(DISPLAY_ARTIST_PREFIX),
                    )
                } else dao.providerScopedArtistRecordingIds(provider, group.id)
            CanonicalPlaylistBrowseType.TRACKS -> emptyList()
        }
    }.distinct()
    if (ids.isEmpty()) return@withContext emptyList()
    val byId = ids.chunked(400).flatMap { dao.recordingsByIds(it) }.associateBy { it.id }
    canonicalNormalRows(dao, ids.mapNotNull(byId::get), keys)
}

/**
 * Search is capped at 200 rows per request inside SQLite, not 200 recordings
 * from the whole library. Every row is associated with a currently configured
 * local or authenticated OpenSubsonic source.
 */
internal suspend fun canonicalNormalPlaylistSearch(
    context: Context,
    term: String,
    sourceProviderKey: String? = null,
): List<V2DisplayRow> = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val keys = activeCanonicalPlaylistProviderKeys(app, sourceProviderKey)
    if (keys.isEmpty()) return@withContext emptyList()
    val dao = CanonicalCatalogDatabase.get(app).catalogDao()
    val recordings = dao.searchAvailableRecordingsForPlaylist(keys, term.trim())
    canonicalNormalRows(dao, recordings, keys)
}

/** Shared read-only identity mapping for display and playback, in bounded SQLite batches. */
internal suspend fun canonicalSavedPlaylistRecordingIds(
    dao: com.music.aria.data.catalog.CanonicalCatalogDao,
    ids: List<String>,
): Map<String, String?> {
    val distinctIds = ids.distinct()
    val directIds = distinctIds.chunked(400)
        .flatMap { dao.recordingsByIds(it) }.mapTo(HashSet()) { it.id }
    val claimsById = distinctIds.chunked(400)
        .flatMap { dao.musicBrainzRecordingIds(it) }.groupBy { it.musicBrainzId }
    return distinctIds.associateWith { requested ->
        val claims = (listOf(requested).takeIf { requested in directIds }.orEmpty() +
            claimsById[requested].orEmpty().map { it.recordingId }).distinct()
        claims.singleOrNull()
    }
}

/** Select by saved membership first, then resolve for playback; fail closed on ambiguity. */
internal suspend fun resolveSavedPlaylistPlaybackIds(
    dao: com.music.aria.data.catalog.CanonicalCatalogDao,
    selected: List<String>,
): List<String>? {
    val resolved = canonicalSavedPlaylistRecordingIds(dao, selected)
    return selected.map { resolved[it] ?: return null }
}

internal fun savedPlaylistUnavailableRow(
    requested: String,
    labels: Map<String, CatalogMetadataRecordingLabel>,
): V2DisplayRow = metadataOnlyUnavailablePlaylistRow(requested, labels[requested])

/** A saved playlist keeps unavailable IDs; only known current records get labels. */
internal suspend fun canonicalNormalPlaylistSelectedRows(
    context: Context,
    ids: List<String>,
    sourceProviderKey: String? = null,
): List<V2DisplayRow> = withContext(Dispatchers.IO) {
    if (ids.isEmpty()) return@withContext emptyList()
    val app = context.applicationContext
    val keys = activeCanonicalPlaylistProviderKeys(app, sourceProviderKey)
    val dao = CanonicalCatalogDatabase.get(app).catalogDao()
    val canonicalIdByRequestedId = canonicalSavedPlaylistRecordingIds(dao, ids)
    val recordingIds = canonicalIdByRequestedId.values.filterNotNull().distinct()
    val recordings = recordingIds.chunked(400).flatMap { dao.recordingsByIds(it) }
    // A recording can survive in the canonical DB after its chosen source
    // disappears. Metadata alone must not mark it as playable/available.
    val available = if (keys.isEmpty()) emptySet() else recordingIds.chunked(400)
        .flatMap { dao.browseAssetsForRecordingIds(keys, it) }
        .mapTo(HashSet()) { it.recordingId }
    val indexed = canonicalNormalRows(dao, recordings, keys).associateBy { it.id }
    val labels = CatalogMetadataRecordingLabelRepository.get(app).labels.value
        .associateBy { it.recordingId }
    ids.map { requested ->
        val canonicalId = canonicalIdByRequestedId[requested]
        val unavailable = savedPlaylistUnavailableRow(requested, labels)
        if (canonicalId != null && canonicalId in available)
            indexed[canonicalId]?.copy(id = requested) ?: unavailable
        else unavailable
    }
}

internal fun canonicalAvailablePlaylistSourceKeys(context: Context): List<String> =
    activeCanonicalPlaylistProviderKeys(context, null)

/**
 * Provider configuration reports authenticated remote providers. The on-device
 * MediaStore catalog is independent of login and must remain available offline.
 * Filtering happens after union, so selecting a remote account never permits
 * silent fallback to local files.
 */
internal fun canonicalPlaylistProviderKeys(
    remoteProviders: Collection<String>,
    selectedProvider: String?,
): List<String> = canonicalBrowseProviderKeys(remoteProviders)
    .filter { selectedProvider == null || it == selectedProvider }

private fun activeCanonicalPlaylistProviderKeys(
    context: Context, selectedProvider: String?,
): List<String> {
    val accountRepository = OpenSubsonicAccountRepository(
        persistence = SharedPrefsOpenSubsonicAccountPersistence(context),
        credentials = AndroidKeystoreOpenSubsonicCredentialStore(context),
    )
    return canonicalPlaylistProviderKeys(
        OpenSubsonicLibraryProviderConfigurationReader(accountRepository)
            .configuredProviderKeys(),
        selectedProvider,
    )
}

private suspend fun canonicalNormalRows(
    dao: com.music.aria.data.catalog.CanonicalCatalogDao,
    recordings: List<RecordingEntity>,
    providerKeys: List<String>,
): List<V2DisplayRow> {
    if (recordings.isEmpty()) return emptyList()
    // Ratings must be resolved even when an asset has no cover. Artwork
    // remains a separate choice and may use a different source.
    val assetsById = if (providerKeys.isEmpty()) emptyMap() else recordings
        .map { it.id }.chunked(400)
        .flatMap { dao.browseAssetsForRecordingIds(providerKeys, it) }
        .groupBy { it.recordingId }
    val remoteRatingProvider = providerKeys
        .filter { it.startsWith("opensubsonic:") }.singleOrNull()
    return recordings.map { info ->
        val assets = assetsById[info.id].orEmpty()
        val local = assets.firstOrNull {
            it.providerKey == CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER &&
                (it.artworkUri?.startsWith("content://") == true ||
                 it.artworkUri?.startsWith("file://") == true ||
                 it.artworkUri?.startsWith("https://") == true)
        }
        val remote = assets.firstOrNull { it.providerKey.startsWith("opensubsonic:") &&
            it.providerKey in providerKeys && !it.artworkUri.isNullOrBlank() }
        V2DisplayRow(
            id = info.id, title = info.title, artist = info.artistDisplay,
            durationMs = info.durationMs,
            localArtworkUri = local?.artworkUri,
            remoteMediaAssetId = playlistRemoteRatingAssetId(assets, remoteRatingProvider),
            remoteArtworkRevision = if (local == null) remote?.artworkUri else null,
        )
    }
}
