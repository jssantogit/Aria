# Compact shard manifest v1 (research only)

The manifest is a binary, big-endian signed byte sequence. The detached
signature is SHA256withECDSA with a caller-supplied, trusted EC 256-bit public
key. The envelope never supplies its own trust anchor. Tests use ephemeral
keys; no publication key, key provisioning or updater is wired. The experimental floor store is not installed into Android runtime.

Header: ASCII ARIAMBMF (8 bytes), u16 schema 1, i64 positive generation,
i64 nonnegative UTC snapshot seconds, u16 entry count (1..8192).

Each entry: genre MBID (16 bytes), u16 exact lowercase UTF-8 tag length
(1..256), tag bytes, u16 target (12/24/48/96), i32 shard byte length
(1..1,200,000), binary SHA-256 (32 bytes). Sorted by canonical UUID string,
then target; duplicate scope and ambiguous genre/tag associations rejected.
No URLs, paths, metadata, or playback grants. Absent entries are not negative
evidence; overflow/absence must be handled outside the manifest.

The experimental JVM floor store persists generation, snapshot and manifest hash
using file locking, atomic replacement and file/directory synchronization.
Enrollment must be explicitly requested by a trusted caller; missing or damaged
state is otherwise unavailable. There is no manifest-only floor-commit API:
single-shard admission verifies that requested payload first, while whole-bundle
admission verifies every entry and payload before advancing the floor. A corrupt
or missing requested payload leaves the previous floor unchanged. These methods
verify in-memory bytes; they do not persist shard payloads. A production installer
must stage and persist all required files atomically before committing the floor.
Android private non-backed-up directory provisioning, physical-device durability,
key rotation/revocation and crash-safe content installation remain pending.

Python encodes the same deterministic bytes independently; a dedicated CI step
uses OpenSSL with an ephemeral P-256 key to sign a synthetic manifest and verifies
it in the Kotlin reader. The signed-session experiment admits, reads and resolves
with the same generation, rechecking the stored floor and authorization around
each lookup. A returned observation is not an authorization lease; production
publication and playback would require a new gate/route/freshness/current-floor
check. No file lock is held across suspend/network operations. Signature authenticates a publisher,
not MusicBrainz's original source snapshot or global completeness. The publisher
must verify the official input signature and preserve source license and
attribution independently. No real derived data is exported or distributed.
