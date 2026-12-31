# Aria Index — consolidation first, depth second, paginated consumption third

User decision 25 Dec 2026: one precomputed global index instead of a small sidecar per source. The active provider complements recent material; regional availability is not genre identity. Existing production baseline is pinned and untouched until compatibility and smoke validation.

## Phase 1 — unify existing evidence without sampling again

The workflow `aria-index-unified.yml` authenticates the existing source database/manifest/editorial seed, recording review queue, all provider hints, all verified BR observations, current artwork identity asset and signed baseline generation. `aria-index-unified-candidate` contains one SQLite database, not a directory of mismatched independently consumed source files. Existing source registry, 92 source entries (including explicitly pending sources), typed identity edges/collisions, native VocaDB claims, bridge evidence, and original editorial receipt remain intact. All existing review candidates and provider pairs become queryable in the same DB; no 12/16-row app caps and no further sampling in the consolidation. Artwork hints retain their own role, never imply album genre or availability.

- `catalog_mbid_entity`: union of typed MB identities; source-native IDs remain in the existing source tables.
- `catalog_recording_genre`: signed baseline rows vs per-source review candidates, explicitly different status. Review counts are not production grants. Multiple sources can refer to the same recording.
- `signed_recording_credit` (full credit order), `recording_metadata`, `artist_metadata`, `artist_context`, `recording_isrc`, `recording_provider_hint`, `verified_provider`, `artwork_identity`: typed factual joins; provider verification is not playback.
- Sources that do not have usable evidence remain visible in the registry, not counted as integrated records. Current review queue itself was bounded; this phase does not pretend to be a full census of recordings.

## RYM taxonomy

Use public Wikidata CC0 [P9173](https://www.wikidata.org/wiki/Property:P9173) and [P8052](https://www.wikidata.org/wiki/Property:P8052) crosslinks with named QIDs; [P279](https://www.wikidata.org/wiki/Property:P279) relationships are Wikidata hierarchy evidence only. Preserve unmapped concepts and conflicts for later review. Exact unambiguous genre IDs can bridge signed MB genres; no name similarity as proof, no inherited track membership, no direct RYM scraping. The RYM-native hierarchy and catalog are not licensed exports obtained by this method. Registry maintains direct-source pending states.

## Phase 2 — enrich the single database

Rebuild from the authenticated MusicBrainz snapshot rather than repeatedly projecting the sampled queue. Use all eligible positive direct recording/official-release-group evidence with observed contradictory genres excluded or quarantined; add release groups and discography links, complete typed credits, independent artist contextual evidence, exact provider identity/availability in batches where supported. Include eligible recordings with no Apple ID as metadata, not as unverified provider matches. No genre inheritance from artist affiliation alone. Audit by genre: distinct artists, recording/album coverage, source coverage, unmatched and ambiguous identities, and age of data. Retain no arbitrary per-route cap at database layer. Large disk and query-budget constraints must be measured instead of hidden in samples. This phase requires separate CI and no release until validated.

## Phase 3 — serve catalogue pages

Expose one versioned, authenticated index query contract, with stable per-genre/per-entity-type cursor and deterministic ordering, page sizes bounded for UI, dedup by typed identity and independent refresh cursors. Support initial shelf preview and complete paginated grid; no giant downloads/queries per view, no per-source runtime fanout. Merge the active provider's recent validated releases and metadata without displacing the indexed catalogue or treating storefront as identity; explicitly preserve provider ownership for playback. Evaluate actual deployment/transport against existing private distribution, no public publication or secret embedded in APK. The existing production workflow has a 14-day signed freshness policy and checks twice weekly (Mon/Thu 05:17 UTC); actual publishing is gate-dependent. Confirm unified refresh independently before rollout.
