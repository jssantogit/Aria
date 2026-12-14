# MusicBrainz compact shard v1 — experimental, synthetic only

This is a candidate-evidence format, not a catalogue or playback index. No actual
MusicBrainz recording IDs or user data are included in this branch. No runtime
consumer, automatic fetch, persistence, release bundling or distribution is enabled.

## Format (big-endian)
| Field | Encoding |
| --- | --- |
| magic | ASCII ARIAMBTG (8 bytes) |
| schema | u16, exactly 1 |
| snapshot | nonnegative UTC Unix seconds, i64 |
| official genre | binary MBID, 16 bytes |
| exact tag | u16 byte length (1..256), strict UTF-8 |
| selection target | u16: 12, 24, 48, 96 |
| eligible population | nonnegative i32 |
| cutoff | positive i32 if target met, otherwise 0 |
| above / tied | u16 each, zero if underfilled |
| rows | u16, at most 1024 |
| candidate | recording MBID (16), positive i32 net votes, u16 artist count (1..64), ordered artist MBIDs (16 each) |

Candidates are unique by recording MBID, descending votes, ascending canonical
UUID string within ties. Credits are ordered and not inferred. If the eligible
population is smaller than target, all eligible rows must appear and the cutoff
is absent. Otherwise all candidates above and tied at the cutoff are retained.
A tier exceeding the cap is not representable: classify as overflow outside
this format, do not manufacture a partial shard.

## Trust and lifecycle
A caller must bound bytes before loading them and supply a descriptor from an
independently authenticated manifest, with exact genre MBID/tag/snapshot/target
and SHA-256 digest. Digest validation alone cannot authenticate that manifest
or prove global completeness. A separate signed publication mechanism, source
integrity and replay/rollback policy are prerequisites. The reader tests the
authorization predicate before and after parsing and applies caller-supplied
freshness limits; real provider gates and atomic storage are not yet wired.

A candidate must still pass canonical identity and current provider evidence
before presentation or playback. Missing/stale/revoked/inconsistent data must
not imply absence in another provider. Net votes are neither popularity nor
a genre probability. ListenBrainz evidence remains separate.

Core MusicBrainz data: CC0. Supplementary votes and any derived index: CC
BY-NC-SA 3.0, subject to attribution and share-alike requirements. No real
derived index is exported by this prototype. See
https://musicbrainz.org/doc/MusicBrainz_Database/Download and
https://creativecommons.org/licenses/by-nc-sa/3.0/.
