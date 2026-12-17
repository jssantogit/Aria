package com.music.aria.data.catalog.metadata

import androidx.room.withTransaction
import com.music.aria.data.providers.ProviderCachedReadAccess
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.ArtistEntity
import com.music.aria.data.catalog.MusicBrainzArtistEnrichmentEntity
import com.music.aria.data.catalog.MusicBrainzRecordingEnrichmentEntity
import com.music.aria.data.catalog.MusicBrainzReleaseEnrichmentEntity
import com.music.aria.data.catalog.CatalogReleaseGroupEntity
import com.music.aria.data.catalog.CatalogReleaseGroupEditionEntity
import com.music.aria.data.catalog.CatalogMusicBrainzArtistGroupEntity
import com.music.aria.data.catalog.CatalogReleaseTrackSourceEntity
import com.music.aria.data.catalog.CatalogMusicBrainzTrackEntity
import com.music.aria.data.catalog.CanonicalCatalogDao
import com.music.aria.data.catalog.ExternalIdentityEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.ReleaseEntity
import com.music.aria.data.catalog.ReleaseTrackEntity
import java.util.Locale
import java.util.UUID

/**
 * Persist public MusicBrainz Recording identities independently of availability.
 * An indexed Recording has no audio unless a local or authorized remote sync
 * later attaches an actual MediaAsset to this same canonical identity.
 *
 * Search cannot infer local identity from title/artist. Only an already-claimed
 * strong MusicBrainz Recording MBID is reused.
 */
