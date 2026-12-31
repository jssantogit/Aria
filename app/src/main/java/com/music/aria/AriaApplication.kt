package com.music.aria

import android.app.Application
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient
import com.music.aria.auth.AuthStore
import com.music.aria.data.DebugLog
import com.music.aria.data.lyrics.LyricsTranslation
import androidx.appcompat.app.AppCompatDelegate
import com.music.aria.ui.player.AndroidPlayerHost
import com.music.aria.ui.player.PlayerPlatform
import com.music.aria.data.canvas.CanvasCache
import com.music.aria.data.canvas.VisualStillMedia
import com.music.aria.data.canvas.AppleArtistArtRepository
import com.music.aria.data.canvas.CanvasRepository
import com.music.aria.data.catalog.metadata.CatalogCoverTelemetry
import com.music.aria.data.catalog.metadata.CatalogCoverCoilEventListenerFactory
import com.music.aria.data.smb.SmbCoverFetcher
import com.music.aria.data.webdav.WebDavCoilAuth
import com.music.aria.data.canvas.SpotifyToken
import com.music.aria.data.spotify.SpotifyLibrary
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.playback.AudioCache
import com.music.aria.playback.LastPlayed
import com.music.aria.playback.BoundedContextPersistence
import com.music.aria.playback.OriginalVersion
import com.music.aria.playback.PlaybackListeningBridge
import com.music.aria.data.AndroidDiagnosticsHooks
import com.music.aria.data.listentogether.ListenTogether
import com.music.aria.data.scrobbling.LastFM
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.catalog.metadata.discogs.DiscogsSearchTokenVault
import com.music.aria.acquisition.a0.SoulseekCredentialVault
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.settings.SearchHistory
import com.music.aria.data.sources.SourceRegistry
import com.music.aria.data.sources.SourceResolver
import com.music.aria.data.sources.StructuredSourceResolutionTraceReporter
import com.music.aria.data.stats.ArtistFacts
import com.music.aria.data.stats.ListeningStats
import com.music.aria.download.Downloads
import com.music.aria.download.A4AcquiredLocalSongs
import com.music.aria.data.LocalMediaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

