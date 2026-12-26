# Aria Index: full-generation operations and serving boundary

## Verified snapshot, not a deployed service

The ten-component metadata package is proved by [run 51925110471](https://github.com/jssantogit/Aria/actions/runs/51925110471), generation `af22953022f736739c20156755fcf1c375bda983c32088f3d826d255e09c4228`. The proof is not an APK, an audio catalog, a playback authorization or a published API. The older compact signed Android index is a different transport; its asset limits cannot contain this generation.

- `scripts/aria_index_full_package_pins.json` holds exact source workflow, commit, artifact ID, ZIP digest for ten databases.
- `scripts/aria_index_full_package_receipts.json` pins the previous proof and the bounded Apple identity observations. The full proof validates matching snapshot and SHA lineage.
- The ZIPs total 24,307,681,327 bytes compressed. The actual runner had 22 GiB free after extraction, but that is not the extracted DB size. Measure `du -sb` and peak staging disk before choosing storage.
- GitHub Actions artifacts are temporary (January 2027 expiration for this generation). The code and pins alone cannot restore an expired blob. Preserve authorized artifacts in durable private storage or regenerate; never make the database public merely for convenience. No storage or hosting plan has been purchased.

## Generation promotion and restore

1. Fetch only approved metadata source dumps, validate upstream checksums/signatures and record the actual snapshot and license. Keep historical, inferred, native-key, direct genre, artwork hint, and observed provider identity evidence distinct. Other studies are not automatically admitted.
2. Rebuild the original full metadata base, then the dependent indexes using that exact source lineage. Source snapshots can differ only across documented UUID-boundary components (e.g. editions); never join numeric IDs across snapshots.
3. In staging, download authenticated component ZIPs pinned to the exact CI commit, verify outer hashes, extract safely with expected paths, verify each manifest and database digest; verify full proof and all source lineage. Maintain an immutable generation directory. Never replace a database file in a generation being read.
4. Run actual query proofs including genre, related context, unclassified global catalog, artist discographies, representative editions, exact identities, source metadata and facets. Check counts, pagination and resource use; publish compact proof and measured manifest before activation.
5. Move an atomic generation pointer only after checks pass. Keep the prior valid generation for rollback; a failed refresh must not remove the last good one. Old generation cursors must either route to retained generation or receive a clear stale-generation response with restart, never silently continue in another generation.
6. Retain at least the active generation and previous proven generation in authorized durable storage, along with receipts, attribution and code. Measure space for both extracted generations plus peak download and extraction before activation. Regeneration is not a substitute for tested restore. Use a fortnightly refresh initially only after real runtime and storage are measured, then tune according to source cadence; live providers fill recent availability gaps rather than silently rewriting canonical source identity.

## Future private service and app contract

- Expose fixed typed metadata endpoints with explicit namespace: genre routes and sections, whole catalog, artist credits, editions and ordered tracklists, exact identifiers, native specialist claims, facets. Direct genre assignment is separate from contextual discovery. Discogs native title keys are not unique recordings; source ID matches are not playback grants.
- Validate component hashes once when staging the immutable generation, then use bounded pool of read-only SQLite connections. Do **not** run `start()` (which hashes every database) per request. Bind each pool to verified generation, and sample health and query latency. Close and drain pools on switch.
- Keyset page cursors bind generation, object or route, section, and last sort key. At the network boundary encode and authenticate cursors, reject invalid scope and stale generation, and apply request size/rate limits. Page size 1–100, not a total catalog cap. First UI row may show ten and expanded grid fetch later pages.
- Search needs its own measured, indexed lookup design: exact UUID/native IDs and aliases first, normalized title and artist with identity evidence later. Avoid an unindexed scan across tens of millions of rows and do not force a title-only match.
- No access token or repository secret in the Android package. The private service requires an explicit access scheme and owner-approved host. Provider live data may enrich freshness, images or regional availability; it should not increase confidence of catalog identity without evidence. The metadata catalog does not store audio or promise that a chosen provider has a playable match.
- Measure cold/warm first and deep-page latency, concurrent requests, memory/disk (with rollback generation), storage persistence, export/import recovery, and authorization before exposing any service. This document is a design/checklist, not a deployment or a promise of uptime.

## Local restore command

From a POSIX host with private disk space and an already authenticated GitHub CLI, run `python3 scripts/aria_index_restore.py --root /private/aria-generations`. The CLI fetches the two pinned proof receipts, ten component archives, and the separately verified title lookup archive, verifies the exact CI origin, checksums, safe ZIP inventory and full-generation lineage, and atomically stages `<root>/<generation>`. The root must be owner-private; no existing generation is replaced, no active pointer changes and no service is started. Provide current pin files for a later generation. The title lookup auxiliary component is stored under `title-lookup/`, separately verified against the same generation, full-package receipt and source counts. It uses the separate read-only lookup pool and is not an eleventh attachment in the full package. Do not invoke real restore after artifact expiry; regenerate or restore a previously preserved authenticated copy.

The title lookup completed in [run 51935143988](https://github.com/jssantogit/Aria/actions/runs/51935143988): 41,427,998 normalized recording rows, 3,072,060 artists and 4,017,789 credits. The archive is 1,406,612,119 bytes compressed; including it, data archives total 25,714,293,446 bytes. NewJeans Get Up and twice-prefixed NewJeans NewJeans Get Up retrieved the same two candidate recordings without merging them. The auxiliary archive has its own proof and is not part of the original ten-component generation hash.

## Private preservation and local HTTP service candidate

The backup workflow preserves all thirteen pinned archives (ten components and three proof/lookup artifacts) in a separate **draft** in the existing private Aria-Index repository. Every split part is downloaded again, its digest checked, and the concatenated stream checked against the original pinned archive. The draft never becomes the compact client's latest release; it is not a database server. Do not consider the backup successful until the full inventory and manifest readback are green. Restore with `python3 scripts/aria_index_generation_backup.py restore --root /private/aria-generations` using an authenticated owner credential with permission to read the private draft. The original pins still establish integrity independently of the release.

The service candidate runs on IPv4 loopback only. Create an owner-private credential JSON file with two independent random secrets (bearer: URL-safe token of at least 43 characters; cursor_key: 32 random bytes encoded as hex), then run:

```
python3 scripts/aria_index_http_api.py --generation /private/aria-generations/<generation> --credentials /private/aria-api-credentials.json
```

Send POST /v1/query with Authorization: Bearer <token> and application/json. Operations include health, routes, genre, catalog, entity, entity_page, representative_edition, acoustics, artist_name, artist_title, sources, source_evidence, native_genre, taxonomy, native_parents and facet. Example body: {"op":"catalog","section":"recordings","limit":10}. Continue with exactly the same scope and the returned opaque next cursor (limit can change). Responses distinguish identities and evidence; next=null means exhausted. HMAC authenticates the cursor with a *different* server secret; old generation returns 409, tampered or foreign scope returns 400. No playback or media. Query size 16 KiB, response cap 4 MiB, limited concurrent HTTP callers, bounded SQLite query time; one dedicated SQLite owner thread opens validated read-only connections once at startup. The prototype deliberately serializes queries until actual load testing warrants a larger pool. Client-side retries only for transient 503 and with backoff. No tokens in URLs or app binary.

This is a localhost candidate, not remotely reachable or production-ready. Use a private VPN/TLS reverse proxy with rate limits, bounded headers and connection timeouts only after host selection and actual storage/latency measurements. Do not point the Android client to temporary CI or expose GitHub credentials. Staging/activation/rollback still require an operator-owned persistent host; do not overwrite existing generation files.
