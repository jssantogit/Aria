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

From a POSIX host with private disk space and an already authenticated GitHub CLI, run `python3 scripts/aria_index_restore.py --root /private/aria-generations`. The CLI fetches the two pinned proof receipts plus ten component archives, verifies the exact CI origin, checksums, safe ZIP inventory and full-generation lineage, and atomically stages `<root>/<generation>`. The root must be owner-private; no existing generation is replaced, no active pointer changes and no service is started. Provide current pin files for a later generation. The title lookup auxiliary component has separate lineage and will use a separate pool; it is not an eleventh attachment in the full package. Do not invoke real restore after artifact expiry; regenerate or restore a previously preserved authenticated copy.
