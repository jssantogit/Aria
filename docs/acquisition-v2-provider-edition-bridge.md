# Acquisition V2: provider edition proof bridge

Status: read-only contract on the auxiliary Acquisition branch. No transfer,
publication, automatic source routing, provider calls or production activation.

## Source audit

Inspected MAIN at `35e7a07e1bdef1a717df8680252b15bf992a9057`. The auxiliary
branch does not yet contain the merged IDM/AMS adapters. Do not copy their
implementation into the auxiliary branch or silently resolve merge conflicts.

| Provider | Existing evidence | Remaining requirement |
| --- | --- | --- |
| iTunes | `AppleMusicBrainzEditionMatcher.Verified` has storefront-scoped album key, exact MB Release/Group and ordered `ItunesVerifiedRecordingLink` entries. | Reuse the actual verified result, same complete `ItunesEditorialRelease` observation and same complete MB graph with Track MBIDs, plus adapter-owned revision/currentness. |
| Apple Music | `AppleMusicWebAlbum` / `AppleMusicWebItem` provide native scoped resource IDs and disc/track positions. | Independent edition and slot proof for the actual native observation. Do not assume numerical IDs or iTunes store mappings prove equality. |
| Discogs | `DiscogsCanonicalEditionCoordinator`, `DiscogsEditionMatcher` and `DiscogsEditionFacts` can confirm a particular Release and short-lived advisory metadata. | Independent complete positional slot crosswalk to exact MB Track/Recording IDs. A VERIFIED edition or Master/group match alone is insufficient. No artificial source track IDs from titles. |

iTunes keys are `itunes:<storefront>:album:<positive ID>` and
`itunes:<storefront>:track:<positive ID>`. Apple Music web keys use the
separate `apple_music_web` namespace. The provider selection must not
erase that distinction.

## Implemented contract

- A0ProviderEditionProof checks three separately supplied snapshots, including
  source key, namespace, revision, completeness, order and exact Track/Recording
  MBIDs. Only VERIFIED_EDITION_AND_SLOT evidence is accepted.
- fromItunesVerified is a projection of the real matcher's output shape, not
  a new matcher or evidence producer. It accepts only iTunes scoped IDs and
  validates the already-established ordered recording links.
- A0MusicBrainzAcquisitionCatalogReader.prepareProviderEditionBatch also
  compares exact Track MBIDs with Room, in addition to Recording IDs,
  positions and existing local-asset preflight.
- The prepared batch retains the provider proof; provider-backed revalidation
  cannot use the local-only entry point. Observed source/local rejection
  permanently invalidates that batch.
- Source proof validity is caller-owned. No automatic freshness observation
  or atomic transaction across provider and Room exists.

## Merge-time tasks

1. Bind the real iTunes matcher output and its exact input snapshots to the
   projection; include permission and request-generation revocation.
2. Test negative controls with adapter-native fixtures (including mismatched
   storefront, missing album relationship, incomplete pagination, altered
   canonical slot, and changed edition snapshot).
3. Design separate native Apple Music and Discogs evidence producers only
   after inspecting their complete observations; do not reuse iTunes proof
   on a foreign namespace.
4. Resolve persistent legacy source-ID aliases only with independently
   verified Recording ownership; never infer from display text or bare UUID.
5. Keep all preparation read-only until integrated offline gates and
   independent identity/precision evidence are reviewed. Existing live
   coverage is not increased by these synthetic tests.