class AriaApplication : Application(), SingletonImageLoader.Factory {

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val applicationStarted = SystemClock.elapsedRealtimeNanos()
        Diagnostics.install(this)
        CoroutineScope(Dispatchers.IO).launch {
            com.music.aria.data.catalog.metadata.AriaTrackHints.install(this@AriaApplication.assets)
        }
        com.music.aria.ui.CatalogDecisionTrace.sink = object : com.music.aria.ui.CatalogDecisionTrace.Sink {
            override fun enabled(): Boolean = Diagnostics.captureStatus().active
            override fun detailEnabled(): Boolean = Diagnostics.diagnosticMode() == com.music.aria.diagnostics.DiagnosticMode.VERBOSE
            override fun captureEpoch(): Long = Diagnostics.captureObservationEpoch()
            override fun record(fields: Map<String, String>) {
                Diagnostics.event(category = DiagnosticCategory.CATALOG, name = "catalog_decision_v1", metadata = fields)
            }
        }
        // Install a fail-closed policy gate before any metadata network access.
        ProviderRuntime.install(this)
        com.music.aria.diagnostics.RuntimePerformanceMonitor.install(this)
        if (BuildConfig.DEBUG) {
            com.music.aria.diagnostics.MainThreadStallDetector.install()
            SourceResolver.traceReporter = StructuredSourceResolutionTraceReporter(Diagnostics.structuredTracer())
        } else if (Diagnostics.captureStatus().active) {
            com.music.aria.diagnostics.MainThreadStallDetector.captureChanged(true)
        }
        // The player is drawn by the shared UI module; this is what it reads
        // underneath — settings, the Canvas decoder, outputs, the party.
        Diagnostics.span(DiagnosticCategory.STARTUP, "diagnostics_hooks_install_early") {
            AndroidDiagnosticsHooks.installEarly()
        }
        Diagnostics.span(DiagnosticCategory.STARTUP, "player_platform_install") {
            PlayerPlatform.install(AndroidPlayerHost(this))
        }
        Diagnostics.span(DiagnosticCategory.STARTUP, "app_ui_install") {
            com.music.aria.ui.AppUi.install(com.music.aria.ui.AndroidAppUiHost)
        }
        // A4: contribute finished, locally stored Soulseek URIs to the existing
        // Local Music browse, preserving any previous extension callback.
        // The callback itself runs on Dispatchers.IO only when local music is
        // requested; application startup does not query the SAF provider.
        val previousLocalMusic = LocalMediaRepository.extraLocalMusic
        LocalMediaRepository.extraLocalMusic = { context, songs ->
            val prior = previousLocalMusic?.invoke(context, songs) ?: songs
            A4AcquiredLocalSongs.append(context, prior)
        }
        // The shared data layer keeps its existing API. On Android debug builds
        // it now feeds the structured diagnostics recorder rather than a second,
        // independent logcat pipeline.
        if (BuildConfig.DEBUG) {
            DebugLog.sink = DebugLog.Sink { level, tag, message, error ->
                Diagnostics.fromDebugLog(level, tag, message, error)
            }
        }
        // The Spotify library and import live in the shared module; the tokens are the WebView's.
        SpotifyLibrary.auth = SpotifyLibrary.Auth {
            SpotifyToken.accessToken()?.let { SpotifyLibrary.Tokens(it, SpotifyToken.clientToken()) }
        }
        Diagnostics.span(DiagnosticCategory.STARTUP, "locale_migration") {
            migrateScriptOnlyAppLocale()
        }
        LyricsTranslation.cacheDir = cacheDir
        // PlaybackService shares this process, so seeding the cookie here means
        // stream resolution is authenticated from the first play onwards.
        authStore = Diagnostics.span(DiagnosticCategory.STARTUP, "auth_store_init") {
            AuthStore(this)
        }
        // Opened off the main thread, alongside everything below: none of these
        // reads a setting or the session, and between them they are the slowest
        // opens at startup — SourceRegistry's encrypted store most of all.
        // Started only once [AuthStore] exists, because both encrypted stores
        // share one keystore master key and a first launch must not have two
        // threads racing to create it. Joined before onCreate returns, so
        // nothing that runs after startup can see any of them half open.
        val backgroundInit = thread(name = "startup-init") {
            Diagnostics.span(DiagnosticCategory.STARTUP, "background_init_total") {
                Diagnostics.span(DiagnosticCategory.STARTUP, "source_registry_init") {
                    SourceRegistry.init(this)
                }
                // Its own directory: canvas clips are looping video, not audio, and
                // belong in a cache AudioCache's own limit and eviction policy were
                // never sized for. See CanvasCache's doc for why this one exists at
                // all — it is the fix for canvas clips re-fetching the same few
                // seconds of video from the network on every loop.
                Diagnostics.span(DiagnosticCategory.STARTUP, "canvas_cache_init") {
                    CanvasCache.init(this)
                    VisualStillMedia.init(this)
                    AppleArtistArtRepository.init(this)
                    CanvasRepository.init(this)
                }
            }
        }
        // The retired account registry is archival; never restore its session at startup.
        Diagnostics.span(DiagnosticCategory.STARTUP, "app_settings_init") {
            AppSettings.init(this, authStore)
        }
        // Revive qualified listens after process death without blocking cold-start.
        // WorkManager persists the actual network job and waits for connectivity.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                com.music.aria.data.scrobbling.ListenBrainzOutbox.recover(
                    this@AriaApplication,
                )
            }
        }
        // Before anything resolves a track: an addon with `checkValidLossless`
        // is gated on this, and the gate reads "no" until it has looked.
        Diagnostics.span(DiagnosticCategory.STARTUP, "lossless_output_init") {
            com.music.aria.playback.audio.LosslessOutput.init(this)
        }
        // Restores a party this device is still a member of, so a process death
        // mid-session is something the rest of the party never sees. The socket
        // and the clock offset are not restored — both are re-established on
        // the next connect, which is the only way to be sure they are current.
        Diagnostics.span(DiagnosticCategory.STARTUP, "listen_together_init") {
            ListenTogether.init(this)
        }
        Diagnostics.span(DiagnosticCategory.STARTUP, "search_history_init") {
            SearchHistory.init(this)
        }
        Diagnostics.span(DiagnosticCategory.STARTUP, "last_played_init") {
            LastPlayed.init(this)
        }
        Diagnostics.span(DiagnosticCategory.STARTUP, "bounded_context_init") {
            BoundedContextPersistence.init(this)
        }
        Diagnostics.span(DiagnosticCategory.STARTUP, "party_queue_stash_init") {
            com.music.aria.playback.PartyPersonalQueueStash.init(this)
        }
        // Which tracks the listener has reverted to YouTube's own upload. Read
        // by [Song.toMediaItem], so it has to be open before the restart
        // snapshot below is turned back into queue items.
        Diagnostics.span(DiagnosticCategory.STARTUP, "original_version_init") {
            OriginalVersion.init(this)
        }
        // What's already saved to Downloads, so the song menu can say so
        // without a media-store query per row.
        Diagnostics.span(DiagnosticCategory.STARTUP, "downloads_init") {
            Downloads.init(this)
        }
        // The device's own listening record. Opened here rather than in
        // PlaybackService because the Replay page reads it from the UI side and
        // both live in this process — one owner, one directory.
        Diagnostics.span(DiagnosticCategory.STARTUP, "listening_stats_init") {
            ListeningStats.init(this)
        }
        // Listening telemetry only stores application context here. The Media3
        // controller remains lazy and is attached by the sampler once real audio
        // activity is observed, so this does not start PlaybackService.
        Diagnostics.span(DiagnosticCategory.STARTUP, "listening_event_bridge_init") {
            PlaybackListeningBridge.init(this)
        }
        // After AppSettings, whose switch decides whether half of it runs.
        Diagnostics.span(DiagnosticCategory.STARTUP, "artist_facts_init") {
            ArtistFacts.init(this)
        }
        // One cache directory can only be opened once per process, and
        // PlaybackService shares this one — so it's opened here, not there.
        Diagnostics.span(DiagnosticCategory.STARTUP, "audio_cache_init") {
            AudioCache.init(this)
        }
        // The offscreen WebView that mints a Spotify access token from the
        // listener's own session cookie needs a Context, and nothing in the
        // suspend call chain that reaches it (a track's canvas lookup) has
        // one to hand — see SpotifyToken's doc for why.
        Diagnostics.span(DiagnosticCategory.STARTUP, "spotify_token_init") {
            SpotifyToken.init(this)
        }
        // The decoded Coil memory cache is process-local and starts empty
        // after an APK update. Clearing the *disk* cache on every versionCode
        // increase was forcing re-downloads of unchanged 500px album sleeves
        // on the Galaxy A54. Keep the bounded disk LRU across updates:
        // Front-v5 verification is in versioned Room keys and different
        // validated CAA URLs remain distinct Coil keys. Audio-cache entries
        // are now subject to their own source/provenance/retired-backend gates.
        // A blanket wipe on every APK version change destroyed offline files
        // even when their bytes were complete and still compatible.
        if (AppSettings.consumeVersionUpdate(BuildConfig.VERSION_CODE)) {
            CatalogCoverTelemetry.process.recordImageDiskCachePreservedOnUpgrade()
        }
        // Initialize LastFM with saved settings if available
        Diagnostics.span(DiagnosticCategory.STARTUP, "lastfm_init") {
            initLastfm()
        }
        // Aria does not report app presence to the upstream project.
        Diagnostics.span(DiagnosticCategory.STARTUP, "background_join_wait") {
            backgroundInit.join()
        }
        // Restore BOTH legacy stores before granting provider capabilities.
        // On this integration branch iTunes is implemented by #216; Discogs
        // remains default-off, preserving its independent legal/account gate.
        Diagnostics.span(DiagnosticCategory.STARTUP, "provider_capabilities_init") {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                val authority = ProviderRuntime.authorityOrNull()
                val migrated = authority?.migrateOnce(
                    lyricsOrder = AppSettings.lyricsSourceOrder.value,
                    enabledLyrics = AppSettings.lyricsSources.value,
                    sources = SourceRegistry.configs.value,
                    itunesImplemented = true,
                    discogsImplemented = true,
                    discogsTokenConfigured = DiscogsSearchTokenVault(this@AriaApplication).configured(),
                    lastfmConfigured = AppSettings.lastfmSessionKey.value.isNotBlank() &&
                        AppSettings.lastfmApiKey.value.isNotBlank(),
                    lastfmPublicConfigured = com.music.aria.data.catalog.metadata.isOfficialLastFmPublicConfiguration(
                        AppSettings.lastfmEndpoint.value, AppSettings.lastfmApiKey.value,
                    ),
                    listenBrainzConfigured = AppSettings.listenBrainzToken.value.isNotBlank(),
                    lastfmEnabled = AppSettings.lastfmEnabled.value &&
                        AppSettings.lastfmScrobbleEnabled.value,
                    listenBrainzEnabled = AppSettings.listenBrainzEnabled.value,
                    soulseekConfigured = BuildConfig.FLAVOR == "dev" && BuildConfig.DEBUG &&
                        (SoulseekCredentialVault(this@AriaApplication).read()?.let {
                            it.erase()
                            true
                        } == true),
                ) == true
                if (migrated && authority != null) {
                    val lyrics = authority.currentLyricsProjection(
                        AppSettings.lyricsSourceOrder.value, AppSettings.lyricsSources.value,
                    )
                    AppSettings.lyricsSourceOrder.value = lyrics.order
                    AppSettings.lyricsSources.value = lyrics.enabled
                    val raw = SourceRegistry.configs.value
                    val projected = authority.currentExtensionsProjection(raw)
                    SourceRegistry.applyProviderProjection(projected + raw.filterNot {
                        it.kind == com.music.aria.data.sources.SourceKind.ADDON ||
                            it.kind == com.music.aria.data.sources.SourceKind.CUSTOM_MODULE
                    })
                }
            }
        }
        Diagnostics.event(
            category = DiagnosticCategory.STARTUP,
            name = "application_on_create",
            durationNanos = SystemClock.elapsedRealtimeNanos() - applicationStarted,
        )
    }

    /**
     * Coil's own transport, separate from [Http][com.music.aria.data.Http]'s
     * playback-tuned client.
     *
     * Wikimedia (which serves signature art) answers generic clients with
     * HTTP 403 under its User-Agent policy, so every image request carries an
     * identifying agent. Anything else falls through to Coil's own fetchers.
     */
    private val coilHttpClient by lazy { artworkHttpClient() }

    /**
     * Artwork loading, which was previously left entirely on Coil's defaults.
     *
     * The defaults aren't unreasonable, but the disk cache is sized at 2% of
     * free space — which on a full phone is the 10MB floor, a few screens of
     * covers, and covers are exactly the thing worth still having tomorrow.
     * Naming a directory alongside it keeps that cache somewhere identifiable
     * rather than in the process's temp dir.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            // Metadata HTTP 200 only means CAA published a candidate URL.
            // Track Coil's own bitmap outcomes across Home/Explore/artist rows
            // without recording image URLs, artist IDs or listening history.
            .eventListenerFactory(CatalogCoverCoilEventListenerFactory())
            // Covers on the WebDAV server need the credential or every one
            // of them 401s — which reads as "this track has no artwork".
            // Coil's own transport never sees Http.client's interceptor, so
            // the header is attached per request instead. See WebDavCoilAuth.
            .components {
                add(WebDavCoilAuth())
                // Covers filed on the SMB share; anything else falls
                // through to Coil's own fetchers. See SmbCoverFetcher.
                add(SmbCoverFetcher.Factory())
                // Artist signatures are usually SVG, which Coil can't
                // decode without this. See ArtistSignatureRepository.
                add(SvgDecoder.Factory())
                // Wikimedia 403s Coil's default client; see [coilHttpClient].
                add(OkHttpNetworkFetcherFactory(callFactory = { coilHttpClient }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build().also { disk ->
                        // DiskCache.size can inspect its journal. Never read it
                        // on the image-loading UI thread. One process baseline,
                        // no user, URL or image identifiers in diagnostics.
                        CoroutineScope(Dispatchers.IO).launch {
                            runCatching {
                                CatalogCoverTelemetry.process.recordCoilDiskCacheInitialization(
                                    disk.size, disk.maxSize,
                                )
                            }
                        }
                    }
            }
            // Covers arriving with a hard cut read as the list flickering as
            // it scrolls; a short fade reads as them developing.
            .crossfade(90)
            .build()

    private fun initLastfm() {
        val sessionKey = AppSettings.lastfmSessionKey.value
        if (sessionKey.isBlank()) return
        val endpoint = AppSettings.lastfmEndpoint.value.ifBlank { LastFM.DEFAULT_API_ENDPOINT }
        val apiKey = AppSettings.lastfmApiKey.value.trim()
        val secret = AppSettings.lastfmSecret.value.trim()
        if (apiKey.isBlank() || secret.isBlank()) return
        LastFM.configure(
            endpoint = endpoint,
            apiKey = apiKey,
            secret = secret,
            sessionKey = sessionKey,
        )
    }

    companion object {
        lateinit var authStore: AuthStore
            private set

        /**
         * One-time move from region-less script tags to regional ones.
         *
         * Early builds of the Simplified/Traditional picker stored `zh-Hant` /
         * `zh-Hans`. Android Views resolve those (script qualifiers), but the
         * shared Compose resources only match language + region — so Settings
         * read Traditional while the player read Simplified. Regional tags
         * match on both systems. Bare `zh` is left alone: it historically
         * meant Simplified.
         */
        private fun migrateScriptOnlyAppLocale() {
            val current = AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
            val replacement = when (current) {
                "zh-Hant" -> "zh-TW"
                "zh-Hans" -> "zh-CN"
                else -> return
            }
            AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.forLanguageTags(replacement),
            )
        }
    }
}

internal fun artworkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header(
                            "User-Agent",
                            "Aria/${BuildConfig.VERSION_NAME} (Android; +https://github.com/jssantogit/Aria)",
                        )
                        .build(),
                )
            }
            .build()
