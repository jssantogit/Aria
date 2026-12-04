package com.music.aria.data.catalog

import android.content.Context
import com.music.aria.data.catalog.provider.opensubsonic.AndroidKeystoreOpenSubsonicCredentialStore
import com.music.aria.data.catalog.provider.opensubsonic.OpenSubsonicAccountRepository
import com.music.aria.data.catalog.provider.opensubsonic.SharedPrefsOpenSubsonicAccountPersistence
import com.music.aria.data.catalog.provider.opensubsonic.openSubsonicProviderKey
import com.music.aria.data.catalog.provider.opensubsonic.openSubsonicCatalogProviderKey
import com.music.aria.data.catalog.provider.opensubsonic.openSubsonicCapabilityKey
import com.music.aria.data.catalog.provider.opensubsonic.OpenSubsonicCapabilityAdmission
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.serialization.json.Json

/**
 * Provider-neutral Catalog -> Recommendation seam for Library Mode.
 *
 * Only canonical Recording identity crosses this boundary. MediaAsset/provider
 * details remain Catalog implementation details used solely to decide current
 * availability.
 */
internal enum class CanonicalLibrarySourceKind { LOCAL, OPENSUBSONIC }

/**
 * Provider-scoped, canonical-only source projection. Never exposes provider ID,
 * secret, URI, native sourceKey or media asset ID to Listening or the UI.
 */
internal data class CanonicalAvailableRecordingSources(
    val recordingId: String,
    val kinds: Set<CanonicalLibrarySourceKind>,
    /** False when any currently eligible copy uses an unclassified provider. */
    val kindsComplete: Boolean = true,
)

/** Safe provider-aggregated metadata: canonical ID and tag values only. */
internal data class CanonicalAvailableRecordingTags(
    val recordingId: String,
    val genres: List<String> = emptyList(),
    val genreEvidenceUnknown: Boolean = true,
    val moods: List<String> = emptyList(),
    val moodEvidenceUnknown: Boolean = true,
    val styles: List<String> = emptyList(),
    val styleEvidenceUnknown: Boolean = true,
    val bpms: List<Double> = emptyList(),
    val bpmEvidenceUnknown: Boolean = true,
    val composers: List<String> = emptyList(),
    val composerEvidenceUnknown: Boolean = true,
    val filePaths: List<String> = emptyList(),
    val filePathEvidenceUnknown: Boolean = true,
    val folderPaths: List<String> = emptyList(),
    val folderPathEvidenceUnknown: Boolean = true,
)

/** Request-local metadata scope; callers must discard derived evidence if invalidated.
 * Provider/account identifiers never cross the Catalog boundary.
 */
internal interface CanonicalTagReadScope {
    fun isCurrent(): Boolean
    suspend fun read(recordingIds: List<String>): List<CanonicalAvailableRecordingTags>
}

internal fun interface CanonicalLibraryAvailabilityReader {
    suspend fun availableRecordingIds(): List<String>

    /** Legacy injected readers cannot certify a multi-batch scope. */
    fun openTagReadScope(): CanonicalTagReadScope? = null

    /** Optional conservative projection; legacy readers cannot certify copy agreement. */
    fun openConservativeTagReadScope(): CanonicalTagReadScope? = null

    /** Old readers cannot prove remote tags, so their default stays unknown. */
    suspend fun availableRecordingTags(
        recordingIds: List<String>,
    ): List<CanonicalAvailableRecordingTags> = emptyList()

    /**
     * Old injected readers do not have reliable source provenance. The default
     * is UNKNOWN rather than fabricating a local/remote claim.
     */
    suspend fun availableRecordingSources(): List<CanonicalAvailableRecordingSources> =
        emptyList()
}

/** Catalog-internal read projection used by the availability repository. */
internal fun interface CanonicalLibraryAvailabilityStore {
    suspend fun recordingIdsForProviders(providerKeys: List<String>): List<String>

    /** Current provider assets only; tag presence never leaves Catalog as an ID. */
    suspend fun tagsForProvider(
        providerKey: String, recordingIds: List<String>,
    ): List<CanonicalScopedTagRow> = emptyList()
}

/** Catalog-internal configuration view. This is not exposed to Recommendation. */
internal fun interface CanonicalLibraryProviderConfigurationReader {
    fun configuredProviderKeys(): Set<String>
}

/**
 * Current configured sources for Library Mode.
 *
 * Local MediaStore is usable while its reconciled MediaAsset exists. An
 * OpenSubsonic source is usable when the saved account can produce a config,
 * which requires both account metadata and a readable credential. Persisted
 * health status is deliberately ignored: transient server/network failure is
 * not a reason to erase Library eligibility.
 */
