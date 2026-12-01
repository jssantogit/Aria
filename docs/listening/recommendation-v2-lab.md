# Recommendation V2 — Aria Lab

Status: approved direction; implementation in a single dedicated draft PR.
Baseline: main at 35e7a07e1bdef1a717df8680252b15bf992a9057. Catalog dynamic PR #244 is independent; no dependency on its unmerged commits.

## Boundaries

- Keep the existing Kotlin LibraryRecommendationPipeline and PersonalRanker as the reference; do not change their scores until a reproducible evaluation exists.
- Android is the only product platform. The lab is a test/CI harness, not an app, service, or alternate production recommender.
- Existing Recording identity, catalog availability, listening events, explicit ratings, provider grants and diagnostics remain authoritative.
- Use synthetic events through the actual Listening ingestion and rating APIs in isolated stores; never insert them into real user data or send scrobbles.
- An external candidate is not a playable MediaAsset. Discovery does not grant playback or acquisition permission.
- Model features and scores must retain provenance, version, time cutoff and unknown-versus-negative semantics. Revoked external evidence must not continue to influence the model.
- Explicit user preference remains independently inspectable; learned preferences must not rewrite explicit ratings.

## Initial baseline findings

The current LibraryRecommendationPipeline has availability, personal ranking, session, artist diversity, controlled exploration and final limit. Its ranker reads rating, summary and recent events individually per candidate; batch/snapshot optimization should be benchmarked before changing runtime. Current clock seams allow virtual-time testing. Existing integration tests exercise actual Room stores.

## Delivery order

1. Isolated virtual-clock fixture and baseline replay; deterministic synthetic metrics with independently specified relevance labels.
2. Freeze reference results and add seeded profile families, time splits, replay, longitudinal closed-loop simulation and negative controls.
3. Measure catalog size and feature-read latency/memory; develop versioned bulk feature snapshots without changing the reference ordering.
4. Compare content/metadata/audio representations and taste clusters; retain an explicit no-feature fallback. Encoder and index selection require evidence, resource and license review.
5. Provider-neutral candidate generation, library and discovery modes; integrate approved catalog contracts without coupling to a specific provider.
6. Compare candidate rankers and adaptive policies; preserve baseline and report per-profile regressions, coverage and uncertainty.
7. Live authorized provider probes, frozen replay artifacts and Android integration; no live signal required for deterministic CI.

## Evaluation policy

Separate simulation truth (hidden from the engine), observed events, candidate eligibility and recommendations. Advance virtual time monotonically. No future events; no overlap of calibration/validation/test seeds or chronological windows. Record seed, scenario, policy, cutoff, corpus and code revision. Do not use held-out outcomes to tune. Keep deterministic contracts blocking; stochastic metrics require predeclared thresholds and repeated seeds. Report Precision@K, Recall@K and NDCG@K, coverage, diversity, novelty, negative exposure, adaptation latency and resource use as applicable. Simulated outcomes are not real-user quality; live data validates provider integration, not satisfaction. Human acceptance remains separate.

No production ranking change, new dependency, external model, or new CI workflow is introduced by the first baseline test slice. Existing Android unit-test CI is the initial gate; a dedicated workflow can be added after inspecting existing workflow/build conventions.

## Native ratings in simulation

Explicit star actions are first-class observed evidence. Exercise three participation modes (none, sparse, active) using the real RoomRecordingRatingStore, not a separate simulated preference store. The synthetic user's deliberate decision uses a separate seeded stream and durable utility, not the recommendation score or an automatic conversion of playback completion. Values use half-star increments; no action is distinct from an explicit clear and from a neutral 3.0. Preserve rating change history (including 5.0 to 4.5 during saturation), timestamps and canonical RecordingId. The feedback arrives only after the associated observable interaction, and must never expose future actions to a policy. Ranking cannot change explicit rating or history. Evaluate explicit versus implicit and contradictory evidence separately; no claim of real user calibration from the synthetic assumptions.

The initial simulation covers recording ratings. Extend to native artist/album explicit and inferred ratings after auditing their current contracts; keep inference coverage and confidence distinct, and do not duplicate track evidence through aggregates. Compare the same seeded policy with and without rating participation, and later evaluate whether learned ranking improves without eroding explicit preference authority.

## Paired baseline experiments

LabRoomBaselineArm creates one independent in-memory Catalog and Listening database per experimental arm, seeds canonical recording IDs and artist credits only, then replays append-only observations and native rating actions using a monotonic virtual clock. It rejects history rewrites, future terminal events, future ratings and eligibility drift before ingestion. No hidden style labels or oracle utility enter the production pipeline. The ranked result must cover each eligible Recording exactly once; explicit rating history must remain unchanged by ranking. Close both databases after each arm, including failure paths.

Compare the existing production engine with a fresh instance of itself as a reproducibility control, and with a deliberately simple explicit-stars-only policy as a reference. Report paired results without imposing that production must win. Synthetic experiments still do not prove real-user preference. The initial comparison uses isolated 48-recording catalogs and eight post-warmup decisions; larger matrices and performance gates follow after compilation.

## Experiment matrix and reporting

The initial matrix crosses all five profiles with NONE/SPARSE/ACTIVE native rating participation. A bounded JVM control test evaluates three validation seeds (45 pairs, eight decisions per arm, 720 decisions total); an isolated Room smoke evaluates one separate validation seed (15 pairs, two decisions per arm, 60 decisions total). These are planned executions, not measured outcomes. Each complete matrix has an explicit seed split and key set, rejects missing, duplicate and foreign rows, exports paired CSV and preserves undefined metrics. Report per-profile/rating-mode mean and worst NDCG delta, wins/ties/losses, coverage, completion/skip deltas, abstentions and rating action counts. Do not combine cells into an apparent universal win or tune on holdout. The production smoke compares the current pipeline to the stars-only control without asserting a winner. Larger Room matrices need runtime-budget measurements before enabling them in routine CI.

