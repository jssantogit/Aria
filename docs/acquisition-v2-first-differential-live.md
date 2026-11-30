# Acquisition V2 — first differential live

Run 46385832150 (bd39c194), read-only, 15 frozen cases. Successful telemetry does not establish correctness.

* 6 controls: V1 selected 6; V2 selected the same offer for Growl and I; V2 abstained for God's Menu, Magnetic, Tick-Tack and I Will Always Love You (AMBIGUOUS_CLAIMS).
* 9 pending: 7 no retained offers; VERY NICE and Love Shot had retained offers but both policies abstained. No new recovery established.
* Four ambiguous controls: God's Menu 4 eligible FLAC (167 s, 44.1 kHz, 16 bit); Whitney 4 eligible FLAC (271 s, 44.1 kHz, 16 bit); Magnetic 27 eligible FLAC (160 s, 44.1 kHz, 24 at 16 bit and 3 at 24 bit); Tick-Tack 31 eligible, mixed FLAC depths and WAV.
* Candidate artifact has sanitized filenames and declarations but not original byte counts, peer keys or paths. Cannot reconstruct faithful live replay or independently label recordings.
* First narrow experiment: distinct FLAC compression/file sizes with equal declared duration, PCM rate/depth, complete ordered artist/title evidence and consistent single-disc positions. No cross-codec/depth inference, no acoustic/master claim, no cross-encode retries. Synthetic fixtures only; evaluate against future live before activation.
* Ordered audit frozen replay 46387571892: 9 correct, 0 wrong, 0 unjudged, 15 abstentions; same selection as baseline V2 in 24 synthetic cases (2 signal downgrades).
