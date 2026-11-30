# Acquisition V2 — first differential live

Run 46385832150 (bd39c194), read-only, 15 frozen cases. Successful telemetry does not establish correctness.

* 6 controls: V1 selected 6; V2 selected the same offer for Growl and I; V2 abstained for God's Menu, Magnetic, Tick-Tack and I Will Always Love You (AMBIGUOUS_CLAIMS).
* 9 pending: 7 no retained offers; VERY NICE and Love Shot had retained offers but both policies abstained. No new recovery established.
* Four ambiguous controls: God's Menu 4 eligible FLAC (167 s, 44.1 kHz, 16 bit); Whitney 4 eligible FLAC (271 s, 44.1 kHz, 16 bit); Magnetic 27 eligible FLAC (160 s, 44.1 kHz, 24 at 16 bit and 3 at 24 bit); Tick-Tack 31 eligible, mixed FLAC depths and WAV.
* Candidate artifact has sanitized filenames and declarations but not original byte counts, peer keys or paths. Cannot reconstruct faithful live replay or independently label recordings.
* First narrow experiment: distinct FLAC compression/file sizes with equal declared duration, PCM rate/depth, complete ordered artist/title evidence and consistent single-disc positions. No cross-codec/depth inference, no acoustic/master claim, no cross-encode retries. Synthetic fixtures only; evaluate against future live before activation.
* Ordered audit frozen replay 46387571892: 9 correct, 0 wrong, 0 unjudged, 15 abstentions; same selection as baseline V2 in 24 synthetic cases (2 signal downgrades).

## Second focused live (46396586832, 32117f52)

