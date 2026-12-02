# LOVE SHOT — independent reference, 2026-12-01

Status: bibliographic reference only. No peer claim, media transfer, acoustic verification, production policy change, or authorization. Do not count this as recovered coverage.

## Selected reference edition

MusicBrainz release: 944dc876-9cad-4001-8801-af70ebcdde88 (LOVE SHOT, EXO, South Korea, digital, 2018-12-13, one medium, 15 tracks).
Release group: 7f266820-472e-41c7-b77c-a4671d9d2bdd (DON'T MESS UP MY TEMPO / LOVE SHOT).
Artist MBID: b3785a55-2cf6-497d-b8e3-cfa21a36f997.
The group also contains original 11-track editions and multiple distinct 15-track editions. The associated 4-track EP is not the selected edition.

| Field | Target | Distinct negative control |
| --- | --- | --- |
| Title in selected MB release | Love Shot | 宣告 (Love Shot) |
| Medium / track | 1 / 1 | 1 / 14 |
| Duration (s) | 200 | 200 |
| Recording MBID | 17ae9778-cc94-449f-90f5-5cc77704c75a | fd062742-6881-42b4-9c93-138c85b6ecfa |
| Track MBID | 92ab232e-aef7-4e8c-94be-2fdcecdf39f3 | 9a4bcc61-74c7-4a35-baa1-8d64c4a5fa7b |
| ISRC | KRA301800573 | KRA301800586 |
| Language variant | Korean | Chinese |

Sources:
- https://musicbrainz.org/release/944dc876-9cad-4001-8801-af70ebcdde88 (positions, recording links and track links)
- https://musicbrainz.org/release-group/7f266820-472e-41c7-b77c-a4671d9d2bdd (edition inventory)
- https://musicbrainz.org/artist/b3785a55-2cf6-497d-b8e3-cfa21a36f997/recordings?page=2 (target ISRC)
- https://musicbrainz.org/recording/fd062742-6881-42b4-9c93-138c85b6ecfa (negative control ISRC and different EP position)
- https://soundcharts.com/en/song/6ca88a16-ff10-11e8-a057-00163ec5a2fb (target ISRC and duration)
- https://www.qobuz.com/us-en/album/love-shot-the-5th-album-repackage-exo/bstqr1g5rjw5a (independent 15-track ordering and durations at positions 1 and 14)
- https://music.bugs.co.kr/album/20215526 (language variants and track sequence)

Qobuz is corroborating metadata, not a verified edition crosswalk. Some other track durations differ slightly from MB. Do not copy an MBID into a different catalog merely because title/order/length agree.

## Next regression boundary

The current requiresExplicitPosition contract in A0V2EvidenceExtractor detects a sibling with an explicit language-version suffix and matching base title. The canonical MB negative control above uses a CJK title instead of that suffix. Do not assume the existing condition detects this real collision. A future frozen reference must supply verified distinct recording identities and language evidence, rather than inventing a suffix or weakening the title normalizer.

Test with synthetic local claims/receipts, not peer audio: correct target position; position 14 with identical duration; missing position; negative control explicitly titled Chinese; misleading matching title with conflicting position; different edition / EP; altered recording or track identity. A compatible tag verdict remains unverified and never authorizes publication. Do not equate ISRC in an untrusted tag with proof of audio identity. A full crosswalk and exact revision-specific test results are required before any live experiment or promotion.
