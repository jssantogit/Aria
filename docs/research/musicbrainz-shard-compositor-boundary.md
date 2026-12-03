# MusicBrainz shard → dynamic compositor boundary

Research-only integration contract for the dynamic-catalog work in PR #244. This note records the intended boundary; it does not authorize a production call site.

## Evidence semantics

- The compact shard is a MusicBrainz recording-tag community signal. Its snapshot net votes define the signed rank tiers; ties are preserved.
- The bounded live adapter revalidates the exact recording MBID, ordered artist MBIDs, current positive exact tag, non-video status, a safe streaming title, and an official release whose matching track explicitly has WS/2 \`isDataTrack=false\`.
- Current vote counts are reported separately from snapshot votes. They do not silently reorder the signed snapshot tier.
- Last.fm tag.getTopTracks rank remains a separate tag-association signal. ListenBrainz listeners/listens remain popularity. Do not coerce MusicBrainz vote counts into either metric or reuse a Last.fm rank field.

## Existing UI seam

PR #244 already composes GENRE_COMMUNITY_SONGS from GenreDiscoveryCard / CanonicalCatalogSearchRow and preserves the canonical catalog:RECORDING:<MBID> route. musicBrainzShardGenreDiscoveryRows is a pure projection bridge from MusicBrainzShardResolution to canonical recording rows. It preserves resolver order, drops unauthorized/stale results and grants neither artwork nor playback.

The pure musicBrainzShardCommunityShelf adapter now maps those rows into the existing GENRE_COMMUNITY_SONGS role, filters already-visible recording MBIDs/routes and caps at 12 while preserving the signed resolver order. It deliberately skips the generic text-credit diversity pass: the shard resolver already performs identity-based diversity within vote tiers, and a second presentation pass could reorder those tiers. The session overload additionally requires the caller's current persisted floor, authorization and wall-clock freshness; a completed but superseded session cannot project rows. The completed session now records its completion epoch. Projection checks the persisted manifest floor and authorization again, but uses two independent clocks: a dump-snapshot age (the bulk dataset may be several days old) and a short live-proof age (the exact recording/tag/audio observation expires much sooner). A stale live proof cannot remain visible merely because its signed dump is still within the snapshot window. These helpers have deterministic tests but no production caller. The adapter is intended to replace only the MusicBrainz candidate input after the ViewModel session and permission contract are implemented.

## Required runtime integration gates

1. Add a distinct MusicBrainzIndexGenreDiscoverySession; do not store the index result in LastFmGenreDiscoverySnapshot or share its rank semantics.
2. Bind the session to the exact native genre route, canonical taxonomy tag/MBID, request generation, current persisted manifest floor and MusicBrainz authorization lease.
3. Use a dedicated MusicBrainz community-index capability or an explicitly reviewed provider-policy mapping. Revalidation requests still require the existing MusicBrainz CATALOG_SEARCH capability and shared rate limiter.
4. Recheck authorization, route, generation, manifest floor, shard freshness and candidate identity after every suspend/network boundary and again when a card action is selected.
5. Build a canonical recording row only from the revalidated live title and artist-credit display. Keep the recording MBID and ordered artist MBIDs; never match by title alone.
6. A MusicBrainz recording hit is metadata, not a playable asset. Resolve a provider-owned MediaAsset before play/queue actions. Cover Art Archive lookup is optional and must independently validate a typed image; an official audio release is not a cover grant.
7. Preserve source-specific ranking in the compositor. If MusicBrainz shard votes, Last.fm tag rank and ListenBrainz popularity are combined, calibrate them as separate evidence channels rather than pretending their units are comparable.

## Current status

The Python/Kotlin manifest, floor, shard reader and bounded lookup are experimental. The pure UI projection has deterministic unit coverage. No ViewModel state, provider-policy wiring, Home/Explore call site, playback route, persistent shard storage, or PR #244/MAIN promotion is implemented. The full bundle verifier checks in-memory bytes only; crash-safe persistent installation remains a separate transaction.
