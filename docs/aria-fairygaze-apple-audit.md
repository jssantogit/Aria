# Fairygaze Apple Music — isolated evidence study

This branch is based on c42c931558814be58f6f54ceddbd66ef8bf04a5a, the current source-index implementation at the start of the study. It does not change application, signed catalog, provider privileges or publication.

**Source:** https://huggingface.co/datasets/fairygaze/music/tree/06856d4d785dce8b029551bcca4839ee1e4d0ccc/applemusic. Public manifest declares exactly 103,788,427 rows across 208 parts; listing is about 6.52 GB. This is a bounded metadata-only feasibility audit. Non-technical considerations, including dataset origin and licensing, have already been considered by the project owner. The branch is ready for technical study and possible integration.

CI pins the source revision, enumerates Parquet files and size, authenticates existing MusicBrainz review-candidate provider-hints artifact (51793589792, 17852883061). Reads 8 evenly-spaced parts (512 MiB cap), every 20th row, validates declared lengths and LFS hashes when exposed, compares track/album URL IDs and storefront, missing metadata, duplicates/conflicts, actual artist key namespace and numeric ID claims. Compares exact song IDs with existing MB direct links and exact normalized credit/title/duration (2 seconds) with previously unlinked candidates. Sample-only uniqueness is not global proof; name-keyed artist is NOT an Apple artist ID. No AMS calls, no source music/audio, no source records or candidate crosswalk in artifact. Only aggregate report and per-file receipts. No output is used in production; canonical identity must be validated before technical promotion. No assumption of ISRC or UPC in Fairygaze schema.

A Green run means the bounded research audit completed, not that the catalog is admitted. A potential second stage, conditional on technical evidence, would use independently verified exact AMS song IDs, ISRC and official edition evidence to disambiguate candidate mappings and compare coverage of the full corpus.

## Stage 1 measured result (run 51889092327)

- 8 unit tests Green; 189,419 sampled rows across 8 parts (3,788,369 source rows scanned).
- 189,116 internally valid; 185,891 distinct song IDs; 165,072 distinct album IDs.
- 3,013 conflicting song IDs; 21 pairs overlapping known MB Apple IDs (9 strict agreement, 12 disagreements).
- 47 previously unlinked queue recordings had candidates, 45 unique only within that sample; not a crosswalk.
- Only GB storefront observed among valid rows.

## Stage 2 and AMS integration contract

The expanded audit uses 16 equally spaced source parts, every fourth row, enforcing the original 512 MiB compressed byte cap. It classifies disagreement in title/credit (punctuation/compatibility-only versus content), duration bands, source song-ID conflicts by field and artist-key namespaces. Candidate ownership includes ambiguous owners; already-linked baseline recordings with matching metadata quarantine competing suggestions. Neither format-only nor sample uniqueness is authorization to merge. The original audit remains reproducible.

| Evidence | Proposed use after technical validation |
|---|---|
| Existing MusicBrainz direct Apple song ID | Retain independently sourced ID; Fairygaze disagreement is diagnostic only. |
| Fairygaze song ID + exact title/credit/duration | Candidate for AMS validation only; never auto-promote. |
| Apple album ID consistent with track URL | Candidate edition hint; not a recording ID, not an interchangeable album cover. Match album/edition independently. |
| Artist key based on name or numeric claim | Never write an Apple artist ID from this alone. Use independently typed artist endpoint evidence or existing verified MusicBrainz artist relation. |
| Conflicting ID, multiple candidate IDs, shared owner, missing or malformed fields | Quarantine; do not replace established mapping or fallback. |

### Handoff to Sr. Cha

1. Review aggregate CI artifact and compare it with the existing provider bridge and global MusicBrainz UPC/ISRC plan. The current audit baseline is a 15,821-recording review queue, **not** the complete canonical index; cannot measure net catalog expansion from it.
2. Non-technical considerations, including provenance and licensing, have been considered by the project owner. No raw data or candidate crosswalk is retained by this experiment.
3. If technically approved, stream provider records into a separate versioned staging layer, preserving song/album/artist namespaces, storefront, source revision and provenance. Reconcile against the full signed catalog and official identifier evidence; require global deduplication and quarantine. Do not install the dump on Android.
4. AMS may consult only independently validated identity hints under the project's existing provider contract. Verify song ID, canonical recording, album edition, duration, credited artist and storefront; where available corroborate with official ISRC/UPC. Artwork availability is separate. Never infer playback availability from an ID.
5. For the +100M goal, census distinct recordings after full canonical dedupe (not raw provider rows, albums, user uploads, or edition duplicates). Require measured incremental contribution per source against MB, Discogs and other already admitted sources. Fairygaze's aggregate 775M rows do not establish 775M unique tracks.
6. Promote only through normal source-index review and signed generation after validation; no app, APK, main branch, or production index changes are included here.