internal class MusicBrainzCatalogIndex private constructor(
    private val database: CanonicalCatalogDatabase,
    configuration: Configuration,
) {
    private val proofClient = configuration.proofClient
    private val idFactory = configuration.idFactory
    private val cacheRead = configuration.cacheRead

    private data class Configuration(
        val idFactory: () -> String,
        val proofClient: MusicBrainzClient,
        val cacheRead: ProviderCachedReadAccess = ProviderCachedReadAccess(),
    )

    /** Original constructor shape: keep positional, named, and trailing-lambda callers source-compatible. */
    constructor(
        database: CanonicalCatalogDatabase,
        idFactory: () -> String = { UUID.randomUUID().toString() },
    ) : this(database, Configuration(idFactory, MusicBrainzClient()))

    constructor(
        database: CanonicalCatalogDatabase,
        idFactory: () -> String,
        injectedProofClient: MusicBrainzClient,
    ) : this(database, Configuration(idFactory, injectedProofClient))

    constructor(database: CanonicalCatalogDatabase, proofClient: MusicBrainzClient) :
        this(database, Configuration({ UUID.randomUUID().toString() }, proofClient))

    constructor(database: CanonicalCatalogDatabase, cacheRead: ProviderCachedReadAccess) :
        this(database, Configuration(
            { UUID.randomUUID().toString() }, MusicBrainzClient(), cacheRead,
        ))

    /** Unit tests opt into editorial cache reads without weakening Android defaults. */
    constructor(
        database: CanonicalCatalogDatabase,
        idFactory: () -> String,
        cacheRead: ProviderCachedReadAccess,
    ) : this(database, Configuration(idFactory, MusicBrainzClient(), cacheRead))

    constructor(
        database: CanonicalCatalogDatabase,
        proofClient: MusicBrainzClient,
        cacheRead: ProviderCachedReadAccess,
    ) : this(database, Configuration({ UUID.randomUUID().toString() }, proofClient, cacheRead))

    constructor(
        database: CanonicalCatalogDatabase,
        proofClient: MusicBrainzClient,
        idFactory: () -> String,
        cacheRead: ProviderCachedReadAccess,
    ) : this(database, Configuration(idFactory, proofClient, cacheRead))

    /** Supports proof-client injection together with an existing trailing id factory. */
    constructor(
        database: CanonicalCatalogDatabase,
        proofClient: MusicBrainzClient,
        idFactory: () -> String,
    ) : this(database, Configuration(idFactory, proofClient))

    suspend fun persistRecordings(
        hits: List<MusicBrainzRecordingHit>,
        /** A Release Track fallback lacks independent Recording display authority. */
        acceptSourceCorrections: Boolean = true,
    ): Map<String, String> =
        database.withTransaction {
            val dao = database.catalogDao()
            val indexed = linkedMapOf<String, String>()
            for (hit in hits) {
                val mbid = hit.musicBrainzId.trim().lowercase(Locale.ROOT)
                if (!MBID.matches(mbid) || mbid in indexed) continue
                val title = hit.title.trim().takeIf(String::isNotEmpty) ?: continue
                val existing = dao.entityIdForExternalIdentity("musicbrainz", "recording", mbid)
                val recordingId = if (existing != null) {
                    // A stale alias is an integrity problem; do not transfer it.
                    if (dao.recordingById(existing) == null) continue
                    existing
                } else {
                    val created = idFactory()
                    dao.upsertRecording(
                        RecordingEntity(
                            id = created,
                            title = title,
                            artistDisplay = hit.artistDisplay?.trim()?.takeIf(String::isNotEmpty)
                                ?: "Unknown Artist",
                            durationMs = hit.durationMs?.takeIf { it >= 0 },
                        ),
                    )
                    val claim = dao.claimExternalIdentityExclusivelyForEntity(
                        ExternalIdentityEntity(
                            provider = "musicbrainz", entityType = "recording",
                            externalId = mbid, entityId = created,
                        ),
                    )
                    check(claim.inserted && claim.candidateOwnerEntityId == created) {
                        "MusicBrainz Recording identity claim conflict"
                    }
                    created
                }
                val previousEvidence = dao.musicBrainzRecordingEnrichment(recordingId)
                check(previousEvidence == null || previousEvidence.mbid.equals(mbid, true)) {
                    "MusicBrainz Recording enrichment conflicts with canonical MBID"
                }
                // Only exact Recording-MBID evidence may correct the provider
                // display fields. A Release Track's title, duration or credit
                // is an edition-specific fallback, never a correction to a
                // previously verified Recording. The local canonical fields
                // (and playback MediaAssets) remain completely untouched.
                val incomingArtist = hit.artistDisplay?.trim()?.takeIf(String::isNotEmpty)
                val incomingDuration = hit.durationMs?.takeIf { it >= 0L }
                dao.upsertMusicBrainzRecordingEnrichment(
                    MusicBrainzRecordingEnrichmentEntity(
                        recordingId = recordingId, mbid = mbid,
                        title = if (acceptSourceCorrections) title
                            else previousEvidence?.title ?: title,
                        durationMs = if (acceptSourceCorrections)
                            incomingDuration ?: previousEvidence?.durationMs
                            else previousEvidence?.durationMs ?: incomingDuration,
                        artistDisplay = if (acceptSourceCorrections)
                            incomingArtist ?: previousEvidence?.artistDisplay
                            else previousEvidence?.artistDisplay ?: incomingArtist,
                        fetchedAtEpochMs = System.currentTimeMillis(),
                        // Search may omit both fields. Never turn missing
                        // evidence into a negative audio/video classification.
                        hasOfficialAudioRelease = hit.hasOfficialAudioRelease
                            ?: previousEvidence?.hasOfficialAudioRelease,
                        isVideo = hit.isVideo ?: previousEvidence?.isVideo,
                    ),
                )
                indexed[mbid] = recordingId
            }
            indexed
        }



    /** Persist independent Artist identities without merging namesakes. */
    suspend fun persistArtists(hits: List<MusicBrainzArtistHit>): Map<String, String> =
        database.withTransaction {
            val dao = database.catalogDao()
            val indexed = linkedMapOf<String, String>()
            hits.forEach { hit ->
                val mbid = hit.musicBrainzId.trim().lowercase(Locale.ROOT)
                if (!MBID.matches(mbid) || hit.name.isBlank() || mbid in indexed) return@forEach
                val existing = dao.entityIdForExternalIdentity("musicbrainz", "artist", mbid)
                val artistId = if (existing != null) {
                    if (dao.artistById(existing) == null) return@forEach // Orphaned claim: fail closed.
                    existing
                } else {
                    val created = idFactory()
                    dao.upsertArtist(ArtistEntity(created, hit.name.trim()))
                    claim(dao, "artist", mbid, created)
                    created
                }
                // Name is not a strong identity: preserve disambiguation in the
                // existing source-specific cache, including offline namesakes.
                // A subsequent sparse response never erases richer evidence.
                val previous = dao.musicBrainzArtistEnrichment(artistId)
                dao.upsertMusicBrainzArtistEnrichment(MusicBrainzArtistEnrichmentEntity(
                    artistId = artistId,
                    mbid = mbid,
                    // This row is MusicBrainz-owned, not the user's ArtistEntity.
                    // A corrected official name for the same MBID supersedes the old one.
                    name = hit.name.trim(),
                    sortName = previous?.sortName,
                    disambiguation = hit.disambiguation?.trim()?.takeIf(String::isNotEmpty)
                        ?: previous?.disambiguation,
                    country = hit.country?.trim()?.takeIf(String::isNotEmpty)
                        ?: previous?.country,
                    area = previous?.area,
                    fetchedAtEpochMs = System.currentTimeMillis(),
                ))
                indexed[mbid] = artistId
            }
            indexed
        }

    /** ReleaseGroup is conceptual; it is not a particular country edition. */
    suspend fun persistReleaseGroups(hits: List<MusicBrainzReleaseGroupHit>): Map<String, String> =
        database.withTransaction {
            val dao = database.catalogDao()
            val indexed = linkedMapOf<String, String>()
            hits.forEach { hit ->
                val mbid = hit.musicBrainzId.trim().lowercase(Locale.ROOT)
                if (!MBID.matches(mbid) || hit.title.isBlank() || mbid in indexed) return@forEach
                val existing = dao.entityIdForExternalIdentity("musicbrainz", "release-group", mbid)
                if (existing != null) {
                    val previous = dao.catalogReleaseGroup(existing)
                    if (previous != null) {
                        // Sparse MusicBrainz responses must not erase stronger,
                        // previously confirmed editorial classification.
                        val merged = previous.copy(
                            // ReleaseGroups are created and claimed only by their
                            // exact MusicBrainz MBID, never matched by display
                            // text. Source corrections may update their label;
                            // sparse optional values must not erase metadata.
                            title = hit.title.trim(),
                            artistDisplay = hit.artistDisplay?.trim()
                                ?.takeIf(String::isNotEmpty) ?: previous.artistDisplay,
                            primaryType = hit.primaryType?.takeIf(String::isNotBlank)
                                ?: previous.primaryType,
                            firstReleaseDate = hit.firstReleaseDate?.takeIf(String::isNotBlank)
                                ?: previous.firstReleaseDate,
                            // Null means omitted by this response; empty
                            // string means an explicit [] and clears stale
                            // Compilation/Live/Remix tags for this exact MBID.
                            secondaryTypes = hit.secondaryTypes ?: previous.secondaryTypes,
                        )
                        if (merged != previous) dao.upsertCatalogReleaseGroup(merged)
                        indexed[mbid] = existing
                    }
                } else {
                    val created = idFactory()
                    dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity(
                        created, hit.title.trim(), hit.artistDisplay,
                        hit.primaryType, hit.firstReleaseDate, hit.secondaryTypes,
                    ))
                    claim(dao, "release-group", mbid, created)
                    indexed[mbid] = created
                }
            }
            indexed
        }

    /**
     * Associate groups with one verified artist MBID. This stores positive
     * evidence only: a partial browse, timeout or empty response never prunes.
     */
    suspend fun persistArtistGroups(artistMbid: String, hits: List<MusicBrainzReleaseGroupHit>) {
        val normalized = artistMbid.trim().lowercase(Locale.ROOT)
        if (!MBID.matches(normalized)) return
        database.withTransaction {
            val dao = database.catalogDao()
            val artistId = dao.entityIdForExternalIdentity("musicbrainz", "artist", normalized)
                ?: return@withTransaction
            check(dao.artistById(artistId) != null) { "Orphaned MusicBrainz artist claim" }
            persistReleaseGroups(hits).values.forEach { groupId ->
                dao.upsertMusicBrainzArtistGroup(CatalogMusicBrainzArtistGroupEntity(
                    artistId, groupId, publicationEvidence = "website-default-v1",
                ))
            }
        }
    }

    /**
     * Reconcile ONLY the artist-MBID's published website-default-v1 links.
     * A full, contiguous source browse with a positive stable total and an
     * exact unique MBID for every raw row is required before *any* pruning.
     * ReleaseGroups, local albums, Track/Recording IDs, media assets and
     * other artists' associations are not touched.
     */
    suspend fun reconcileVerifiedArtistGroups(
        artistMbid: String,
        snapshot: MusicBrainzArtistDiscographyPager.Outcome,
    ): Boolean {
        if (!snapshot.complete || !snapshot.reconciliationEligible ||
            snapshot.nextOffset != null || snapshot.sourceTotal !in 1..900 ||
            snapshot.items.size != snapshot.sourceTotal
        ) return false
        val normalized = artistMbid.trim().lowercase(Locale.ROOT)
        if (!MBID.matches(normalized)) return false
        val ids = snapshot.items.map { it.musicBrainzId.trim().lowercase(Locale.ROOT) }
        if (ids.distinct().size != ids.size ||
            ids.any { !MBID.matches(it) } ||
            snapshot.items.any { it.title.isBlank() }
        ) return false
        return database.withTransaction {
            val dao = database.catalogDao()
            val artistId = dao.entityIdForExternalIdentity("musicbrainz", "artist", normalized)
                ?: return@withTransaction false
            if (dao.artistById(artistId) == null) return@withTransaction false
            val resolved = persistReleaseGroups(snapshot.items)
            if (resolved.size != ids.size || ids.any { it !in resolved })
                return@withTransaction false
            val localIds = ids.map { resolved.getValue(it) }
            localIds.forEach { groupId ->
                dao.upsertMusicBrainzArtistGroup(CatalogMusicBrainzArtistGroupEntity(
                    artistId, groupId, publicationEvidence = "website-default-v1",
                ))
            }
            dao.pruneObsoleteMusicBrainzArtistGroups(artistId, localIds)
            true
        }
    }

    suspend fun cachedArtistGroups(artistMbid: String): List<MusicBrainzReleaseGroupHit> =
        cacheRead.read(
            ProviderCapability.EDITORIAL_DISCOGRAPHY,
            BuiltInProviderKeys.MUSICBRAINZ,
            emptyList<MusicBrainzReleaseGroupHit>(),
        ) {
            database.withTransaction {
            val normalized = artistMbid.trim().lowercase(Locale.ROOT).takeIf(MBID::matches)
                ?: return@withTransaction emptyList()
            val dao = database.catalogDao()
            val artistId = dao.entityIdForExternalIdentity("musicbrainz", "artist", normalized)
                ?: return@withTransaction emptyList()
            // Group identity and shelf titles remain one Room snapshot.
            // Do not publish art from the raw SQL JOIN: it does not apply the
            // positive TTL or the CAA HTTPS allowlist. Read Front-v5 rows in
            // one additional indexed query and apply the exact same validator
            // used by CoverArtArchive before any artwork reaches Compose.
            val rows = dao.verifiedArtistDiscographyRows(artistId)
            if (rows.isEmpty()) return@withTransaction rows
            // MusicBrainz editorial permission does not grant CAA artwork
            // permission. Preserve the group rows and persisted Front-v5
            // evidence, but independently authorize the artwork projection.
            val verified = cacheRead.read(
                ProviderCapability.RELEASE_ARTWORK,
                BuiltInProviderKeys.COVER_ART_ARCHIVE,
                emptyMap<String, String>(),
            ) {
                val now = System.currentTimeMillis()
                val eligibleIds = rows.map { it.musicBrainzId }.toSet()
                dao.verifiedGroupFronts(eligibleIds.toList())
                    .mapNotNull { record ->
                        if (record.mbid !in eligibleIds) return@mapNotNull null
                        val url = eligibleVerifiedGroupFrontUrl(
                            MusicBrainzCoverArtCacheEntry(
                                "verified-artist-group", record.mbid, record.artworkUri,
                                record.fetchedAtEpochMs, record.thumbnailUri,
                            ),
                            now,
                        ) ?: return@mapNotNull null
                        record.mbid to url
                    }.toMap()
            }
            rows.map { it.copy(artworkUri = verified[it.musicBrainzId]) }
            }
        }

    /** Edition search evidence uses the existing source-specific v3 cache. */
    suspend fun persistReleases(hits: List<MusicBrainzReleaseHit>): Map<String, String> =
        database.withTransaction {
            val dao = database.catalogDao()
            val indexed = linkedMapOf<String, String>()
            for (hit in hits) {
                val mbid = hit.musicBrainzId.trim().lowercase(Locale.ROOT)
                if (!MBID.matches(mbid) || hit.title.isBlank() || mbid in indexed) continue
                val existing = dao.entityIdForExternalIdentity("musicbrainz", "release", mbid)
                val releaseId = if (existing != null) {
                    check(dao.releaseById(existing) != null) { "Orphaned release claim" }
                    existing
                } else {
                    val created = idFactory()
                    dao.upsertRelease(ReleaseEntity(created, hit.title.trim(), hit.artistDisplay, null))
                    claim(dao, "release", mbid, created)
                    created
                }
                val previous = dao.musicBrainzReleaseEnrichment(releaseId)
                dao.upsertMusicBrainzReleaseEnrichment(MusicBrainzReleaseEnrichmentEntity(
                    releaseId = releaseId, mbid = mbid,
                    title = hit.title.trim(),
                    artistDisplay = hit.artistDisplay?.takeIf(String::isNotBlank) ?: previous?.artistDisplay,
                    releaseDate = hit.releaseDate?.takeIf(String::isNotBlank) ?: previous?.releaseDate,
                    country = hit.country?.takeIf(String::isNotBlank) ?: previous?.country,
                    status = hit.status?.trim()?.takeIf(String::isNotEmpty)
                        ?: previous?.status,
                    fetchedAtEpochMs = System.currentTimeMillis(),
                    // Sparse subsequent browse results never clear proof.
                    isVideoOnlyMedia = hit.isVideoOnlyMedia ?: previous?.isVideoOnlyMedia,
                    isVideoOnlyContent = hit.isVideoOnlyContent ?: previous?.isVideoOnlyContent,
                ))
                indexed[mbid] = releaseId
            }
            indexed
        }

    /** A browse response owns positive associations, never an exhaustive prune. */
    suspend fun persistGroupEditions(groupMbid: String, hits: List<MusicBrainzReleaseHit>) {
        val normalized = groupMbid.trim().lowercase(Locale.ROOT)
        if (!MBID.matches(normalized)) return
        database.withTransaction {
            val dao = database.catalogDao()
            val groupId = dao.entityIdForExternalIdentity("musicbrainz", "release-group", normalized)
                ?: return@withTransaction
            check(dao.catalogReleaseGroup(groupId) != null) { "Orphaned release-group claim" }
            // A scoped browse proves this relationship; an explicit
            // contradictory Group MBID does not. Reject those claims before
            // inserting a group edge. Legacy partial hits without a nested
            // group remain usable only from this exact-group caller.
            val linkedHits = hits.filter { hit ->
                hit.releaseGroupMbid == null ||
                    hit.releaseGroupMbid.trim().equals(normalized, ignoreCase = true)
            }
            persistReleases(linkedHits).values.forEach { releaseId ->
                dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity(groupId, releaseId))
            }
        }
    }

    suspend fun cachedGroupReleases(groupMbid: String): List<MusicBrainzReleaseHit> =
        cacheRead.read(
            ProviderCapability.EDITORIAL_DISCOGRAPHY,
            BuiltInProviderKeys.MUSICBRAINZ,
            emptyList<MusicBrainzReleaseHit>(),
        ) {
            database.withTransaction {
            val dao = database.catalogDao()
            val normalized = groupMbid.trim().lowercase(Locale.ROOT).takeIf(MBID::matches)
                ?: return@withTransaction emptyList()
            val groupId = dao.entityIdForExternalIdentity("musicbrainz", "release-group", normalized)
                ?: return@withTransaction emptyList()
            // One snapshot read for every cached group edition. The previous
            // per-edition loop performed three Room calls per Release; large
            // TWICE discographies repeatedly paid that overhead on refresh.
            dao.cachedGroupEditionRows(groupId).map { edition ->
                MusicBrainzReleaseHit(
                    edition.musicBrainzId, edition.title,
                    edition.country, edition.releaseDate,
                    edition.artistDisplay, status = edition.status,
                    // This Room relation is an exact cached Group -> Release
                    // edge, even if the source Edition omitted nested Group.
                    releaseGroupMbid = normalized,
                    isVideoOnlyMedia = edition.isVideoOnlyMedia,
                    isVideoOnlyContent = edition.isVideoOnlyContent,
                )
            }
            }
        }

    /** A release seen in search alone does not prove a downloaded tracklist. */
    suspend fun cachedRelease(mbid: String): MusicBrainzCatalogReleaseDetail? =
        cacheRead.read<MusicBrainzCatalogReleaseDetail?>(
            ProviderCapability.EDITORIAL_DISCOGRAPHY,
            BuiltInProviderKeys.MUSICBRAINZ,
            null,
        ) {
            database.withTransaction {
        val dao = database.catalogDao()
        val normalized = mbid.trim().lowercase(Locale.ROOT).takeIf(MBID::matches)
            ?: return@withTransaction null
        val releaseId = dao.entityIdForExternalIdentity("musicbrainz", "release", normalized)
            ?: return@withTransaction null
        val release = dao.releaseById(releaseId) ?: return@withTransaction null
        val tracks = dao.cachedMusicBrainzTracks(releaseId)
        if (tracks.isEmpty()) return@withTransaction null
        // Reject divergent identities instead of displaying an arbitrary recording.
        if (tracks.map { it.trackMbid }.distinct().size != tracks.size) return@withTransaction null
        val info = dao.musicBrainzReleaseEnrichment(releaseId)
        MusicBrainzCatalogReleaseDetail(normalized,
            dao.musicBrainzGroupMbidsForRelease(releaseId).singleOrNull(),
            info?.title?.takeIf(String::isNotBlank) ?: release.title,
            info?.artistDisplay?.takeIf(String::isNotBlank) ?: release.artistDisplay,
            info?.country, info?.releaseDate,
            tracks, isVideoOnlyContent = info?.isVideoOnlyContent, status = info?.status)
            }
        }

    /**
     * Canonical ReleaseGroup/Release/Track graph is independent of audio
     * availability and YouTube. MBIDs must never become provider sourceKeys.
     * Edition-specific track MBIDs are not recording MBIDs.
     */
    suspend fun persistReleaseDetail(detail: MusicBrainzCatalogReleaseDetail): String? {
        val releaseMbid = detail.musicBrainzId.trim().lowercase(Locale.ROOT)
        if (!MBID.matches(releaseMbid) || detail.title.isBlank()) return null
        val groupMbid = detail.groupMbid?.trim()?.lowercase(Locale.ROOT)?.takeIf(MBID::matches)
        // Snapshot the entire release sidecar before any network request.
        val snapshot = database.withTransaction {
            val dao = database.catalogDao()
            val releaseId = dao.entityIdForExternalIdentity("musicbrainz", "release", releaseMbid)
            releaseId?.let { id ->
                val previousTracks = dao.catalogMusicBrainzTracks(id)
                val byTrack = previousTracks.associateBy { it.trackMbid }
                // Changing a Track's Recording changes catalog membership even
                // when the Track MBID itself is unchanged. That is destructive
                // and requires the same independent XML proof as removing Tracks.
                var recordingReassigned = false
                for (incoming in detail.tracks) {
                    val old = byTrack[incoming.trackMbid.trim().lowercase(Locale.ROOT)]
                        ?: continue
                    val nextRecordingId = dao.entityIdForExternalIdentity(
                        "musicbrainz", "recording", incoming.recordingMbid.trim().lowercase(Locale.ROOT),
                    )
                    if (old.recordingId != nextRecordingId) {
                        recordingReassigned = true
                        break
                    }
                }
                Triple(id, previousTracks, recordingReassigned)
            }
        }
        val incomingIds = detail.tracks.map { it.trackMbid.trim().lowercase(Locale.ROOT) }.toSet()
        val obsolete = snapshot?.second.orEmpty().map { it.trackMbid }.filterNot(incomingIds::contains)
        val previousRecordingIds = snapshot?.second.orEmpty().map { it.recordingId }.distinct()
        val requiresXmlProof = obsolete.isNotEmpty() || snapshot?.third == true
        val verifiedReconciliation = if (requiresXmlProof && detail.tracks.isNotEmpty() &&
            detail.completeness.countsExplicitAndExact &&
            detail.completeness.offsetsValid && detail.completeness.positionsExplicitUnique
        ) {
            val xml = try {
                proofClient.getLimited(
                    "release/$releaseMbid",
                    mapOf("inc" to "recordings", "fmt" to "xml"),
                    maxResponseBytes = MUSICBRAINZ_BOUNDED_RESPONSE_MAX_BYTES,
                    capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            xml != null && MusicBrainzReleaseXmlProof.proves(xml, releaseMbid, detail)
        } else false
        return database.withTransaction {
            val dao = database.catalogDao()
            val currentReleaseId = dao.entityIdForExternalIdentity("musicbrainz", "release", releaseMbid)
            if (snapshot?.first != currentReleaseId) return@withTransaction null
            if (snapshot != null && dao.catalogMusicBrainzTracks(snapshot.first) != snapshot.second)
                return@withTransaction null
            if (requiresXmlProof && !verifiedReconciliation) return@withTransaction null
            // Nested Room withTransaction joins the active coroutine transaction;
            // thus identities and sidecars commit or roll back together.
            val recordingIds = persistRecordings(detail.tracks.map { track ->
                MusicBrainzRecordingHit(
                    musicBrainzId = track.recordingMbid,
                    title = track.recordingTitle?.takeIf(String::isNotBlank) ?: track.title,
                    artistDisplay = track.recordingArtistDisplay ?: detail.artistDisplay,
                    durationMs = track.recordingDurationMs ?: track.durationMs,
                )
            }, acceptSourceCorrections = false)
            val groupId = groupMbid?.let { mbid ->
                val existing = dao.entityIdForExternalIdentity("musicbrainz", "release-group", mbid)
                if (existing != null) {
                    check(dao.catalogReleaseGroup(existing) != null) { "Orphaned release-group claim" }
                    existing
                } else {
                    val created = idFactory()
                    dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity(
                        id = created,
                        title = detail.title,
                        artistDisplay = detail.artistDisplay,
                        primaryType = null,
                        firstReleaseDate = detail.releaseDate,
                    ))
                    claim(dao, "release-group", mbid, created)
                    created
                }
            }
            val existingRelease = dao.entityIdForExternalIdentity(
                "musicbrainz", "release", releaseMbid,
            )
            val releaseId = if (existingRelease != null) {
                check(dao.releaseById(existingRelease) != null) { "Orphaned release claim" }
                existingRelease
            } else {
                val created = idFactory()
                dao.upsertRelease(ReleaseEntity(
                    id = created,
                    title = detail.title,
                    artistDisplay = detail.artistDisplay,
                    artworkUri = null,
                ))
                claim(dao, "release", releaseMbid, created)
                created
            }
            if (verifiedReconciliation && obsolete.isNotEmpty()) {
                obsolete.chunked(500).forEach { chunk ->
                    dao.deleteObsoleteCatalogMusicBrainzTracks(releaseId, chunk)
                }
            }
            // Preserve the source's exact release status. Direct graph
            // lookup may be the first observation, without a search result
            // that has already supplied Official/Bootleg/etc.
            persistReleases(listOf(MusicBrainzReleaseHit(releaseMbid, detail.title,
                detail.country, detail.releaseDate, detail.artistDisplay,
                status = detail.status)))
            if (detail.isVideoOnlyContent != null) {
                // Exact edition video evidence, not a canonical media claim.
                val previous = dao.musicBrainzReleaseEnrichment(releaseId)
                if (previous != null) {
                    dao.upsertMusicBrainzReleaseEnrichment(previous.copy(
                        isVideoOnlyContent = detail.isVideoOnlyContent,
                        fetchedAtEpochMs = System.currentTimeMillis(),
                    ))
                }
            }
            if (groupId != null) {
                dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity(
                    releaseGroupId = groupId, releaseId = releaseId,
                ))
            }
            val uniqueRecordings = mutableSetOf<String>()
            detail.tracks.forEach { track ->
                val trackMbid = track.trackMbid.trim().lowercase(Locale.ROOT)
                val recordingId = recordingIds[track.recordingMbid.lowercase(Locale.ROOT)]
                if (!MBID.matches(trackMbid) || recordingId == null ||
                    track.mediumNumber < 0 || track.trackNumber < 0) return@forEach
                // An edition-specific Track title may differ from its nested
                // Recording. Cache source-specific Recording facts without
                // mutating the user's canonical local/Navidrome metadata.
                val recordingMbid = track.recordingMbid.trim().lowercase(Locale.ROOT)
                val previousEvidence = dao.musicBrainzRecordingEnrichment(recordingId)
                check(previousEvidence == null || previousEvidence.mbid.equals(recordingMbid, true)) {
                    "Recording enrichment MBID conflicts with the claimed Recording identity"
                }
                val recordingTitle = track.recordingTitle?.trim()?.takeIf(String::isNotEmpty)
                val recordingCredit = track.recordingArtistDisplay?.trim()?.takeIf(String::isNotEmpty)
                if (recordingTitle != null || track.recordingDurationMs != null ||
                    recordingCredit != null
                ) {
                    dao.upsertMusicBrainzRecordingEnrichment(MusicBrainzRecordingEnrichmentEntity(
                        recordingId = recordingId, mbid = recordingMbid,
                        title = recordingTitle ?: previousEvidence?.title,
                        durationMs = track.recordingDurationMs ?: previousEvidence?.durationMs,
                        artistDisplay = recordingCredit ?: previousEvidence?.artistDisplay,
                        fetchedAtEpochMs = System.currentTimeMillis(),
                        hasOfficialAudioRelease = previousEvidence?.hasOfficialAudioRelease,
                        isVideo = previousEvidence?.isVideo,
                    ))
                }
                val existingTrack = dao.catalogMusicBrainzTrack(trackMbid)
                check(existingTrack == null ||
                    existingTrack.releaseId == releaseId) {
                    "MusicBrainz Track MBID conflicts with a different edition"
                }
                dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                    trackMbid, releaseId, recordingId, track.mediumNumber,
                    track.trackNumber, track.title, track.durationMs,
                    track.artistDisplay, track.recordingArtistDisplay,
                ))
                // Legacy album browse assumes only one edge per (Release,Recording).
                // A recording may appear twice on different media; its track
                // positions remain intact in the distinct MB Track sidecar.
                if (uniqueRecordings.add(recordingId)) {
                    dao.insertReleaseTrackIfAbsent(ReleaseTrackEntity(
                        releaseId, recordingId, track.trackNumber,
                    ))
                }
                dao.upsertCatalogReleaseTrackSource(CatalogReleaseTrackSourceEntity(
                    releaseId, recordingId, "musicbrainz",
                ))
            }
            // Reconcile only after ALL incoming Track sidecars were applied.
            // The same Recording can occur on multiple Tracks, and a Track
            // can be corrected to another Recording in the same edition.
            // Operations remain inside the same Room transaction.
            previousRecordingIds.chunked(400).forEach { chunk ->
                dao.deleteObsoleteMusicBrainzOnlyReleaseTracks(releaseId, chunk)
                dao.deleteObsoleteMusicBrainzReleaseTrackSources(releaseId, chunk)
                if (detail.completeness.countsExplicitAndExact &&
                    detail.completeness.offsetsValid &&
                    detail.completeness.positionsExplicitUnique
                ) {
                    dao.refreshMusicBrainzOnlyLegacyTrackPositions(releaseId, chunk)
                }
            }
            releaseId
        }
    }

    private suspend fun claim(
        dao: CanonicalCatalogDao, type: String, mbid: String, localId: String,
    ) {
        val result = dao.claimExternalIdentityExclusivelyForEntity(
            ExternalIdentityEntity("musicbrainz", type, mbid, localId),
        )
        check(result.inserted && result.candidateOwnerEntityId == localId) {
            "MusicBrainz $type claim conflict"
        }
    }

    private companion object {
        val MBID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
