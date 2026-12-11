# MusicBrainz shard → dynamic compositor boundary

Research-only integration contract for the dynamic-catalog work in PR #244. This note records the intended boundary; it does not authorize a production call site.

## Evidence semantics

- The compact shard is a MusicBrainz recording-tag community signal. Its snapshot net votes define the signed rank tiers; ties are preserved.
- The bounded live adapter revalidates the exact recording MBID, ordered artist MBIDs, current positive exact tag, non-video status, a safe streaming title, and an official release with a matching recording in a positive-position audio track. WS/2 exposes ordinary audio tracks separately from pregap and data-tracks; a non-existent isDataTrack field is not a prerequisite. The independent SQL predicate excludes zero-position/pregap and is_data_track=true rows. An incomplete or malformed track list cannot prove absence.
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

The Python/Kotlin manifest, floor, shard reader and bounded lookup are experimental. The pure UI projection and distinct route/generation/descriptor session have deterministic unit coverage. The experimental durable bundle installer validates and stores the full authenticated bundle before committing the floor; it reauthenticates the current digest after reopen without fallback. Isolated scope CI #47426641951 and durable bundle CI #47427994824 passed. The additional multi-shard and post-package floor-failure regressions are not yet homologated.

The existing byte-oriented admission and signed resolution APIs are research-only and must not advance a production floor independently of the installer. A production consumer must select the installed current bundle, verify the selected descriptor, bind the current permission lease and route generation, and recheck both after live lookup and before action. Android no-backup storage, enrollment/key lifecycle, bounded orphan cleanup and actual ViewModel/provider-policy wiring are outstanding. No Home/Explore production call site, playback grant or PR #244/MAIN promotion exists.
