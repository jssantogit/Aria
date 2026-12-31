# Aria Index V2 — catalog depth study (2026-12-22)

Goal: increase browseable content (artists, albums, singles/EPs, tracks and meaningful shelves), especially new genres and nested styles. Artwork is enrichment, not membership.

## Existing constraints (code audit)
- Signed recording-tag projection is recording-centric; it does not index independent artist and release-group tag membership.
- Installed lookup is bounded and depends on live release hydration. Sparse sections can reflect lookup budgets and transient availability rather than actual catalog scarcity.
- Genre dispatch uses success/miss at the source surface level. A nonempty result can prevent a later provider from contributing missing editorial roles. AMS supplement also requires a supported native landing.
- Artist membership and popularity must remain different: tag votes are evidence, not listening counts.

## Staged experiment
1. Measure exact positive tag rows separately for artist, release group and recording per static editorial route, using verified MusicBrainz derived dump. Keep strong-vote counts separate. This is a capacity study, not an eligibility claim. Report missing tags instead of inferring equivalence.
2. Join artist credits, release groups, official/eligible release membership, dates, recording/release MBIDs and ISRCs in an offline projection. Include direct vs inferred membership provenance; never make every release from a multi-genre artist a genre match. Expand dynamic official taxonomy separately.
3. Compare direct membership, release-group propagation, and artist-credit-assisted candidates in a stratified test (progressive/thrash metal, djent, V-pop, R&B, classical, ambient and controls). Measure distinct entities, identity/AMS match precision, eligible releases, duplicate rate and coverage by shelf. Publish only compliant data.
4. Evaluate ListenBrainz data and other licensed sources for ranking/metadata; use AMS as storefront-specific enrichment and availability evidence, not as the sole taxonomy. Distinguish explicitly verified matches, ambiguous matches and misses.
5. Prototype separate versioned index in parallel, retaining signed V1 compatibility and provider settings. Build shelves independently by entity type and evidence, with local cached results and progressive enrichment, no per-item blocking network. Do not label votes as popularity or fabricate releases.

Release gate: no merge until measured coverage and identity quality improve for priority styles, with bounded latency, size and regression checks. Image order for entry cards remains artist > album > track > gradient. CAA excluded from this work. This branch does not publish an index or APK.
