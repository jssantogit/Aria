# Spotify discovery for Android

The entry point is **Spotify → Descobrir no Spotify**. This branch adds metadata browsing to the existing library. It leaves the default editorial selection, playback, Home, genre feeds and signed Aria Index unchanged.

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
