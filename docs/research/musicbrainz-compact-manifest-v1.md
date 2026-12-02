# Compact shard manifest v1 (research only)

The manifest is a binary, big-endian signed byte sequence. The detached
signature is SHA256withECDSA with a caller-supplied, trusted EC 256-bit public
key. The envelope never supplies its own trust anchor. Tests use ephemeral
keys; no publication key, key provisioning, updater or storage is wired.

Header: ASCII ARIAMBMF (8 bytes), u16 schema 1, i64 positive generation,
i64 nonnegative UTC snapshot seconds, u16 entry count (1..8192).

Each entry: genre MBID (16 bytes), u16 exact lowercase UTF-8 tag length
(1..256), tag bytes, u16 target (12/24/48/96), i32 shard byte length
(1..1,200,000), binary SHA-256 (32 bytes). Sorted by canonical UUID string,
then target; duplicate scope and ambiguous genre/tag associations rejected.
No URLs, paths, metadata, or playback grants. Absent entries are not negative
evidence; overflow/absence must be handled outside the manifest.

A caller must persist the accepted generation, snapshot and manifest hash
atomically with installation; lower generation, older snapshot, or different
signed content at the same generation is rejected when the floor is supplied.
Without a durable floor, rollback resistance is not established. First-install
trust, key rotation, revocation, manifest publication, and Android storage /
process-restart contracts remain pending. Signature authenticates a publisher,
not MusicBrainz's original source snapshot or global completeness. The publisher
must verify the official input signature and preserve source license and
attribution independently. No real derived data is exported or distributed.
