package com.music.aria.data.catalog

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(tableName = "catalog_recording")
data class RecordingEntity(
    @androidx.room.PrimaryKey
    val id: String,
    val title: String,
    val artistDisplay: String,
    val durationMs: Long?,
)

@Entity(tableName = "catalog_release")
data class ReleaseEntity(
    @androidx.room.PrimaryKey
    val id: String,
    val title: String,
    val artistDisplay: String?,
    val artworkUri: String?,
)

/** Canonical local artist identity. Provider/native IDs live in ExternalIdentity. */
@Entity(tableName = "catalog_artist")
data class ArtistEntity(
    @androidx.room.PrimaryKey
    val id: String,
    val name: String,
)

@Entity(
    tableName = "catalog_release_track",
    primaryKeys = ["releaseId", "recordingId"],
    foreignKeys = [
        ForeignKey(
            entity = ReleaseEntity::class,
            parentColumns = ["id"],
            childColumns = ["releaseId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recordingId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("recordingId")],
)
data class ReleaseTrackEntity(
    val releaseId: String,
    val recordingId: String,
    val trackNumber: Int?,
)

@Entity(
    tableName = "catalog_recording_artist_credit",
    primaryKeys = ["recordingId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recordingId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ArtistEntity::class,
            parentColumns = ["id"],
            childColumns = ["artistId"],
            onDelete = ForeignKey.NO_ACTION,
        ),
    ],
    indices = [Index("artistId")],
)
data class RecordingArtistCreditEntity(
    val recordingId: String,
    val position: Int,
    val artistId: String,
)

@Entity(
    tableName = "catalog_release_artist_credit",
    primaryKeys = ["releaseId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = ReleaseEntity::class,
            parentColumns = ["id"],
            childColumns = ["releaseId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ArtistEntity::class,
            parentColumns = ["id"],
            childColumns = ["artistId"],
            onDelete = ForeignKey.NO_ACTION,
        ),
    ],
    indices = [Index("artistId")],
)
data class ReleaseArtistCreditEntity(
    val releaseId: String,
    val position: Int,
    val artistId: String,
)

@Entity(
    tableName = "catalog_media_asset",
    foreignKeys = [
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recordingId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("recordingId"),
        Index(value = ["provider", "sourceKey"], unique = true),
    ],
)
data class MediaAssetEntity(
    @androidx.room.PrimaryKey
    val id: String,
    val recordingId: String,
    val provider: String,
    val sourceKey: String,
    val uri: String,
    val path: String?,
    val dateAddedSeconds: Long?,
    val dateModifiedSeconds: Long?,
    val artworkUri: String?,
    /** Origin-tagged MediaStore values; null for unproven or remote data. */
    val localGenre: String? = null,
    val localBitrateBps: Long? = null,
    /** Provider/MediaStore advertised file format, not a claim about actual playback. */
    val audioContentType: String? = null,
    val audioSuffix: String? = null,
    val audioBitrateBps: Long? = null,
    val audioBitDepth: Int? = null,
    val audioSamplingRateHz: Int? = null,
)

/**
 * Provider-owned OpenSubsonic tags, never Recording-wide truth. NULL means the
 * server did not advertise this field; "[]" means explicitly supported but empty.
 * Cascade removal prevents deleted account assets leaving stale tag evidence.
 */
@Entity(
    tableName = "catalog_media_asset_tags",
    foreignKeys = [ForeignKey(
        entity = MediaAssetEntity::class,
        parentColumns = ["id"],
        childColumns = ["mediaAssetId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class MediaAssetTagsEntity(
    @androidx.room.PrimaryKey val mediaAssetId: String,
    val genresJson: String?,
    val moodsJson: String?,
    /** JSON array of validated BPMs; NULL = unsupported, [] = known absent. */
    val bpmsJson: String? = null,
    val stylesJson: String? = null,
    /** Composer names are source-scoped, never Recording-level truth. */
    val composersJson: String? = null,
    /** Fingerprint from last MediaStore scan; no raw path or source ID embedded. */
    val localSourceFingerprint: String? = null,
    /** Versioned fingerprint of the completed bounded local header probe. */
    val localParsedFingerprint: String? = null,
)

/**
 * Provider/native identifiers are aliases of our entities, never their primary
 * keys. `entityId` is intentionally polymorphic in v1, so it cannot carry a
 * Room foreign key until identity tables are split by canonical entity type.
 */
@Entity(
    tableName = "catalog_external_identity",
    primaryKeys = ["provider", "entityType", "externalId"],
    indices = [Index("entityId")],
)
data class ExternalIdentityEntity(
    val provider: String,
    val entityType: String,
    val externalId: String,
    val entityId: String,
)


/** Source-owned public metadata only. No MediaAsset or canonical identity claim. */
@Entity(tableName = "catalog_ams_landing_cache", primaryKeys = ["storefront", "tag"])
internal data class AppleMusicWebLandingCacheEntity(
    val storefront: String,
    val tag: String,
    val schemaVersion: Int,
    val fetchedAtMs: Long,
    val expiresAtMs: Long,
    val payload: String,
)

/** Asset-scoped, versioned local observations. Never an ExternalIdentity claim. */
@Entity(
    tableName = "catalog_local_recording_identity_evidence",
    primaryKeys = ["mediaAssetId", "kind", "externalId"],
    foreignKeys = [ForeignKey(
        entity = MediaAssetEntity::class,
        parentColumns = ["id"],
        childColumns = ["mediaAssetId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["kind", "externalId"])],
)
internal data class LocalRecordingIdentityEvidenceEntity(
    val mediaAssetId: String,
    val kind: String,
    val externalId: String,
    val sourceFingerprint: String,
)
