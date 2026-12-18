package com.music.aria.data.catalog.provider.applemusicweb

import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderQueryExecutor
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRequestDeniedException
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.RateLimitedProviderTransport
import java.io.IOException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val AMS_RATED_METADATA_IDS_PER_READ = 100
internal const val AMS_RATED_METADATA_MAX_IDS = 600
private const val MAX_EXCHANGES = 12
private const val DEADLINE_MS = 12_000L
private const val MAX_CACHE = 1_600
private const val POSITIVE_TTL_MS = 10 * 60_000L
private const val NEGATIVE_TTL_MS = 60_000L
private val songId = Regex("[1-9][0-9]{0,11}")

/** Only exact IDs from the native rating selection. No longer or substitute route. */
internal suspend fun collectAmsRatedSongMetadata(
    catalog: AppleMusicWebCatalog,
    market: String,
    ids: List<String>,
    timeoutMs: Long = DEADLINE_MS,
): Map<String, AppleMusicWebItem> {
    if (market != "br") return emptyMap()
    val result = linkedMapOf<String, AppleMusicWebItem>()
    withTimeoutOrNull(timeoutMs) {
        for (batch in ids.distinct().filter(songId::matches).take(AMS_RATED_METADATA_MAX_IDS)
            .chunked(AMS_RATED_METADATA_IDS_PER_READ)) {
            val rows = try {
                catalog.linkedSongMetadata(batch, market)
            } catch (_: ProviderRequestDeniedException) {
                break
            } catch (_: SampleExchangeLimit) {
                break
            } catch (failure: AppleMusicWebHttpException) {
                if (failure.status in setOf(401, 403, 429)) break else continue
            } catch (_: AppleMusicWebProtocolException) {
                continue
            } catch (_: IOException) {
                continue
            }
            rows.mapNotNull { it.sampleSong() }.forEach { result[it.id] = it }
        }
    }
    return result
}

/** Holds only public catalogue responses, no score, path or rating owner. */
internal class AmsRatedSongMetadataCache(private val clockMs: () -> Long) {
    private data class Entry(val song: AppleMusicWebItem?, val untilMs: Long)
    private val entries = linkedMapOf<String, Entry>()
    private val mutex = Mutex()
    private var gate: ProviderPolicyGate? = null
    private var lease: ProviderReadLease? = null

    suspend fun read(
        owner: ProviderPolicyGate,
        currentGate: () -> ProviderPolicyGate?,
        market: String,
        ids: List<String>,
        allowNetwork: Boolean,
        fetch: suspend (List<String>) -> Map<String, AppleMusicWebItem>,
    ): Map<String, AppleMusicWebItem> {
        if (market != "br" || ids.isEmpty()) return emptyMap()
        val capability = ProviderCapability.EDITORIAL_DISCOGRAPHY
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val admitted = ProviderReadLease.acquire(owner, listOf(capability to provider)) ?: return emptyMap()
        fun current() = currentGate() === owner && admitted.isCurrent()
        val result = ProviderQueryExecutor(owner).execute(capability, provider) {
            mutex.withLock {
                if (!current()) return@withLock emptyMap()
                if (gate !== owner || lease?.isCurrent() != true) {
                    entries.clear(); gate = owner; lease = admitted
                }
                val wanted = ids.distinct().filter(songId::matches)
                val now = clockMs()
                entries.entries.removeAll { it.value.untilMs <= now }
                val missing = wanted.filterNot(entries::containsKey).take(AMS_RATED_METADATA_MAX_IDS)
                if (allowNetwork && missing.isNotEmpty()) {
                    val loaded = fetch(missing)
                    if (!current()) return@withLock emptyMap()
                    val completed = clockMs()
                    for (id in missing) {
                        val item = loaded[id]?.takeIf { it.storefront == market && it.id == id &&
                            it.kind == AppleMusicWebKind.SONG }
                        entries[id] = Entry(item, completed + if (item != null) POSITIVE_TTL_MS else NEGATIVE_TTL_MS)
                    }
                    while (entries.size > MAX_CACHE) entries.remove(entries.keys.first())
                }
                wanted.mapNotNull { id -> entries[id]?.song?.let { id to it } }.toMap()
            }
        }
        return (result as? ProviderCallResult.Success)?.value.orEmpty().takeIf { current() }.orEmpty()
    }
}

private val cache = AmsRatedSongMetadataCache { System.nanoTime() / 1_000_000L }
private val exchange by lazy { KtorAppleMusicWebExchange() }

internal suspend fun activeAmsRatedSongMetadata(
    owner: ProviderPolicyGate,
    market: String,
    ids: List<String>,
    allowNetwork: Boolean,
): Map<String, AppleMusicWebItem> = cache.read(owner, ProviderRuntime::gateOrNull, market, ids, allowNetwork) { missing ->
    val catalog = AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
        exchange = AmsEditorialSampleExchange(exchange, MAX_EXCHANGES),
        admission = RateLimitedProviderTransport { owner.takeIf { ProviderRuntime.gateOrNull() === it } },
    ))
    collectAmsRatedSongMetadata(catalog, market, missing)
}