**No claims of global coverage, production admission, artist-ID correctness, or runtime availability are made by this branch.**

## Measured stage 2 result — Green (run 51889558846)

[CI](https://github.com/jssantogit/Aria/actions/runs/51889558846) · [Aggregate report](https://github.com/jssantogit/Aria/actions/runs/51889558846/artifacts/17888004812) · SHA256 `f190f05ae84efd63d0dc561bf14fea3127e06791cc344a495b148e0dba590bb9`.

21 tests passed (8 original + 13 expanded). 7,788,369 rows traversed, 1,947,093 systematically sampled; 1,944,001 internally valid (99.84%). 1,735,151 distinct valid song IDs; 779,788 distinct album IDs; 208,850 repeat valid rows by song ID; 158,651 source IDs have divergent metadata, all involving credit; one also has title disagreement. No duration/album ID divergence observed among those conflict IDs. 1,602 URL conflicts and 1,490 incomplete records. Valid storefront: GB only.

Of 163 direct-overlap MB–Apple pairs, 30 strictly agree and 133 have differences, including 118 credit-content, 43 title-content, 11 title-format, 11 duration 2–5s, 2 duration 5–15s and 2 duration >15s (nonexclusive; only 2 format-only pairs). Do not interpret this as 133 wrong song IDs: an identical song ID can have different credit renderings; independently validate relationships and edition evidence. No fuzzy match is approved.

148 previously unlinked baseline recordings found strict metadata candidates; 123 are unique within this sample under stricter quarantine, and 25 rejected (20 multiple song IDs, 5 conflicting source IDs). This is not cross-source/global proof; 123 is **not** a count of confirmed new AMS links. 1,214,293 artist keys name namespace; 732,800 other/unclassified; no numeric key claim matched the tested patterns. No verified new Apple artist ID extracted.

**Recommendation:** keep source song ID/album ID typed; investigate credit representation (individual contributors vs complete credit), maintain strict canonical match and use independent provider evidence to verify identity. An artist name is not a native ID. Maintain source-specific staging after technical approval. No runtime changes.

## Complete manifest inventory — Green (run 51889806416)

[CI](https://github.com/jssantogit/Aria/actions/runs/51889806416) · [Aggregate artifact](https://github.com/jssantogit/Aria/actions/runs/51889806416/artifacts/17888279199) · SHA256 `e6471a20d5bfe4132e22c7441941f1245c51d124a73107e7e9071fd766e04500`.

2 tests passed. All 15 manifests were verified at the pinned revision without downloading Parquet rows. HF created 2026-08-24 07:49:21 UTC; modified 2026-08-24 10:35:27 UTC; declared license null. Total 775,718,530 manifest rows, matches viewer, 1,559 files, 42,888,547,809 compressed bytes.

| Source | Declared rows | Files | Compressed bytes |
|---|---:|---:|---:|
| soundcloud | 200,143,847 | 401 | 12,219,938,936 |
| discogs | 177,723,053 | 356 | 6,835,238,237 |
| applemusic | 103,788,427 | 208 | 6,515,799,694 |
| lastfm | 101,721,256 | 204 | 6,156,108,489 |
| deezer | 90,184,385 | 181 | 4,341,393,373 |
| bandcamp | 49,258,701 | 99 | 2,984,967,345 |
| musicbrainz | 24,100,222 | 49 | 1,972,336,108 |
| youtube-videos | 10,478,903 | 21 | 712,554,533 |
| youtube | 6,906,973 | 14 | 556,725,457 |
| metal-archives | 4,510,074 | 10 | 195,778,779 |
| film-tv | 2,511,084 | 6 | 193,430,465 |
| vgmdb | 2,419,483 | 5 | 89,559,561 |
| newgrounds | 1,051,919 | 3 | 52,294,339 |
| onlineradiobox | 466,046 | 1 | 33,099,916 |
| beatport | 454,157 | 1 | 29,322,577 |

Priority for further study: Apple and Bandcamp (potential AMS and independent catalog contribution), evaluate SoundCloud separately due to upload/nonmusic/duplicate risk; Deezer, Discogs and MusicBrainz reconcile against existing source work rather than double count; Last.fm and specialist sources can enrich genres/long tail but need separate licensing, schema and recording-quality audits. YouTube/video rows are not automatically musical recordings. These are research priorities, not measured incremental yield. No additional source rows downloaded during the inventory.

**Handoff status:** both CI studies Green; 23 tests total across the two workflows (21+2). All non-technical considerations have been considered by the project owner. Work is isolated and ready for Sr. Cha's technical study and possible integration, subject to technical validation. It is not yet a production source adapter.
