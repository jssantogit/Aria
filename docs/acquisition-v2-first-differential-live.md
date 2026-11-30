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
