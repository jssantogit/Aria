# Spotify discovery for Android

The optional provider is available under **Fornecedores → Catálogo → Spotify no catálogo**. The existing Spotify library entry remains a convenient explicit route. The master switch defaults off; individual surface and capability switches control Home, Explore, genre discovery, confirmed search, native artist/album pages, track actions, recommendations, charts, editorial selections, related entities, credits, concerts, profiles, podcasts and artwork. No playback, audio/video fetching, index-wide ingestion, or change to existing providers is introduced.

## Capability map

| Context | Input | Result |
| --- | --- | --- |
| Public | Spotify URI or open.spotify.com link | Metadata preview of a track, album, artist, playlist, show or episode |
| Public | Three chart playlists and one editorial selection | Stable playlist destinations with source order |
| Account | Search term | Six independent groups for tracks, artists, albums, playlists, shows and episodes |
| Account | Artist | Pick, latest and popular releases, top tracks, albums, singles, compilations, appearances, curated and featuring playlists, discovery playlists, related artists, shows, biography, cities and statistics where present |
| Account | Artist actions | Discography by release groups, dedicated related artists, concerts |
| Account | Track | Album, artists, duration, explicit rating, play count, credits and recommendations seeded by this track |
| Account | Album | Tracks, artists, date precision, label, editions, other albums |
| Account | Playlist | Ordered positions, duplicates, owner and public profile where available |
| Account | Show or episode | Show metadata, topics, rating, episodes and parent show |
| Account | Artwork with a valid image identifier | Source palette |

The guest path reads the public entity block only and never supplies a continuation for a preview. A show can point to a featured episode. Only an explicit parent identity is accepted in that case. The signed-in path uses the existing Android session and fixed request destinations. No background catalog crawling or account storage is added.

## Engineering boundaries

- Metadata is retained in the discovery back stack for at most 16 destinations. Returning to a page restores its list state. Authentication changes dispose the stack.
- An ID includes its entity type. Do not translate it to an Aria RecordingId based on artist and title. A playlist occurrence has a raw position and may have a UID. A repeated song at a different occurrence is intentional.
- The next request advances by raw source rows. Discography rows can each contain multiple albums. Failed requests leave the prior page intact. A changed revision, mismatched request or repeated playlist occurrence invalidates the append.
- Artist deduplication preserves compatible metadata across exact identities. A track-based recommendation does not imply a genre assignment. The display language is not proof of geographic availability.
- Three concurrent reads are allowed. Batch output follows input order and reports failures per item. Calls do not fetch audio, video, lyrics or transcripts.
- Contracts adapted from [SpotifyScraper 3.9.2](https://github.com/AliAkhtari78/SpotifyScraper/tree/9cbf05aa4963bac3684bb941270dcb62fc851ab7). See [upstream notice](../third_party/SpotifyScraper/LICENSE). Replay samples in app/src/test/resources/spotify-discovery are structural subsets of upstream fixtures. Arrays are shortened and identities, names and images are replaced.

## Reproduction

Run the Android Spotify tests with JDK 17 and the Android SDK configured.

```sh
./gradlew -Pbitchord.bundleWear=false :app:testDevDebugUnitTest --tests '*Spotify*'
```

The metadata smoke is opt-in. It uses fixed public destinations and logs only kinds, counts and the presence of image models. It does not validate account operations or image rendering.

```sh
ARIA_SPOTIFY_METADATA_PROBE=1 ./gradlew -Pbitchord.bundleWear=false :app:testDevDebugUnitTest --rerun --tests '*SpotifyDiscoveryPublicTest.liveMetadata'
```

For Android device validation, compare signed-out and signed-in views. Open a chart, scroll a long playlist across 100 positions, return from a track, inspect a related album and verify an artist's discography. Check back navigation, cover rendering, an expired session and cancellation when leaving a page. Confirm that no preview is described as a complete collection. Run the same test with one type unavailable in search. Avoid publishing raw payloads, search terms or account information.

## Native composition contracts (27 Dec)

- Global chart and editorial selections are distinct; Explore lists only resolved playlist identities. Native Home remains independent and subgenre navigation stays last. Provider-neutral shelf labels and typed native list/grid rendering are used; distinct source contexts retain their exact action routes.
- Each horizontal preview and expanded section exposes up to 20 items, preserving ordered playlist occurrences. Section expansion retains the actual query, section, buffered response and continuation; a scroll reveals the next window. Search result kinds remain separate and disabled podcasts cannot leak through links or detail routes.
- An artist/album name from another provider is only a candidate, never proof of identity. An exact Spotify route exposes typed details and discography. Track candidates require a unique normalized title, credit and concordant duration before a metadata recommendation. No automatic cross-provider playback or artwork reassignment.
- Tests verify disabled surfaces, exact typed actions, source window, no fabricated chart destinations, podcast/credit/concert/profile controls, and separation of native name candidates from exact identities. Physical device and real signed-in session validation remain separate.

## Explicit catalogue identity bridge

Visible canonical MusicBrainz artist, exact release and recording pages can resolve a unique active forward streaming URL to the corresponding typed Spotify ID, using the existing MusicBrainz identity authorization. A native Apple artist first resolves its explicit artist URL to MusicBrainz and then that same artist's Spotify relation. Ambiguous/malformed/ended links and release-group-to-edition guesses are rejected. Exact source links bypass text search; unmatched entities remain contextual candidates. Verified links are cached for six hours within the same provider-policy revision; revocation prevents publication. [Artist free streaming](https://musicbrainz.org/relationship/769085a1-c2f7-4c24-a532-2375a77693bd), [release free streaming](https://musicbrainz.org/relationship/08445ccf-7b99-4438-9f9a-fb9ac18099ee), [recording free streaming](https://musicbrainz.org/relationship/7e41ef12-a124-4324-afdb-fdbae687a89c).
