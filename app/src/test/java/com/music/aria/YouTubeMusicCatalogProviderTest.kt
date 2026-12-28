package com.music.aria

import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicArtwork
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicBrowseIds
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicBrowseLink
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicCacheContract
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicCatalogGateway
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicHttpException
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicHttpResponse
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicItem
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicMoodCategory
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicShelf
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicKind
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicMarket
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicOperationRegistry
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicOutcome
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicParser
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicProtocolException
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicReleaseType
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicScopedId
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicSearchAdapter
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicSearchFilter
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicTransport
import com.music.aria.data.catalog.provider.youtubemusic.YouTubeMusicVideoFilter
import com.music.aria.data.providers.BuiltInProviderDescriptors
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.CatalogSearchAdapterReader
import com.music.aria.data.providers.CatalogSearchContinuation
import com.music.aria.data.providers.CatalogSearchKind
import com.music.aria.data.providers.CatalogSearchRequest
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderCapabilityRegistry
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import com.music.aria.data.providers.ProviderSettingsTab
import com.music.aria.data.providers.RateLimitedProviderTransport
import com.music.aria.ui.screens.functionSettingsText
import com.music.aria.ui.screens.providerSettingsDisplayName
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeMusicCatalogProviderTest {
    private val key = BuiltInProviderKeys.YOUTUBE_MUSIC
    private val br = YouTubeMusicMarket.BRAZIL

    private fun openGate(
        capabilities: Set<ProviderCapability> = setOf(
            ProviderCapability.CATALOG_SEARCH,
            ProviderCapability.EDITORIAL_DISCOGRAPHY,
            ProviderCapability.CHART_MOST_PLAYED,
        ),
        enabled: Boolean = true,
    ): ProviderPolicyGate = ProviderPolicyGate(
        ProviderCapabilityPolicy(
            descriptors = listOf(BuiltInProviderDescriptors.youtubeMusic(ProviderReadiness.READY)),
            choices = capabilities.associateWith {
                listOf(ProviderChoice(key, enabled = enabled, order = 0))
            },
        ),
    )

    @Test
    fun registryDeclaresYouTubeMusicLikeAmsWithoutImplicitPlaybackOrDownload() {
        val inventory = ProviderCapabilityRegistry.inventory()
        val ytmEntries = inventory.filter { it.key == key }
        assertEquals(
            setOf(
                ProviderCapability.CATALOG_SEARCH,
                ProviderCapability.EDITORIAL_DISCOGRAPHY,
                ProviderCapability.CHART_MOST_PLAYED,
                ProviderCapability.RELEASE_ARTWORK,
                ProviderCapability.ARTIST_ARTWORK,
            ),
            ytmEntries.map { it.capability }.toSet(),
        )
        assertTrue(ytmEntries.all { it.displayName == "YouTube Music" })
        assertTrue(ytmEntries.all { it.readiness == ProviderReadiness.READY })
        assertTrue(ytmEntries.all { it.supportsReordering })
        assertEquals(
            ProviderSettingsTab.STATISTICS_AND_CHARTS,
            ytmEntries.first { it.capability == ProviderCapability.CHART_MOST_PLAYED }.tab,
        )
        assertEquals("YouTube Music", providerSettingsDisplayName(ytmEntries.first()))
        assertTrue(
            ytmEntries.first { it.capability == ProviderCapability.EDITORIAL_DISCOGRAPHY }
                .functionSettingsText().description.contains("Início e Explorar"),
        )
    }

    @Test
    fun operationRegistryAllowsPublicCatalogAndRejectsPlaybackAndLibrary() {
        assertTrue(YouTubeMusicOperationRegistry.allows(ProviderCapability.CATALOG_SEARCH, "/youtubei/v1/search"))
        assertTrue(
            YouTubeMusicOperationRegistry.allows(
                ProviderCapability.CATALOG_SEARCH,
                "/youtubei/v1/music/get_search_suggestions",
            ),
        )
        assertTrue(
            YouTubeMusicOperationRegistry.allows(
                ProviderCapability.EDITORIAL_DISCOGRAPHY,
                "/youtubei/v1/browse",
                YouTubeMusicBrowseIds.HOME,
            ),
        )
        assertTrue(
            YouTubeMusicOperationRegistry.allows(
                ProviderCapability.CHART_MOST_PLAYED,
                "/youtubei/v1/browse",
                YouTubeMusicBrowseIds.CHARTS,
            ),
        )
        // Wrong capability for charts
        assertFalse(
            YouTubeMusicOperationRegistry.allows(
                ProviderCapability.EDITORIAL_DISCOGRAPHY,
                "/youtubei/v1/browse",
                YouTubeMusicBrowseIds.CHARTS,
            ),
        )
        // Disallowed endpoints
        assertFalse(YouTubeMusicOperationRegistry.allows(ProviderCapability.AUDIO_PLAYBACK, "/youtubei/v1/player"))
        assertFalse(YouTubeMusicOperationRegistry.allows(ProviderCapability.EDITORIAL_DISCOGRAPHY, "/youtubei/v1/browse", "LM"))
        assertFalse(
            YouTubeMusicOperationRegistry.allows(
                ProviderCapability.EDITORIAL_DISCOGRAPHY,
                "/youtubei/v1/browse",
                "FEmusic_liked_videos",
            ),
        )
        assertFalse(
            YouTubeMusicOperationRegistry.allows(
                ProviderCapability.CATALOG_SEARCH,
                "/youtubei/v1/search?foo=bar",
            ),
        )
        assertFalse(
            YouTubeMusicOperationRegistry.allows(
                ProviderCapability.CATALOG_SEARCH,
                "/youtubei/v1/../player",
            ),
        )
    }

    @Test
    fun foundationValidatesScopedIdsArtworkAndCacheContract() {
        val parsed = YouTubeMusicScopedId.parse("youtube_music:br:album:MPREb_12345")
        assertEquals(YouTubeMusicScopedId("br", YouTubeMusicKind.ALBUM, "MPREb_12345"), parsed)
        assertNull(YouTubeMusicScopedId.parse("apple_music_web:br:album:12345"))
        assertNull(YouTubeMusicScopedId.parse("youtube_music:BR:album:MPREb_12345"))

        assertTrue(YouTubeMusicVideoFilter.isAllowedAudioTrack("MUSIC_VIDEO_TYPE_ATV"))
        assertTrue(YouTubeMusicVideoFilter.isExplicitlyVideo("MUSIC_VIDEO_TYPE_OMV"))
        assertTrue(YouTubeMusicVideoFilter.isExplicitlyVideo("MUSIC_VIDEO_TYPE_UGC"))

        assertEquals(
            "https://lh3.googleusercontent.com/abc=w600-h600-l90-rj",
            YouTubeMusicArtwork.sanitizeAndResize("https://lh3.googleusercontent.com/abc=w120-h120-l90-rj", 600),
        )
        assertNull(YouTubeMusicArtwork.sanitizeAndResize("https://i.ytimg.com/vi/abc/hqdefault.jpg"))
        assertNull(YouTubeMusicArtwork.sanitizeAndResize("http://lh3.googleusercontent.com/abc=w120-h120"))

        assertNotNull(
            YouTubeMusicCacheContract.key(
                ProviderCapability.CATALOG_SEARCH,
                br,
                YouTubeMusicOperationRegistry.SEARCH_PATH,
                mapOf("query" to "chico buarque"),
            ),
        )
        assertNull(
            YouTubeMusicCacheContract.key(
                ProviderCapability.CATALOG_SEARCH,
                br,
                YouTubeMusicOperationRegistry.SEARCH_PATH,
                mapOf("cookie" to "secret"),
            ),
        )
    }

    @Test
    fun parserFiltersMusicVideosFromSearchAndPreservesAudioMetadata() {
        val json = """
        {
          "contents": {
            "tabbedSearchResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "musicShelfRenderer": {
                          "contents": [
                            {
                              "musicResponsiveListItemRenderer": {
                                "playlistItemData": { "videoId": "song1" },
                                "overlay": {
                                  "musicItemThumbnailOverlayRenderer": {
                                    "content": {
                                      "musicPlayButtonRenderer": {
                                        "playNavigationEndpoint": {
                                          "watchEndpoint": {
                                            "videoId": "song1",
                                            "watchEndpointMusicSupportedConfigs": {
                                              "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }
                                },
                                "thumbnail": {
                                  "musicThumbnailRenderer": {
                                    "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/art=w120-h120-l90-rj", "width": 120 }] }
                                  }
                                },
                                "flexColumns": [
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Construção" }] } } },
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [
                                    { "text": "Chico Buarque", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCartist1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" } } } } },
                                    { "text": " • " },
                                    { "text": "Construção", "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_album1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" } } } } },
                                    { "text": " • 6:24" }
                                  ] } } }
                                ]
                              }
                            },
                            {
                              "musicResponsiveListItemRenderer": {
                                "playlistItemData": { "videoId": "video1" },
                                "overlay": {
                                  "musicItemThumbnailOverlayRenderer": {
                                    "content": {
                                      "musicPlayButtonRenderer": {
                                        "playNavigationEndpoint": {
                                          "watchEndpoint": {
                                            "videoId": "video1",
                                            "watchEndpointMusicSupportedConfigs": {
                                              "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" }
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }
                                },
                                "flexColumns": [
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Official Music Video" }] } } },
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Video • Chico Buarque • 6:30" }] } } }
                                ]
                              }
                            }
                          ],
                          "continuations": [{ "nextContinuationData": { "continuation": "tok-page-2" } }]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

        val page = YouTubeMusicParser.parseSearchPage(json, YouTubeMusicSearchFilter.SONGS, br, page = 1)
        assertEquals(1, page.items.size)
        assertEquals(1, page.filteredVideoCount)
        assertEquals("tok-page-2", page.nextCursor)
        assertTrue(page.hasMore)
        val song = page.items.single()
        assertEquals("song1", song.id)
        assertEquals("youtube_music:br:song:song1", song.scopedId)
        assertEquals("Chico Buarque", song.artists.single().name)
        assertEquals("UCartist1", song.artists.single().browseId)
        assertEquals("MPREb_album1", song.album?.browseId)
        assertEquals(384_000L, song.durationMs)
        assertEquals("https://lh3.googleusercontent.com/art=w600-h600-l90-rj", song.artworkUrl)
    }

    @Test
    fun parserHandlesSearchContinuationAndSuggestions() {
        val continuationJson = """
        {
          "continuationContents": {
            "musicShelfContinuation": {
              "contents": [{
                "musicResponsiveListItemRenderer": {
                  "playlistItemData": { "videoId": "song2" },
                  "flexColumns": [
                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Cálice" }] } } },
                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Chico Buarque • 4:01" }] } } }
                  ]
                }
              }]
            }
          }
        }
        """.trimIndent()
        val page = YouTubeMusicParser.parseSearchPage(continuationJson, YouTubeMusicSearchFilter.SONGS, br, page = 2)
        assertEquals(listOf("song2"), page.items.map { it.id })
        assertFalse(page.hasMore)

        val suggestionsJson = """
        {
          "contents": [{
            "searchSuggestionsSectionRenderer": {
              "contents": [
                { "searchSuggestionRenderer": { "suggestion": { "runs": [{ "text": "chico buarque" }] }, "navigationEndpoint": { "searchEndpoint": { "query": "chico buarque" } } } },
                { "searchSuggestionRenderer": { "suggestion": { "runs": [{ "text": "Chico Buarque" }] }, "navigationEndpoint": { "searchEndpoint": { "query": "chico buarque" } } } },
                { "searchSuggestionRenderer": { "suggestion": { "runs": [{ "text": "chico science" }] }, "navigationEndpoint": { "searchEndpoint": { "query": "chico science" } } } }
              ]
            }
          }]
        }
        """.trimIndent()
        val suggestions = YouTubeMusicParser.parseSearchSuggestions(suggestionsJson)
        assertEquals(listOf("chico buarque", "chico science"), suggestions.map { it.query })
    }

    @Test
    fun parserExcludesVideoChartsAndExtractsArtistDiscographyAndReleaseTypes() {
        assertEquals(YouTubeMusicReleaseType.LIVE, YouTubeMusicParser.classifyReleaseType("Ao vivo • 2024"))
        assertEquals(YouTubeMusicReleaseType.REMIX, YouTubeMusicParser.classifyReleaseType("Remix • 2025"))
        assertEquals(YouTubeMusicReleaseType.REISSUE, YouTubeMusicParser.classifyReleaseType("Remaster • 2020"))
        assertEquals(YouTubeMusicReleaseType.COMPILATION, YouTubeMusicParser.classifyReleaseType("Coletânea • 2019"))
        assertEquals(YouTubeMusicReleaseType.EP, YouTubeMusicParser.classifyReleaseType("EP • 2023"))
        assertEquals(YouTubeMusicReleaseType.SINGLE, YouTubeMusicParser.classifyReleaseType("Single • 2026"))
        assertEquals(YouTubeMusicReleaseType.ALBUM, YouTubeMusicParser.classifyReleaseType("Álbum • 2021"))
        assertEquals(YouTubeMusicReleaseType.UNKNOWN, YouTubeMusicParser.classifyReleaseType("Playlist • 2021"))

        val chartsJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicCarouselShelfRenderer": {
                            "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Top music videos" }] } } },
                            "contents": [{ "musicTwoRowItemRenderer": { "title": { "runs": [{ "text": "Clip" }] }, "navigationEndpoint": { "watchEndpoint": { "videoId": "vid1" } } } }]
                          }
                        },
                        {
                          "musicCarouselShelfRenderer": {
                            "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Top songs Brazil" }] } } },
                            "contents": [{ "musicTwoRowItemRenderer": { "title": { "runs": [{ "text": "Track 1" }] }, "navigationEndpoint": { "watchEndpoint": { "videoId": "aud1", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } } } }]
                          }
                        }
                      ]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()
        val charts = YouTubeMusicParser.parseChartsPage(chartsJson, br)
        assertEquals(listOf("Top songs Brazil"), charts.map { it.title })

        val artistJson = """
        {
          "header": { "musicImmersiveHeaderRenderer": { "title": { "runs": [{ "text": "Tim Maia" }] } } },
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "musicCarouselShelfRenderer": {
                          "header": {
                            "musicCarouselShelfBasicHeaderRenderer": {
                              "title": { "runs": [{ "text": "Albums" }] },
                              "moreContentButton": {
                                "buttonRenderer": {
                                  "navigationEndpoint": {
                                    "browseEndpoint": { "browseId": "MPADUCtim", "params": "ggMIegYIAhoCAQI" }
                                  }
                                }
                              }
                            }
                          },
                          "contents": [{
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [{ "text": "Racional" }] },
                              "subtitle": { "runs": [{ "text": "Álbum • 1975" }] },
                              "navigationEndpoint": {
                                "browseEndpoint": {
                                  "browseId": "MPREb_racional",
                                  "browseEndpointContextSupportedConfigs": {
                                    "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" }
                                  }
                                }
                              }
                            }
                          }]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()
        val artist = YouTubeMusicParser.parseArtistPage(artistJson, "UCtim", br)
        assertEquals("Tim Maia", artist.name)
        assertEquals(1, artist.albums.size)
        assertEquals(YouTubeMusicReleaseType.ALBUM, artist.albums.single().releaseType)
        assertEquals(YouTubeMusicBrowseLink("MPADUCtim", "ggMIegYIAhoCAQI"), artist.allAlbumsLink)
    }

    @Test fun modernTwoColumnAlbumUsesSecondaryTracklistAndFixedDuration() {
        val modern = """
        {
          "contents":{"twoColumnBrowseResultsRenderer":{
            "tabs":[{"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[
              {"musicResponsiveHeaderRenderer":{
                "title":{"runs":[{"text":"First Album"}]},
                "subtitle":{"runs":[{"text":"Album • 2025"}]},
                "straplineTextOne":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCartist","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}]}
              }},
              {"musicCarouselShelfRenderer":{"contents":[{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Unrelated recommendation"}]}}}]}}
            ]}}}}],
            "secondaryContents":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[
              {"musicResponsiveListItemRenderer":{
                "playlistItemData":{"videoId":"aud1"},
                "flexColumns":[
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Track 1","navigationEndpoint":{"watchEndpoint":{"videoId":"aud1","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}}}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCartist"}}}]}}}
                ],
                "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:21"}]}}}]
              }},
              {"musicResponsiveListItemRenderer":{
                "playlistItemData":{"videoId":"video1"},
                "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Video","navigationEndpoint":{"watchEndpoint":{"videoId":"video1","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}}}]}}}],
                "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:22"}]}}}]
              }}
            ]}}]}}
          }}
        }
        """.trimIndent()
        val page=YouTubeMusicParser.parseCollectionPage(modern,YouTubeMusicKind.ALBUM,"MPREb_album1",br)
        assertEquals("First Album",page.title)
        assertEquals(2025,page.releaseYear)
        assertEquals("UCartist",page.artists.single().browseId)
        assertEquals(2,page.rawPositionCount)
        assertEquals(1,page.filteredVideoCount)
        val song=page.tracks.single()
        assertEquals("aud1",song.id)
        assertEquals(201_000L,song.durationMs)
        assertEquals("MUSIC_VIDEO_TYPE_ATV",song.musicVideoType)
        assertEquals("UCartist",song.artists.single().browseId)
        assertEquals("MPREb_album1",song.album?.browseId)
        val contradictory=modern.replace("\"text\":\"Artist\",\"navigationEndpoint\":{\"browseEndpoint\":{\"browseId\":\"UCartist\"}}","\"text\":\"Artist • 3:23\",\"navigationEndpoint\":{\"browseEndpoint\":{\"browseId\":\"UCartist\"}}")
        val conflict=YouTubeMusicParser.parseCollectionPage(contradictory,YouTubeMusicKind.ALBUM,"MPREb_album1",br)
        assertNull(conflict.tracks.single().durationMs)
        val unrelated=modern.replace("\"secondaryContents\"","\"unrelatedContents\"")
        assertTrue(runCatching{YouTubeMusicParser.parseCollectionPage(unrelated,YouTubeMusicKind.ALBUM,"MPREb_album1",br)}.exceptionOrNull() is YouTubeMusicProtocolException)
    }

    @Test(expected = YouTubeMusicProtocolException::class)
    fun parserRejectsMalformedJson() {
        YouTubeMusicParser.parseSearchPage("{not-json", YouTubeMusicSearchFilter.SONGS, br, page = 1)
    }

    @Test
    fun gatewayCoalescesConcurrentRequestsCachesAndRespectsGate() = runTest {
        val gate = openGate()
        val calls = AtomicInteger(0)
        val transport = YouTubeMusicTransport(
            exchange = { _, _, _, _ ->
                calls.incrementAndGet()
                delay(20)
                YouTubeMusicHttpResponse(
                    200,
                    """{"contents":{"sectionListRenderer":{"contents":[{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Destaques"}]}}},"contents":[{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Álbum BR"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_br1","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}}]}}]}}}""",
                )
            },
            guardedTransport = RateLimitedProviderTransport { gate },
            minSpacingMs = 0L,
            sleeper = {},
        )
        val gateway = YouTubeMusicCatalogGateway(transport, gate, br)

        val concurrent = (1..3).map {
            async { gateway.home(br) }
        }.awaitAll()
        assertEquals(1, calls.get())
        assertTrue(concurrent.all { it is ProviderCallResult.Success })

        // Cache hit
        val cached = gateway.home(br)
        assertEquals(1, calls.get())
        assertTrue(cached is ProviderCallResult.Success)
        val outcome = (cached as ProviderCallResult.Success).value.outcome as YouTubeMusicOutcome.Complete
        assertEquals("Destaques", outcome.value.shelves.single().title)

        // Disabled gate denies without calling network
        val deniedGate = openGate(enabled = false)
        val deniedGateway = YouTubeMusicCatalogGateway(
            YouTubeMusicTransport(
                exchange = { _, _, _, _ -> error("must not call network") },
                guardedTransport = RateLimitedProviderTransport { deniedGate },
            ),
            deniedGate,
            br,
        )
        assertEquals(ProviderCallResult.Denied, deniedGateway.home(br))
    }

    @Test
    fun transportEnforces429CooldownAndNoAuthHeaders() = runTest {
        var now = 1_000L
        val calls = AtomicInteger(0)
        val capturedHeaders = mutableListOf<Map<String, String>>()
        val gate = openGate()
        val transport = YouTubeMusicTransport(
            exchange = { _, _, headers, _ ->
                calls.incrementAndGet()
                capturedHeaders += headers
                YouTubeMusicHttpResponse(429, "{}", mapOf("Retry-After" to "10"))
            },
            guardedTransport = RateLimitedProviderTransport { gate },
            minSpacingMs = 0L,
            clockMs = { now },
            sleeper = {},
        )
        val gateway = YouTubeMusicCatalogGateway(transport, gate, br, clockMs = { now })

        val first = gateway.search(YouTubeMusicSearchFilter.ARTISTS, "gilberto gil", br)
        assertTrue(first is ProviderCallResult.Failed)
        assertTrue((first as ProviderCallResult.Failed).cause is YouTubeMusicHttpException)
        assertFalse(capturedHeaders.single().keys.any { it.equals("Cookie", ignoreCase = true) || it.equals("Authorization", ignoreCase = true) })

        // Second request within cooldown fails fast without hitting exchange
        now += 1_000L
        val second = gateway.search(YouTubeMusicSearchFilter.ARTISTS, "caetano veloso", br)
        assertTrue(second is ProviderCallResult.Failed)
        assertEquals(1, calls.get())
    }

    @Test
    fun searchAdapterIntegratesWithCatalogSearchAdapterReader() = runTest {
        val gate = openGate()
        val transport = YouTubeMusicTransport(
            exchange = { _, _, _, _ ->
                YouTubeMusicHttpResponse(
                    200,
                    """
                    {
                      "contents": {
                        "musicShelfRenderer": {
                          "contents": [{
                            "musicResponsiveListItemRenderer": {
                              "navigationEndpoint": {
                                "browseEndpoint": {
                                  "browseId": "UCdjavan",
                                  "browseEndpointContextSupportedConfigs": {
                                    "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                  }
                                }
                              },
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Djavan" }] } } },
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }] } } }
                              ]
                            }
                          }],
                          "continuations": [{ "nextContinuationData": { "continuation": "page2-token" } }]
                        }
                      }
                    }
                    """.trimIndent(),
                )
            },
            guardedTransport = RateLimitedProviderTransport { gate },
            minSpacingMs = 0L,
            sleeper = {},
        )
        val adapter = YouTubeMusicSearchAdapter(YouTubeMusicCatalogGateway(transport, gate, br))
        val reader = CatalogSearchAdapterReader(gate, listOf(adapter))

        assertEquals(listOf(key), reader.ordered(CatalogSearchKind.ARTIST))
        val result = reader.read(key, CatalogSearchRequest(CatalogSearchKind.ARTIST, "djavan", storefront = "br"))
        assertTrue(result is ProviderCallResult.Success)
        val page = (result as ProviderCallResult.Success).value
        assertEquals(key, page.provider)
        assertEquals("UCdjavan", page.items.single().identity.nativeId)
        assertEquals("br", page.items.single().identity.storefront)
        assertTrue(page.hasMore)

        // Foreign continuation rejected
        val foreign = CatalogSearchContinuation(
            provider = BuiltInProviderKeys.APPLE_MUSIC_WEB,
            kind = CatalogSearchKind.ARTIST,
            query = "djavan",
            storefront = "br",
            page = 2,
            limit = 25,
            token = "tok",
        )
        val rejected = reader.read(
            key,
            CatalogSearchRequest(CatalogSearchKind.ARTIST, "djavan", storefront = "br", page = 2, continuation = foreign),
        )
        assertTrue(rejected is ProviderCallResult.Failed)
    }

    @Test
    fun parserExtractsWatchPlaylistTabsAndExcludesOmv() {
        val json = """
        {
          "contents": {
            "singleColumnMusicWatchNextResultsRenderer": {
              "tabbedRenderer": {
                "watchNextTabbedResultsRenderer": {
                  "tabs": [
                    { "tabRenderer": { "title": "Up next" } },
                    { "tabRenderer": { "title": "Letras", "endpoint": { "browseEndpoint": { "browseId": "MPLYt_123" } } } },
                    { "tabRenderer": { "title": "Relacionadas", "endpoint": { "browseEndpoint": { "browseId": "MPTRt_456" } } } }
                  ]
                }
              }
            }
          },
          "playlistPanelRenderer": {
            "contents": [
              {
                "playlistPanelVideoRenderer": {
                  "videoId": "atv1",
                  "title": { "runs": [{ "text": "Flor de Lis" }] },
                  "lengthText": { "runs": [{ "text": "3:42" }] },
                  "navigationEndpoint": {
                    "watchEndpoint": {
                      "videoId": "atv1",
                      "watchEndpointMusicSupportedConfigs": {
                        "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
                      }
                    }
                  }
                }
              },
              {
                "playlistPanelVideoRenderer": {
                  "videoId": "omv1",
                  "title": { "runs": [{ "text": "Clipe" }] },
                  "navigationEndpoint": {
                    "watchEndpoint": {
                      "videoId": "omv1",
                      "watchEndpointMusicSupportedConfigs": {
                        "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" }
                      }
                    }
                  }
                }
              }
            ]
          }
        }
        """.trimIndent()
        val watch = YouTubeMusicParser.parseWatchPlaylist(json, "RDAMVMatv1", "atv1", br)
        assertEquals(listOf("atv1"), watch.tracks.map { it.id })
        assertEquals(1, watch.filteredVideoCount)
        assertEquals(222_000L, watch.tracks.single().durationMs)
        assertEquals("MPLYt_123", watch.lyricsBrowseId)
        assertEquals("MPTRt_456", watch.relatedBrowseId)
    }
    @Test fun editorialContributionsUseOnlyExactGenreCategoryAndTypedNativeCards(){
        val matching=YouTubeMusicMoodCategory("Gêneros","K-pop","exact")
        val unrelated=YouTubeMusicMoodCategory("Atividades","K-pop","wrong")
        val broader=YouTubeMusicMoodCategory("Gêneros","Pop","broad")
        assertEquals(matching,com.music.aria.ui.ariaYtmGenreCategory("k-pop","K-pop",listOf(matching,unrelated,broader)))
        assertNull(com.music.aria.ui.ariaYtmGenreCategory("k-pop","K-pop",listOf(matching,matching.copy(params="ambiguous"))))
        assertNull(com.music.aria.ui.ariaYtmGenreCategory("progressive metal","Progressive Metal",listOf(broader,unrelated)))
        val a=YouTubeMusicItem(YouTubeMusicKind.ALBUM,"MPREb_album1","br","Album")
        val wrong=a.copy(market="us")
        val song=YouTubeMusicItem(YouTubeMusicKind.SONG,"songid12345","br","Song")
        val playlist=YouTubeMusicItem(YouTubeMusicKind.PLAYLIST,"VLPLnative123","br","Playlist")
        val shelf=YouTubeMusicShelf("Ignored source label",listOf(a,wrong,song,playlist,a))
        val home=com.music.aria.ui.ariaYtmEditorialCards(true,listOf(shelf))
        assertEquals(listOf(a.scopedId),home.map{it.browseId})
        val genre=com.music.aria.ui.ariaYtmEditorialCards(false,listOf(shelf))
        assertEquals(listOf(playlist.scopedId),genre.map{it.browseId})
    }

}
