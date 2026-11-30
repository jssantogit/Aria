# Acquisition V2 — frozen offline comparison v1

Status: controlled test corpus, not a live result.

Source: Actions run 46315889200, candidate artifact 15332526915, examined
2026-11-30. Its three JSONL files contain 585 retained candidate reports
(180 + 213 + 192), eight cases with offers. The two unresolved cases with
offers are VERY NICE (18) and Love Shot (67). The archive contains sanitized
basenames, declared format, duration, bitrate, sample rate, bit depth,
availability tier and V1 decision diagnostics. It does not preserve full
directory context, byte size, original raw replies, peer identity, or
independent musical truth. It cannot be faithfully replayed as raw Choice
objects. Never invent missing source evidence or derive truth from V1.

The frozen 24-case JUnit corpus uses constructed offers, inspired by these
failure shapes, with labels fixed at fixture construction. It measures
metadata-level decision correctness under controlled assumptions, not
verified audio, master, real peer availability, or end-to-end coverage.
The declared corpus labels are not transferred into the catalog or ledger.

P: compatible controls; N: deliberate incompatible controls; A: competing
offers and declared equivalence; U: unknown cases inspired by observed
filename/album patterns. UNKNOWN is never counted as a correct selection.
The suite uses the same collector and differential replay for both versions.
It prints case IDs and aggregate metrics, no peer paths or raw names.

Future faithful replay needs an independently authorized, sanitized
observation format that preserves necessary evidence without storing
private paths or credentials. Independent judgments must identify their
scope (recording, version, release context, technical quality); unverified
audio remains unknown. Separate live discovery coverage from selection
precision and from durable publication. No new live triggered by this suite.
