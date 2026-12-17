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
- The provider-specific `PreparedProviderEditionBatch` is an opaque preview
  that privately retains the local snapshot and proof. Unlike the legacy
  `PreparedEditionBatch`, it exposes no queue entries or local-only batch.
  Only the track count and explicit false transfer/publication flags are
  exposed. Provider revalidation has a distinct parameter type. Observed
  source/local rejection permanently invalidates the preview; subsequent
  checkpoints reject it without invoking the freshness callback again.
  This is a type/API boundary, not a general authorization or atomicity
  guarantee. Real queue integration remains disabled.
- Initial provider preparation requires an explicit caller-owned currentness
  callback, before local work and before returning a preview. Revocation
  or ordinary callback failure rejects the preview; coroutine cancellation
  propagates. Subsequent observed invalidation permanently revokes the batch.
- Every iTunes proof admission, including the generic crosswalk entry point,
  enforces the iTunes album/track namespace, exact storefront and canonical
  positive numeric IDs.
- Apple Music Web admission likewise requires the native
  `apple_music_web:<storefront>:album:<id>` and
  `apple_music_web:<storefront>:song:<id>` scopes, with a conservative
  positive canonical decimal ID of at most 12 digits. The native catalog
  uses separate song, music_video and playlist resource kinds. A consistent
  pair of incorrect observations cannot bypass this check. Native keys
  alone do not prove album membership or the MB crosswalk. The Discogs
  native slot-key contract remains pending.
- Source proof validity is caller-owned. No automatic freshness observation
  or atomic transaction across provider and Room exists.

## Native iTunes adapter acceptance checklist

Audited actual MAIN types `AppleMusicBrainzEditionMatch.Verified`,
`ItunesEditorialRelease`, `MusicBrainzCatalogReleaseDetail` and
`ProviderReadLease` at 35e7a07e. When these types coexist with Acquisition:

1. Obtain the complete native iTunes album and all candidate MB snapshots
   under the relevant catalog/identity capability-instance leases. Preserve
   the exact request generation and observation revision. Never reconstruct
   a match from an existing Recording alias or a title-only search.
2. Run `AppleMusicBrainzEditionMatcher.matchWithExplicitAlbumLinks` on those
   same observations. Reject Candidate, Ambiguous and NoMatch. Resolve the
   verified Release MBID to exactly one noncontradictory candidate snapshot.
3. In addition to the matcher's criteria, require `hasCompleteTracklist`
   and all three MB completeness flags (countsExplicitAndExact, offsetsValid,
   positionsExplicitUnique). The ordinary UPC matcher does not itself require
   positionsExplicitUnique. Require exact album membership, positive explicit
   disc/track positions, distinct source track IDs and a complete audio
   track count. Sort each original observation by its own disc/track
   positions; preserve native source keys and exact MB Track/Recording IDs.
4. Project the verified ordered recording links into `fromItunesVerified`
   using those snapshots. Supply a currentness callback combining request
   generation, observation revision and `ProviderReadLease.isCurrent()`;
   pass that callback to preparation and revalidation. Observe revocation
   using the native lease cancellation mechanism. Do not grant DOWNLOAD
   permission from a catalog lease.
5. Test a real matcher result with missing explicit MB positions, conflicting
   candidates, wrong storefront, partial membership, modified Track MBID,
   source generation change and revocation during Room preparation. The
   auxiliary synthetic fixtures are not evidence that this adapter is wired.

Apple Music's `AppleMusicWebAlbum.possiblyTruncated` and native
`apple_music_web` song/album keys must be retained; a distinct full slot
crosswalk is still required. Discogs release-level verification is not a
Recording/Track crosswalk. Neither provider may borrow the iTunes proof.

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