Six controls, all FOUND, V1 6/6, V2 2/6. Narrow FLAC cohort adds one provisional selection (God's Menu, different offer from V1), giving 3/6 combined. Not independently judged correctness.

* Magnetic: 24 V2-eligible declarations, 21 FLAC 16-bit and 3 FLAC 24-bit, 160 s / 44.1 kHz.
* Tick-Tack: 30 eligible, 22 FLAC 16-bit, 7 FLAC 24-bit and 1 WAV 16-bit, 129 s / 44.1 kHz.
* Whitney: 4 eligible, three FLAC 16-bit / 44.1 kHz / 271 s and one FLAC 24-bit / 96 kHz / 274 s. V1 selected the latter. Different duration and sample rate remain unresolved.
* Separate profile-compatible variant audit: permit FLAC/WAV and 16/24-bit declarations only if every competing candidate independently meets the profile, exact canonical duration and same sample rate; bounded WAV plausibility, ordered label and position checks remain. Selection by queue/estimated transfer cost, no automatic cross-encode fallback, no acoustic identity claim. Narrow baseline preserved. Synthetic tests only; not yet live-instrumented.

## Third focused live (46401958983, aa9cde1c)

400 retained offers / six controls; V1 6/6, V2 2/6, narrow and profile variants both add two provisional selections (God's Menu same V1 offer; Whitney different offer). Combined 4/6, no new independent audio judgment. Whitney's eligible offers this time both 271 s/44.1 kHz/16-bit, unlike second live. Magnetic 28 eligible (24 FLAC16,4 FLAC24); Tick-Tack 33 (25 FLAC16,7 FLAC24,1 WAV16). Both profile variants fail IDENTITY_UNPROVEN after technical checks. Sanitized labels include neutral year/EP album decorations and one 0105 track prefix. No original paths exported, so exact failure per offer cannot be established. Separate normalized-label counterfactual recognizes exact nearby artist + album with allowlisted edge year/EP annotations, and explicit disc-one track prefixes; rejects other discs, arbitrary decorations, different track positions and distant artist folders. Previous experiments preserved; synthetic tests pending.

## Discovery follow-up — separate from the lossless cohort

Re-read discovery TSV from first differential live (46385832150, artifact 15362290189). Seven pending cases with zero retained offers:

| Case | Reachability | Indirect offers | Connected | Valid responses | Rejection |
| --- | --- | ---: | ---: | ---: | --- |
| ANTIFRAGILE | NO_PEER_ROUTES_OBSERVED | 0 | 0 | 0 | NONE |
| Bad Romance | INDIRECT_OFFERS_ONLY | 1 | 0 | 0 | NONE |
| Bad | UNSUPPORTED_SERVER_OFFERS | 0 | 0 | 0 | NONE |
| Hello | PEER_CONNECTION_WITHOUT_VALID_REPLY | 2 | 2 | 0 | PRIOR_SESSION_TICKET:1, UNSOLICITED_TICKET:1 |
| Umbrella | PEER_CONNECTION_WITHOUT_VALID_REPLY | 2 | 2 | 0 | PRIOR_SESSION_TICKET:1, one timeout |
| Halo | PEER_CONNECTION_WITHOUT_VALID_REPLY | 1 | 1 | 0 | one timeout |
| Purple Rain | PEER_CONNECTION_WITHOUT_VALID_REPLY | 6 | 6 | 0 | UNSOLICITED_TICKET:6 |

All seven reported NO_OVERLAP in the server policy-notice audit and zero budget-skipped queries. That is not proof that server-side filtering is absent. Do not accept stale/unsolicited tickets to improve coverage. A recorded prior-session ticket is diagnostic, not current-request authorization. The first three rounds reproduced all six V1 positive controls, while the number of admitted offers varied. Three rounds are independent observations, not replay of the same sample across dates. The pending cases were not rerun in rounds two or three.

Next discovery experiment (not executed): isolated local protocol fixture with delayed prior-session replies, unknown tickets, current valid replies and unsupported server offer types; compare current exclusive sessions with a bounded correlation-window design, only if the fixture demonstrates a missed valid current response. No new network retries, policy relaxations or budget increases until a discriminating result.

## Fourth focused live (46425446816, c21665d9)

416 retained offers, six FOUND, V1 6/6, V2 2/6, narrow FLAC and variants 3/6, normalized 4/6. God's Menu and Whitney recovered on same V1 offer; Growl and I preserve baseline. Magnetic 28 eligible: 22 baseline labels, 5 normalized, 1 ARTIST_UNPROVEN ("02 - Magnetic.flac", year-decorated album shape); 27 at 44.1 kHz, 1 at 192 kHz. Tick-Tack 34 eligible: 22 baseline, 11 normalized, 1 ARTIST_UNPROVEN ("05 - Tick-Tack.flac", year-decorated album shape), all 129 s/44.1 kHz. Distinct peer count not exported. Exact paths unavailable. New isolated quarantine counterfactual excludes at most one unknown-artist numbered exact-title offer, never selects it, requires >=3 distinct retained peer keys and consistent explicit positions; technical outliers still block. No production integration or independent audio judgment. Test of delayed/unknown/current tickets #46425713071 GREEN, no actual latency simulation.

## Fifth focused live (46442359271, 75594dc0)

509 retained offers, six FOUND. V1 6/6, V2 2/6, narrow and variants 3/6, normalized 4/6, quarantine 5/6. Tick-Tack increment: 35 eligible (23 baseline labels, 11 normalized, one unknown artist), quarantined offer not selected; same V1 offer. God's Menu and both V2 baseline controls preserve V1 selection; Whitney remains provisional, different V1 offer. Magnetic 32 eligible, all 160 s; 31 at 44.1 kHz, one at 192 kHz/24-bit (02 Magnetic.flac, baseline compatible, exact album hint), 27 baseline labels, four normalized, one unknown artist (44.1 kHz). No acoustic judgment; count of distinct peer keys not exported. Separate standard-rate experiment for ordinary LOSSLESS only: allow two rates, one standard 44.1/48 kHz, one single 24-bit high-rate FLAC with supported explicit matching position; all eligible offers retain technical/duration and identity checks, including high-rate offer. At least three distinct peer keys in the selectable standard-rate cohort; never prefer by rate for CUSTOM/HI_RES, never retry across rates. A high-rate source is not deemed wrong or inferior. Synthetic gates pending; no new live yet.

## Sixth focused live (46457202314, d8993d43)
Actual artifacts 15397473827 and 15397252697, read TSV/JSONL: 400 offers, V1 6/6, V2 2/6, narrow/variants 3/6, normalized 4/6, quarantine 5/6, standard-rate 6/6. Magnetic 22 eligible, 21 at 44.1 kHz (one ARTIST_UNPROVEN), one at 192 kHz/24-bit with supported label; standard-rate selects 44.1 kHz/16-bit/160s FLAC, different V1 offer. Tick-Tack 35 eligible, quarantine and standard-rate select same offer as each other, different V1 offer (16-bit vs V1 24-bit). Whitney also different V1 offer. No audio bytes transferred, independent correctness not measured. All seven strategies compared on same sample. Next: broaden to nine pending cases, retain original controls; no production promotion.
Offline receipt unit contracts GREEN (46458117724, 46458859434), Android instrumentation RED (46458117874, 46458859293: expected OBSERVED but INTEGRITY_FAILED even for intact fixtures). Exact underlying integrity branch was not reported. Replace numeric-only temp-name assumption and use newByteChannel with NOFOLLOW_LINKS, keep all digest/path/file-type checks, report typed diagnostic only. Re-run before integrating.

## Broad follow-up
Android receipt run 46465632209 executed all four tests successfully (OK (4 tests), INSTRUMENTATION_CODE -1), but the shell gate still required OK (3 tests). Canonical contracts 46465632127 GREEN. Fix exact expected count and validate success marker/failure status; re-run offline. Retake frozen nine pending cases alongside the six positive controls using controls123; no changes to search strategy or authorization. Control summary now separately counts V1, V2 baseline, standard-rate combined and evidence recovery per group. No inference of acoustic correctness or new corpus coverage from controls.

## Broad live 46467433737 — actual candidate evidence
Read retained candidate JSONL artifact 15402852937. VERY NICE: 14 offers, five independently quality-eligible with RELEASE_CONTEXT as the sole missing reason (all READY, all 192 s, three 44.1 kHz/16-bit and two 96 kHz/24-bit); one further context-only candidate fails quality. Love Shot: 66 offers, eleven quality-eligible with RELEASE_CONTEXT as sole missing reason (ten READY, one UNKNOWN; all FLAC 44.1 kHz/16-bit, nine 200 s and two 204 s). Five further quality-eligible offers have title/artist/context ambiguity, including explicit Chinese-version/bilingual labels; do not infer version equivalence. Four identity-eligible offers fail quality, not recoverable by context. Counts are offers, not distinct peers. Partial/absent/disjoint folder labels do not establish an album alias, alternate release or recording identity. No peer paths/keys in artifacts; no actual folder probe or acoustic verification. Planner 43025cbb narrows folder budget to context-only, CI 46469779398 224 tests, two legacy tests failed because their fixtures expected unknown-artist folder probes. Preserve positive grouping tests with explicit artist labels and add negative old-fixture case. Android receipt gate #46470012918 GREEN.
