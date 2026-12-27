# YouTube Music Catalog Provider Audit & Capability Matrix (2026-12-27)

## Context

Branch: `feat/youtube-music-catalog-provider`
Reference Notion study: *Aria — estudo 4 · Possível integração YouTube Music (YTM)*

The YouTube Music provider is registered as a first-class built-in catalog provider (`youtube_music`, display name **YouTube Music**), following the same policy, capability, readiness, and isolation contracts as Apple Music Web (`apple_music_web`).

## Reference Library Audit

| Project | Language / Stack | License | Compatibility with Aria (GPL-3.0) | Role |
|---|---|---|---|---|
| [`sigma67/ytmusicapi`](https://github.com/sigma67/ytmusicapi) | Python 3 | MIT | Compatible | Functional reference for InnerTube endpoints, browseIds, search filter params, pagination, moods, charts, artist discography, watch playlist |
| [`MetrolistGroup/innertubex`](https://github.com/MetrolistGroup/innertubex) | Kotlin (Ktor 3.x / kotlinx.serialization) | GPL-3.0 | Compatible | Technical Kotlin reference for models, navigation, and continuation patterns. Not added as a dependency because it bundles playback/cipher/SABR streaming (`QuackJS`) outside catalog scope |
| [`ytmusic-api`](https://www.npmjs.com/package/ytmusic-api) | TypeScript / Node.js | MIT (reference) | Compatible | Complementary reference for Home sections and square artwork resizing (`=w1200-h1200` on Google image hosts) |

**Decision:** Kotlin-native provider implemented directly inside `app/src/main/java/com/music/aria/data/catalog/provider/youtubemusic/` using Aria's existing Ktor `OkHttp` + `kotlinx.serialization.json` stack with zero new dependencies.

## Capability Matrix

| Capability | InnerTube Endpoint / `browseId` | Provider Capability | Status | Auth Required | Notes |
|---|---|---|---|---|---|
| Filtered Search (Artists, Albums, Songs, Playlists) | `/youtubei/v1/search` | `CATALOG_SEARCH` | Implemented | No | Excludes video filter and OMV/UGC items |
| Search Suggestions | `/youtubei/v1/music/get_search_suggestions` | `CATALOG_SEARCH` | Implemented | No | Cached 2 min |
| Dynamic Home & Continuation | `/youtubei/v1/browse` (`FEmusic_home`) | `EDITORIAL_DISCOGRAPHY` | Implemented | No | Supports `sectionListContinuation` |
| New Releases | `/youtubei/v1/browse` (`FEmusic_new_releases`) | `EDITORIAL_DISCOGRAPHY` | Implemented | No | Audio/release shelves only |
| Mood & Genre Categories | `/youtubei/v1/browse` (`FEmusic_moods_and_genres`) | `EDITORIAL_DISCOGRAPHY` | Implemented | No | Cached 60 min |
| Mood & Genre Playlists | `/youtubei/v1/browse` (`FEmusic_moods_and_genres_category`) | `EDITORIAL_DISCOGRAPHY` | Implemented | No | Parameterized by category `params` |
| Charts (Audio-only) | `/youtubei/v1/browse` (`FEmusic_charts`) | `CHART_MOST_PLAYED` | Implemented | No | Drops music video chart shelves; supports optional `countryParam` |
| Artist Page & Related | `/youtubei/v1/browse` (`UC...`) | `EDITORIAL_DISCOGRAPHY` | Implemented | No | Top songs, albums, singles/EPs, related artists + full discography links |
| Artist Discography Grid | `/youtubei/v1/browse` (link `browseId` + `params`) | `EDITORIAL_DISCOGRAPHY` | Implemented | No | Supports continuation pagination |
| Album / Playlist Detail & Continuation | `/youtubei/v1/browse` (`MPREb_...` / `VL...`) | `EDITORIAL_DISCOGRAPHY` | Implemented | No | Classifies explicit release types (`ALBUM`, `EP`, `SINGLE`, `COMPILATION`, `LIVE`, `REMIX`, `REISSUE`, `UNKNOWN`) |
| Radio / Watch Playlist | `/youtubei/v1/next` (`RDAMVM...`) | `EDITORIAL_DISCOGRAPHY` | Implemented | No | Sets `isAudioOnly = true`; extracts `lyricsBrowseId` and `relatedBrowseId` metadata only |
| Video Search / Music Video Charts | `MUSIC_VIDEO_TYPE_OMV` / `UGC` | — | **Excluded** | — | Explicitly filtered out at parser level |
| Playback / Downloads | `/youtubei/v1/player` | — | **Excluded** | — | Rejected by `YouTubeMusicOperationRegistry` |
| Library / History / Likes / Uploads | `FEmusic_liked*`, `FEmusic_library*`, `LM`, `SE` | — | **Excluded** | Yes | Rejected by `YouTubeMusicOperationRegistry` |
| Lyrics Retrieval | Browse `lyricsBrowseId` | — | Not authorized | No | Metadata ID captured only; no implicit lyrics capability enabled |

## Key Design Invariants

- **Explicit Opt-In:** Registered with `ProviderReadiness.READY`, requiring explicit user choice in `ProviderPolicyGate` just like `apple_music_web`.
- **Identity Separation:** Native IDs are scoped as `youtube_music:<storefront>:<kind>:<nativeId>` and validated via `YouTubeMusicScopedId`. Never promoted to MBIDs or synthetic canonical IDs.
- **Zero Auth / Zero Secrets:** Requests send unauthenticated `WEB_REMIX` context (`gl`/`hl`, default `BR`/`pt-BR`). No cookies, `SAPISID`, or PO tokens are attached or cached.
- **Resilience:** `RateLimitedProviderTransport` spacing (250 ms), HTTP 429 cooldown with `Retry-After` honoring, bounded response bodies (4 MB default), TTL memory caching, and single-flight coalescing.
- **Video Exclusion:** Strictly filters `MUSIC_VIDEO_TYPE_OMV`, `MUSIC_VIDEO_TYPE_UGC`, `MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK`, `"Video •"` / `"Vídeo •"` subtitles, video chart shelves, and non-square `i.ytimg.com` thumbnails.