internal class OpenSubsonicLibraryProviderConfigurationReader(
    private val accountRepository: OpenSubsonicAccountRepository,
    private val gateProvider: () -> ProviderPolicyGate? = ProviderRuntime::gateOrNull,
) : CanonicalLibraryProviderConfigurationReader {
    override fun configuredProviderKeys(): Set<String> = buildSet {
        // MediaStore is wholly independent of remote login and editorial gates.
        add(CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER)
        val account = accountRepository.current() ?: return@buildSet
        val admission = OpenSubsonicCapabilityAdmission.open(
            ProviderCapability.PERSONAL_LIBRARY, account.accountId, gateProvider,
        ) ?: return@buildSet
        val config = accountRepository.savedConfig() ?: return@buildSet
        if (config.accountId == account.accountId && admission.isCurrent()) {
            add(openSubsonicProviderKey(config))
        }
    }
}

/**
 * One canonical provider allowlist for local, remote search, Spotify matching
 * and Library Mode. Old server realms are never searched by broad SQL prefix.
 */
internal fun configuredCanonicalPersonalProviderKeys(context: Context): Set<String> {
    val app = context.applicationContext
    val accounts = OpenSubsonicAccountRepository(
        SharedPrefsOpenSubsonicAccountPersistence(app),
        AndroidKeystoreOpenSubsonicCredentialStore(app),
    )
    return OpenSubsonicLibraryProviderConfigurationReader(accounts).configuredProviderKeys()
}

/** Cheap post-query revalidation, without reading secret-bearing credentials. */
internal fun isCanonicalPersonalProviderCurrentlyAuthorized(
    context: Context,
    providerKey: String,
): Boolean {
    if (providerKey == CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER) return true
    val account = SharedPrefsOpenSubsonicAccountPersistence(context.applicationContext)
        .read() ?: return false
    if (providerKey != openSubsonicCatalogProviderKey(
            account.accountId, account.catalogRealmId,
        )
    ) return false
    return ProviderRuntime.gateOrNull()?.open(
        ProviderCapability.PERSONAL_LIBRARY, openSubsonicCapabilityKey(account.accountId),
    ) != null
}

/**
 * Room-backed availability projection. It deliberately reuses existing Catalog
 * provider rows rather than introducing provider-native identity into this seam.
 */
internal class RoomCanonicalLibraryAvailabilityStore(
    private val dao: CanonicalCatalogDao,
) : CanonicalLibraryAvailabilityStore {
    override suspend fun recordingIdsForProviders(providerKeys: List<String>): List<String> =
        providerKeys.flatMap { providerKey ->
            dao.availableRecordingIdsForProvider(providerKey)
        }

    override suspend fun tagsForProvider(
        providerKey: String, recordingIds: List<String>,
    ): List<CanonicalScopedTagRow> =
        dao.providerScopedTagRows(providerKey, recordingIds)
}

/**
 * Catalog owns eligibility; Recommendation receives only deterministic canonical IDs.
 */
private fun parseAvailableTagList(raw: String?): List<String>? =
    raw?.let {
        runCatching { Json.decodeFromString<List<String>>(it) }.getOrNull()
            ?.map(String::trim)
            ?.takeIf { tags -> tags.all(String::isNotBlank) }
            ?.distinct()
    }

private fun parseAvailableBpms(raw: String?): List<Double>? =
    raw?.let {
        runCatching { Json.decodeFromString<List<Double>>(it) }.getOrNull()
            ?.takeIf { values -> values.all { v -> v.isFinite() && v > 0.0 && v <= 999.0 } }
            ?.distinct()
    }

/**
 * Intersection of observed nonempty label sets from eligible copies. Empty or
 * missing tags do not prove a negative. Agreement between copies is not proof
 * of independent sources, taxonomy equivalence, or correctness.
 */
private class ConservativeTagAgreement {
    private var common: Set<String>? = null
    private var incomplete = false
    private var sawEmpty = false
    private var disagreed = false

    fun observe(values: List<String>?) {
        if (values == null || values.size > 128 || values.any { it.isBlank() || it.length > 128 }) {
            incomplete = true
            return
        }
        if (values.isEmpty()) {
            sawEmpty = true
            return
        }
        val normalized = values.mapTo(linkedSetOf()) { it.trim().lowercase(java.util.Locale.ROOT) }
        val previous = common
        if (previous != null && previous != normalized) disagreed = true
        common = previous?.intersect(normalized) ?: normalized
    }

    fun labels(): List<String> = common.orEmpty().sorted()
    fun uncertain(): Boolean = incomplete || disagreed || (common == null && !sawEmpty) ||
        (common != null && sawEmpty)
}