## Feature snapshot design — performance audit

Current PersonalRanker deduplicates RecordingIds, samples the clock once, then reads explicitRatingSignal, behaviorSummary and recentEventsForRecording(limit=50) for every unique Recording. RatingDao.snapshot currently reads current and latest history in a transaction (two SELECTs); hence 3N reader calls and approximately 4N SELECTs for N unique recordings, excluding other stages, Room transaction machinery and SQL implementation details. Limit is applied after ranking. LabPersonalRankerReadCostTest instruments these reader calls on actual Room for 128 unique IDs with duplicates, sparse ratings and listening events. Host elapsed time is diagnostic, not an Android device latency gate.

Proposed feature boundary: one ephemeral typed snapshot keyed by canonical RecordingId; a single captured ranking time; preserve rating value/current timestamp/latest history direction (including clear), exact behavior aggregate, latest 50 events ordered by timestamp DESC then id DESC, provenance and completeness. Separate unknown from actual zero evidence. Preserve one read transaction per bounded chunk and do not pretend a multi-chunk snapshot is globally atomic; investigate a bounded whole-request read transaction or revision validation before claiming consistency. No persistently cached preference score. Reuse current batch ratings and smart playlist DAO only where semantics match; smart playlist behavior aggregate is not equivalent to the full ranking aggregate. A missing row must be deliberately synthesized as zero-event evidence, not silently discard the candidate. Keep per-track readers as the reference and compatibility fallback.

Use chunks of at most 500 IDs as an initial hypothesis. App minSdk=26: do not assume SQLite window-function availability on all supported framework SQLite versions; verify platform/driver support and query plans or retain bounded per-recording top-K retrieval until a compatible method is proven. Avoid unbounded retrieval of all listening history or naive IN+global LIMIT. Verify equal timestamp tie order, latest-history sequence vs time, repeated/cleared rating, empty recordings, overflow, cancellation, candidate duplicates, and complete ordered output including reasons/components/features. Compare full baseline output before measuring speedup. No new model weight or ranking behavior until this parity gate passes.

Audit correction: ListeningEventDatabase schema v4 has CanonicalEntityRatingEntity and CanonicalEntityRatingDao, with migration creating canonical_entity_rating keyed by entityType/entityId. Explicit artist/release persistence exists; inspect the implementation/consumers before adding native entity rating simulation. Keep explicit entity ratings separate from inferred summaries and track ratings; do not claim they are already consumed by PersonalRanker.

## Experimental grouped reader implementation

RoomRecommendationEvidenceReader reads current ratings, latest rating changes (MAX sequence, including CLEAR), and full behavior summaries per chunk, then only queries bounded recent events for recordings with evidence. Point and bulk projections share the same rating signal helper. PersonalRanker.rankWithEvidence is an explicit experimental entry point sharing scoreOne with the unchanged default rank; raw event lists are retained for at most 500 candidates per scoring batch, not the entire library. Each Room chunk is transactional; cross-chunk consistency remains a limitation, and this is not historical as-of replay. Test complete RankedRecordingCandidate equality (score, reason, feature and ordering) including ties, 50-event limit, cold candidates, clears and changes. Compare point/grouped host time diagnostically. Approximate SELECT count becomes 3×number of Room chunks + number of candidates with any event evidence, excluding transaction overhead and later stages; verify observed cost before rollout. No global cache, schema migration or production wiring.

CanonicalEntityRatingEntities.kt and CanonicalLibraryEntityRatingDialog.kt confirmed native typed artist/album persistence, including provider-specific catalog identities and separate ReleaseGroup targets. Entity DAO retains current value/time only, unlike recording history; do not fabricate historical persistence. New LabAggregatePreferenceTest scenarios replay explicit artist and album ratings, changes and clears separately from track stars and inferred preference; also distinguish provider/market IDs and target kinds. These are isolated scripted rating actions, not yet part of the stochastic paired simulator or the ranking features.

## Request consistency and entity-level feedback

The experimental reader now offers PER_CHUNK (default) and WHOLE_REQUEST (opt-in). The latter holds a single Listening Room transaction through all scoring batches and captures ranking time inside its read scope, rejects oversized unique-candidate sets (configurable limit up to 2,000), and does not claim consistency across Catalog, other providers or historical timestamps. A long transaction can delay writers; this option is not enabled in production and requires concurrency/latency measurements. Tests exercise identical quiescent results, explicit oversize refusal and a 501-candidate request spanning two scoring batches in one reader scope.

Closed-loop simulation supports independently seeded voluntary ARTIST and ALBUM rating actions after exposure to at least two distinct member tracks, with optional participation, changes and clears. Entity participation is part of the experiment identity; prior experiments remain unchanged by default. Isolated Room arms seed exact artist/release membership, validate action provenance and replay actions through the native typed DAO, checking that ranking cannot mutate either track or entity ratings. Entity-level scores are still not ranking features. Explicit feedback is distinct from inferred track-level averages, with no source/market aliasing or fabricated native history. Tests cover deterministic feedback, disabled participation, chronological provenance, unchanged track/playback random streams and paired native Room runs.

The synthetic matrix exports versioned ARIA_LAB_METRIC_V2 rows including policy label, start/steps/K, profile, seed split/ordinal, rating mode, entity participation and feedback counts. Gradle forwards only these allowlisted numeric rows from two synthetic test classes, not arbitrary provider/test stdout. A cached test task may produce no new log rows; missing metrics are not zero or proof of successful execution. CI compilation and output verification remain separate from host SQL parity.
