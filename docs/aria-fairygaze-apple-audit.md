# Fairygaze Apple Music — isolated evidence study

This branch is based on c42c931558814be58f6f54ceddbd66ef8bf04a5a, the current source-index implementation at the start of the study. It does not change application, signed catalog, provider privileges or publication.

**Source:** https://huggingface.co/datasets/fairygaze/music/tree/06856d4d785dce8b029551bcca4839ee1e4d0ccc/applemusic. Public manifest declares exactly 103,788,427 rows across 208 parts; listing is about 6.52 GB. Source card does not establish provenance or reuse rights; this is a bounded metadata-only feasibility audit, not ingestion authorization.

CI pins the source revision, enumerates Parquet files and size, authenticates existing MusicBrainz review-candidate provider-hints artifact (51793589792, 17852883061). Reads 8 evenly-spaced parts (512 MiB cap), every 20th row, validates declared lengths and LFS hashes when exposed, compares track/album URL IDs and storefront, missing metadata, duplicates/conflicts, actual artist key namespace and numeric ID claims. Compares exact song IDs with existing MB direct links and exact normalized credit/title/duration (2 seconds) with previously unlinked candidates. Sample-only uniqueness is not global proof; name-keyed artist is NOT an Apple artist ID. No AMS calls, no source music/audio, no source records or candidate crosswalk in artifact. Only aggregate report and per-file receipts. No output used in production until source license and canonical identity are verified. No assumption of ISRC or UPC in Fairygaze schema.

A Green run means the bounded research audit completed, not that the catalog is admitted. A potential second stage, conditional on rights and evidence, would use independently verified exact AMS song IDs, ISRC and official edition evidence to disambiguate candidate mappings and compare coverage of the full corpus.

## Stage 1 measured result (run 51889092327)

- 8 unit tests Green; 189,419 sampled rows across 8 parts (3,788,369 source rows scanned).
- 189,116 internally valid; 185,891 distinct song IDs; 165,072 distinct album IDs.
- 3,013 conflicting song IDs; 21 pairs overlapping known MB Apple IDs (9 strict agreement, 12 disagreements).
- 47 previously unlinked queue recordings had candidates, 45 unique only within that sample; not a crosswalk.
- Only GB storefront observed among valid rows.

## Stage 2 and AMS integration contract

The expanded audit uses 16 equally spaced source parts, every fourth row, enforcing the original 512 MiB compressed byte cap. It classifies disagreement in title/credit (punctuation/compatibility-only versus content), duration bands, source song-ID conflicts by field and artist-key namespaces. Candidate ownership includes ambiguous owners; already-linked baseline recordings with matching metadata quarantine competing suggestions. Neither format-only nor sample uniqueness is authorization to merge. The original audit remains reproducible.

| Evidence | Proposed use after source-rights gate |
|---|---|
| Existing MusicBrainz direct Apple song ID | Retain independently sourced ID; Fairygaze disagreement is diagnostic only. |
| Fairygaze song ID + exact title/credit/duration | Candidate for AMS validation only; never auto-promote. |
| Apple album ID consistent with track URL | Candidate edition hint; not a recording ID, not an interchangeable album cover. Match album/edition independently. |
| Artist key based on name or numeric claim | Never write an Apple artist ID from this alone. Use independently typed artist endpoint evidence or existing verified MusicBrainz artist relation. |
| Conflicting ID, multiple candidate IDs, shared owner, missing or malformed fields | Quarantine; do not replace established mapping or fallback. |

### Handoff to Sr. Cha

1. Review aggregate CI artifact and compare it with the existing provider bridge and global MusicBrainz UPC/ISRC plan. The current audit baseline is a 15,821-recording review queue, **not** the complete canonical index; cannot measure net catalog expansion from it.
2. Resolve source provenance/licensing before persistent ingestion. No raw data or candidate crosswalk is retained by this experiment.
3. If admitted, stream provider records into a separate versioned staging layer, preserving song/album/artist namespaces, storefront, source revision and provenance. Reconcile against the full signed catalog and official identifier evidence; require global deduplication and quarantine. Do not install the dump on Android.
4. AMS may consult only independently validated identity hints under the project's existing provider contract. Verify song ID, canonical recording, album edition, duration, credited artist and storefront; where available corroborate with official ISRC/UPC. Artwork availability is separate. Never infer playback availability from an ID.
5. For the +100M goal, census distinct recordings after full canonical dedupe (not raw provider rows, albums, user uploads, or edition duplicates). Require measured incremental contribution per source against MB, Discogs and other already admitted sources. Fairygaze's aggregate 775M rows do not establish 775M unique tracks.
6. Promote only through normal source-index review and signed generation after validation; no app, APK, main branch, or production index changes are included here.

**No claims of global coverage, admission, source rights, artist-ID correctness, or runtime availability are made by this branch.**