internal class CanonicalLibraryAvailabilityRepository(
    private val store: CanonicalLibraryAvailabilityStore,
    private val providerConfiguration: CanonicalLibraryProviderConfigurationReader,
) : CanonicalLibraryAvailabilityReader {
    override fun openTagReadScope(): CanonicalTagReadScope = openScopedTags(false)

    override fun openConservativeTagReadScope(): CanonicalTagReadScope = openScopedTags(true)

    private fun openScopedTags(conservative: Boolean): CanonicalTagReadScope {
        val captured = providerConfiguration.configuredProviderKeys().toSet()
        require(captured.all(String::isNotBlank))
        return object : CanonicalTagReadScope {
            private var invalidated = false
            override fun isCurrent(): Boolean {
                if (providerConfiguration.configuredProviderKeys() != captured) invalidated = true
                return !invalidated
            }

            override suspend fun read(recordingIds: List<String>): List<CanonicalAvailableRecordingTags> {
                val ids = recordingIds.distinct()
                require(ids.all(String::isNotBlank))
                if (!isCurrent()) return ids.map { CanonicalAvailableRecordingTags(it) }
                val rows = readTagsForScope(ids, captured.toList().sorted(), conservative, ::isCurrent)
                return if (isCurrent()) rows else ids.map { CanonicalAvailableRecordingTags(it) }
            }
        }
    }

    /**
     * Return only tags associated with the currently configured accounts.
     * An unclassified/local asset remains UNKNOWN for genre/mood, but an
     * OpenSubsonic positive tag is usable even alongside unknown copies.
     */
    override suspend fun availableRecordingTags(
        recordingIds: List<String>,
    ): List<CanonicalAvailableRecordingTags> {
        val ids = recordingIds.distinct()
        require(ids.all(String::isNotBlank))
        if (ids.isEmpty()) return emptyList()
        return openTagReadScope().read(ids)
    }

    private suspend fun readTagsForScope(
        ids: List<String>, configured: List<String>, conservative: Boolean,
        isCurrent: () -> Boolean,
    ): List<CanonicalAvailableRecordingTags> {
        data class MutableTagEvidence(
            val genres: MutableSet<String> = linkedSetOf(),
            val moods: MutableSet<String> = linkedSetOf(),
            val styles: MutableSet<String> = linkedSetOf(),
            val bpms: MutableSet<Double> = linkedSetOf(),
            val composers: MutableSet<String> = linkedSetOf(),
            val filePaths: MutableSet<String> = linkedSetOf(),
            val folderPaths: MutableSet<String> = linkedSetOf(),
            var genreUnknown: Boolean = false,
            var moodUnknown: Boolean = false,
            var styleUnknown: Boolean = false,
            var bpmUnknown: Boolean = false,
            var composerUnknown: Boolean = false,
            var pathUnknown: Boolean = false,
            var folderUnknown: Boolean = false,
            var hasAsset: Boolean = false,
            val genreAgreement: ConservativeTagAgreement? = if (conservative) ConservativeTagAgreement() else null,
            val styleAgreement: ConservativeTagAgreement? = if (conservative) ConservativeTagAgreement() else null,
            val moodAgreement: ConservativeTagAgreement? = if (conservative) ConservativeTagAgreement() else null,
        )
        val byRecording = ids.associateWith { MutableTagEvidence() }
        for (provider in configured) {
            for (batch in ids.chunked(400)) {
                if (!isCurrent()) return ids.map { CanonicalAvailableRecordingTags(it) }
                val rows = store.tagsForProvider(provider, batch)
                if (!isCurrent()) return ids.map { CanonicalAvailableRecordingTags(it) }
                for (row in rows) {
                    val target = byRecording[row.recordingId] ?: continue
                    target.hasAsset = true
                    val genres = parseAvailableTagList(row.genresJson)
                    val moods = parseAvailableTagList(row.moodsJson)
                    val styles = parseAvailableTagList(row.stylesJson)
                    val bpms = parseAvailableBpms(row.bpmsJson)
                    target.genreAgreement?.observe(genres)
                    target.styleAgreement?.observe(styles)
                    target.moodAgreement?.observe(moods)
                    val composers = parseAvailableTagList(row.composersJson)
                    val path = canonicalAssetFilePath(row.assetPath)
                    val folder = canonicalAssetFolderPath(row.assetPath)
                    if (genres == null) target.genreUnknown = true else target.genres.addAll(genres)
                    if (moods == null) target.moodUnknown = true else target.moods.addAll(moods)
                    if (styles == null) target.styleUnknown = true else target.styles.addAll(styles)
                    if (bpms == null) target.bpmUnknown = true else target.bpms.addAll(bpms)
                    if (composers == null) target.composerUnknown = true else target.composers.addAll(composers)
                    if (path == null) target.pathUnknown = true else target.filePaths.add(path)
                    if (folder == null) target.folderUnknown = true else target.folderPaths.add(folder)
                }
            }
        }
        return ids.map { id ->
            val value = byRecording.getValue(id)
            CanonicalAvailableRecordingTags(
                recordingId = id,
                genres = value.genreAgreement?.labels() ?: value.genres.toList(),
                moods = value.moodAgreement?.labels() ?: value.moods.toList(),
                genreEvidenceUnknown = !value.hasAsset || (value.genreAgreement?.uncertain() ?: value.genreUnknown),
                moodEvidenceUnknown = !value.hasAsset || (value.moodAgreement?.uncertain() ?: value.moodUnknown),
                styles = value.styleAgreement?.labels() ?: value.styles.toList(),
                styleEvidenceUnknown = !value.hasAsset || (value.styleAgreement?.uncertain() ?: value.styleUnknown),
                bpms = value.bpms.toList(),
                bpmEvidenceUnknown = !value.hasAsset || value.bpmUnknown,
                composers = value.composers.toList(),
                composerEvidenceUnknown = !value.hasAsset || value.composerUnknown,
                filePaths = value.filePaths.toList(),
                filePathEvidenceUnknown = !value.hasAsset || value.pathUnknown,
                folderPaths = value.folderPaths.toList(),
                folderPathEvidenceUnknown = !value.hasAsset || value.folderUnknown,
            )
        }
    }

    override suspend fun availableRecordingSources(): List<CanonicalAvailableRecordingSources> {
        // Read configured provider identity at the request boundary. Only the
        // current account's verified provider key is eligible for remote claims.
        val configured = providerConfiguration.configuredProviderKeys().toList().sorted()
        require(configured.all { it.isNotBlank() })
        val evidence = sortedMapOf<String, MutableSet<CanonicalLibrarySourceKind>>()
        val unclassifiedRecordings = hashSetOf<String>()
        for (provider in configured) {
            val kind = when {
                provider == CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER ->
                    CanonicalLibrarySourceKind.LOCAL
                provider.startsWith("opensubsonic:") &&
                    provider.substringAfter(':').isNotBlank() ->
                    CanonicalLibrarySourceKind.OPENSUBSONIC
                else -> null
            }
            store.recordingIdsForProviders(listOf(provider)).forEach { id ->
                require(id.isNotBlank()) { "Canonical recordingId must not be blank" }
                val kinds = evidence.getOrPut(id) { linkedSetOf() }
                if (kind == null) unclassifiedRecordings += id else kinds.add(kind)
            }
        }
        if (providerConfiguration.configuredProviderKeys() != configured.toSet()) {
            return emptyList()
        }
        return evidence.map { (id, kinds) ->
            // Preserve verified positive copies even if a future provider is
            // unclassified; incomplete coverage cannot prove a negative.
            CanonicalAvailableRecordingSources(
                id, kinds.toSet(), kindsComplete = id !in unclassifiedRecordings,
            )
        }
    }

    override suspend fun availableRecordingIds(): List<String> {
        val providerKeys = providerConfiguration.configuredProviderKeys()
            .asSequence()
            .onEach { providerKey ->
                require(providerKey.isNotBlank()) { "Configured provider key must not be blank" }
            }
            .distinct()
            .sorted()
            .toList()
        if (providerKeys.isEmpty()) return emptyList()

        val rows = store.recordingIdsForProviders(providerKeys)
        // Retain local music even if a remote capability was revoked while
        // collecting remote rows. Never leak stale remote account IDs.
        val permittedNow = providerConfiguration.configuredProviderKeys()
        val safeRows = if (permittedNow == providerKeys.toSet()) rows
            else store.recordingIdsForProviders(
                listOf(CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER),
            )
        return safeRows
            .asSequence()
            .onEach { recordingId ->
                require(recordingId.isNotBlank()) { "Canonical recordingId must not be blank" }
            }
            .distinct()
            .sorted()
            .toList()
    }
}

/** Production composition; account/config reads are local-only and perform no network call. */
internal object CanonicalLibraryAvailabilityReaders {
    fun persistent(context: Context): CanonicalLibraryAvailabilityReader {
        val appContext = context.applicationContext
        val accountRepository = OpenSubsonicAccountRepository(
            persistence = SharedPrefsOpenSubsonicAccountPersistence(appContext),
            credentials = AndroidKeystoreOpenSubsonicCredentialStore(appContext),
        )
        return CanonicalLibraryAvailabilityRepository(
            store = RoomCanonicalLibraryAvailabilityStore(
                CanonicalCatalogDatabase.get(appContext).catalogDao(),
            ),
            providerConfiguration = OpenSubsonicLibraryProviderConfigurationReader(accountRepository),
        )
    }
}
