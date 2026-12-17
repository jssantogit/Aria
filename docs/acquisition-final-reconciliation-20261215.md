# Acquisition final reconciliation — 2026-12-15

Working baseline: MAIN `1db1e4cabcb160d34f6cbd62a20243a1524edf0e`.
Source candidate: `eb90098b40bc2edd734a6a00b2a0d3a7c23923d3`.
Common ancestor: `35e7a07e1bdef1a717df8680252b15bf992a9057`.

## Staging checkpoint — not an integration candidate yet

Full recursive Git trees were compared by exact blob SHA and file mode, without truncation. This commit stages 326 candidate-only non-workflow paths whose MAIN versions equal the common ancestor. No MAIN-only path is overwritten. The following 11 paths have independent edits and deliberately retain their MAIN versions until reconciled:

- `.github/workflows/check.yml`
- `app/build.gradle.kts`
- `app/src/main/java/com/music/aria/MainActivity.kt`
- `app/src/main/java/com/music/aria/data/catalog/CanonicalCatalogDao.kt`
- `app/src/main/java/com/music/aria/data/catalog/metadata/discogs/DiscogsEvidence.kt`
- `app/src/main/java/com/music/aria/data/catalog/provider/applemusicweb/AppleMusicWebCatalog.kt`
- `app/src/main/java/com/music/aria/data/providers/ProviderCapabilityPolicy.kt`
- `app/src/main/java/com/music/aria/data/settings/AppSettings.kt`
- `app/src/main/java/com/music/aria/ui/screens/CanonicalCatalogEntityMenu.kt`
- `app/src/main/java/com/music/aria/ui/screens/CanonicalCatalogReleaseOverflowMenu.kt`
- `app/src/main/java/com/music/aria/ui/screens/CanonicalSearchHeldMenus.kt`

The 16 candidate-only workflow paths are not transplanted in this step. Review workflow scope/permissions explicitly before integration; do not disable existing gates.

## Product scope and acceptance

- Preserve the current Android-only player, dynamic catalog, local-first playback resolver, origin-sensitive navigation, and provider capability policy.
- Reuse the existing canonical identity graph for authorized acquisitions and their resulting local assets. Do not create a second identity store.
- P0: each newly acquired, validated local recording must be eligible for verified multi-provider ID enrichment, independent of the provider that initiated the request. Preserve recording/edition/track/artist distinctions and provenance; ISRC/UPC are corroborating evidence, not unquestionable equality. Do not infer IDs from text alone, invent IDs, overwrite contradictory claims, or restore a disabled catalog provider.
- Scope is new acquisitions, not a proactive crawl of the existing library. Preserve valid local playback if an enrichment provider is unavailable. Proposal: durable, bounded retries under current provider permissions, idempotent against the actual local asset and its verified receipt/fingerprint; no duplicate transfer. Decide persistence and scheduling during implementation.
- The old candidate's SAF test APK crash was isolated to the Kotlin runtime missing in its separately hosted fixture provider. The Java-only fixture fix is included in this staged tree; its exact CI is tracked on the existing candidate branch.
- No build, physical acceptance, merge, or release is implied by this staging commit. Resolve all overlapping files, review the preserved workflows and run exact consolidated gates before considering this branch ready.
