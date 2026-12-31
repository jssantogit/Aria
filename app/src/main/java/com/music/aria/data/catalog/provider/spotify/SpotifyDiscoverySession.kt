package com.music.aria.data.catalog.provider.spotify

import com.music.aria.data.spotify.SpotifyLibrary
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

internal enum class Problem { SESSION, DENIED, RATE, NETWORK, MISSING, SCHEMA, CHANGED }
internal class Failure(val problem: Problem, val waitSeconds: Long? = null) : IOException(problem.name)
internal fun interface MetadataSource { suspend fun read(query: Query): Obj }

internal class SpotifyMetadataHttp(
    private val active: () -> Boolean,
    private val login: SpotifyLibrary.Auth? = SpotifyLibrary.auth,
    private val client: OkHttpClient = http,
) : MetadataSource {
    private companion object {
        val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(18,TimeUnit.SECONDS).build()
        val permits = Semaphore(3)
        val cooldown = java.util.concurrent.atomic.AtomicLong()
    }
    private fun verify() {
        if (!active() || login == null || SpotifyLibrary.auth !== login) throw Failure(Problem.SESSION)
        val remaining = cooldown.get() - System.nanoTime()
        if (remaining > 0) throw Failure(Problem.RATE, 1 + remaining / 1_000_000_000L)
    }
    override suspend fun read(query: Query): Obj = permits.withPermit {
        verify()
        val session = login?.tokens() ?: throw Failure(Problem.SESSION)
        verify()
        val request = Request.Builder().apply {
            when (query.op) {
                Operation.CREDITS -> url("https://spclient.wg.spotify.com/track-credits-view/v0/experimental/${query.value}/credits")
                Operation.PROFILE -> url("https://spclient.wg.spotify.com/user-profile-view/v3/profile/${query.value}?playlist_limit=20&artist_limit=20&episode_limit=0")
                else -> {
                    url("https://api-partner.spotify.com/pathfinder/v2/query")
                    post(query.body().toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                }
            }
            header("Accept","application/json")
            header("Accept-Language",java.util.Locale.getDefault().toLanguageTag())
            header("app-platform","WebPlayer")
            header("Authorization","Bearer ${session.bearer}")
            session.clientToken?.let { header("Client-Token",it) }
        }.build()
        val result = suspendCancellableCoroutine<Obj> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(Failure(Problem.NETWORK))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val body = response.use {
                            when (it.code) {
                                401 -> throw Failure(Problem.SESSION)
                                403 -> throw Failure(Problem.DENIED)
                                404 -> throw Failure(Problem.MISSING)
                                429 -> {
                                    val retry = it.header("Retry-After")?.toLongOrNull()?.coerceIn(1,86400) ?: 60L
                                    cooldown.updateAndGet { previous -> maxOf(previous, System.nanoTime() + retry * 1_000_000_000L) }
                                    throw Failure(Problem.RATE, retry)
                                }
                                200 -> Unit
                                else -> throw Failure(if (it.code >= 500) Problem.NETWORK else Problem.SCHEMA)
                            }
                            val source = requireNotNull(it.body).source()
                            if (source.request(4_194_305L)) throw Failure(Problem.SCHEMA)
                            Json.parseToJsonElement(source.readUtf8()).jsonObject
                        }
                        continuation.resume(body)
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
        verify()
        result
    }
}

internal sealed interface Outcome {
    data class Ready(val page: Page): Outcome
    data class Failed(val problem: Problem, val waitSeconds: Long? = null): Outcome
}

internal class Discovery(private val source: MetadataSource, private val active: () -> Boolean = { true }) {
    private val workers = Semaphore(3)
    suspend fun load(query: Query): Outcome = workers.withPermit {
        if (!active()) return@withPermit Outcome.Failed(Problem.SESSION)
        try {
            val root = source.read(query)
            currentCoroutineContext().ensureActive()
            if (!active()) return@withPermit Outcome.Failed(Problem.SESSION)
            val errors = root["errors"] as? JsonArray
            if (!errors.isNullOrEmpty()) return@withPermit Outcome.Failed(Problem.SCHEMA)
            val page=if (source is PublicMetadata) decodePublic(query,root) else decode(query,root)
            val tracks=(listOfNotNull(page.subject)+page.groups.values.flatten())
                .filter{it.key.kind==Kind.TRACK && it.recordingIsrc!=null && it.plays!=null}
            if(tracks.isNotEmpty() && active())com.music.aria.data.catalog.metadata.AriaPopularityMemo.plays(
                tracks.map{it.recordingIsrc to it.plays})
            Outcome.Ready(page)
        } catch (e: CancellationException) { throw e }
        catch (e: Failure) { Outcome.Failed(e.problem,e.waitSeconds) }
        catch (e: IOException) { Outcome.Failed(Problem.NETWORK) }
        catch (e: RuntimeException) { Outcome.Failed(Problem.SCHEMA) }
    }
    suspend fun batch(queries: List<Query>): List<Outcome> = coroutineScope {
        require(queries.size <= 50)
        val unique = queries.distinct().associateWith { async { load(it) } }
        queries.map { unique.getValue(it).await() }
    }
}

// Page requests are bound to the source query. A failure leaves the old cursor resumable.
internal fun Page.append(request: Query, incoming: Page): Page {
    if (request != next || incoming.request != request || (subject != null && incoming.subject != null && subject.key != incoming.subject.key) ||
        (revision != null && incoming.revision != revision) ||
        (total != null && incoming.total != null && total != incoming.total && request.op != Operation.SEARCH) ||
        (incoming.next != null && incoming.next.offset <= request.offset))
        throw Failure(Problem.CHANGED)
    val merged = (groups.keys + incoming.groups.keys).associateWith { section ->
        val old = groups[section].orEmpty()
        val more = incoming.groups[section].orEmpty()
        if (section == Section.MEMBERS) {
            if (more.isNotEmpty() && (old.lastOrNull()?.position ?: 0) >= (more.first().position ?: 0))
                throw Failure(Problem.CHANGED)
            val occurrences = old.mapNotNullTo(hashSetOf()) { it.occurrence }
            if (more.any { it.occurrence?.let(occurrences::add) == false }) throw Failure(Problem.CHANGED)
            old + more
        } else (old + more).distinctBy { it.key }
    }
    return incoming.copy(subject = subject ?: incoming.subject, groups = merged,
        notes = (notes + incoming.notes).distinct(), raw = raw + incoming.raw,
        partial = partial || incoming.partial, rejected = rejected + incoming.rejected)
}
