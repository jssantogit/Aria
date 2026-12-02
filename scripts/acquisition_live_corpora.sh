#!/usr/bin/env bash
set -euo pipefail
umask 077
# One authenticated account: serialize network sessions while reporting each
# frozen corpus independently. Never let a failed corpus skip the next one.
root=acquisition-live-results
mkdir -p "$root"
printf 'corpus\texit_code\tstatus\n' > "$root/run-status.tsv"
failed=0
observed=0
run_corpus() {
  local corpus="$1" cases="$2" rc=0 f
  rm -f acquisition-live-report.tsv acquisition-live-search.tsv acquisition-live-candidates.jsonl acquisition-live-recovery.tsv acquisition-live-recovery-candidates.tsv
  mkdir -p "$root/$corpus"
  echo "=== Frozen corpus: $corpus ==="
  ARIA_LIVE_CORPUS="$corpus" ARIA_LIVE_CASES="$cases" bash scripts/acquisition_live_selection.sh || rc=$?
  for f in acquisition-live-report.tsv acquisition-live-search.tsv acquisition-live-candidates.jsonl acquisition-live-recovery.tsv acquisition-live-recovery-candidates.tsv; do
    if [[ -f "$f" ]]; then mv "$f" "$root/$corpus/$f"; fi
  done
  local status=FAILED
  if (( rc == 0 )); then
    status=OBSERVED
    observed=1
  elif (( rc == 2 )); then
    status=NO_PEER_OBSERVATIONS
  else
    failed=1
  fi
  printf '%s\t%s\t%s\n' "$corpus" "$rc" "$status" >> "$root/run-status.tsv"
}
case "${ARIA_LIVE_CORPUS:-kpop1}" in
  pending123)
    # Counterbalance previous order; preserve exactly the nine frozen IDs.
    # The previously stale-ticket-heavy track now runs before Love Shot.
    run_corpus kpop1 seventeen_very_nice,lesserafim_antifragile
    run_corpus mixed2 gaga_bad_romance,mj_bad,exo_love_shot
    run_corpus mixed3 adele_hello,rihanna_umbrella,beyonce_halo,prince_purple_rain
    ;;
  lossless_controls)
    # Reproduce the six positive controls; no repeated pending searches.
    run_corpus kpop1 straykids_gods_menu,illit_magnetic
    run_corpus mixed2 exo_growl,illit_tick_tack
    run_corpus mixed3 whitney_i_will_always_love_you,taeyeon_i
    ;;
  controls123)
    # Bracket the unresolved cases with previously selected positive controls.
    # These six controls are frozen corpus members, not new coverage slots.
    run_corpus kpop1 straykids_gods_menu,seventeen_very_nice,lesserafim_antifragile,illit_magnetic
    run_corpus mixed2 exo_growl,gaga_bad_romance,mj_bad,exo_love_shot,illit_tick_tack
    run_corpus mixed3 whitney_i_will_always_love_you,adele_hello,rihanna_umbrella,beyonce_halo,prince_purple_rain,taeyeon_i
    # A separate typed summary prevents control successes from being counted
    # as recovered pending cases. No filenames or account data here.
    if ! python3 - "$root" <<'PY'
import csv, pathlib, sys
root = pathlib.Path(sys.argv[1])
controls = {
    "straykids_gods_menu", "illit_magnetic", "exo_growl", "illit_tick_tack",
    "whitney_i_will_always_love_you", "taeyeon_i"
}
pending = {
    "seventeen_very_nice", "lesserafim_antifragile", "gaga_bad_romance",
    "mj_bad", "exo_love_shot", "adele_hello", "rihanna_umbrella",
    "beyonce_halo", "prince_purple_rain"
}
rows = []
for corpus in ("kpop1", "mixed2", "mixed3"):
    path = root / corpus / "acquisition-live-report.tsv"
    if path.is_file():
        with path.open(newline="") as f:
            rows.extend(csv.DictReader(f, delimiter="\t"))
ids = [row["case"] for row in rows]
if len(ids) != 15 or set(ids) != controls | pending:
    raise SystemExit("Incomplete control experiment")
with (root / "control-status.tsv").open("w", newline="") as f:
    writer = csv.writer(f, delimiter="\t", lineterminator="\n")
    writer.writerow(["group", "cases", "observed", "selected", "no_reply", "v2_provisional", "standard_rate_combined", "recover_evidence", "v2_abstained"])
    for name, group in (("CONTROL", controls), ("PENDING", pending)):
        subset = [row for row in rows if row["case"] in group]
        writer.writerow([name, len(subset),
            sum(row["search"] in {"FOUND", "SCREENED_OUT"} for row in subset),
            sum(row["decision"] == "SELECTED" for row in subset),
            sum(row["search"] == "NO_REPLY" for row in subset),
            sum(row["v2_status"] == "PROVISIONAL" for row in subset),
            sum(row["v2_status"] == "PROVISIONAL" or
                row["standard_rate_reason"] == "COMPATIBLE_DECLARATIONS" for row in subset),
            sum(row["v2_status"] == "RECOVER_EVIDENCE" for row in subset),
            sum(row["v2_status"] == "ABSTAIN" and
                row["standard_rate_reason"] != "COMPATIBLE_DECLARATIONS" for row in subset)])
if not any(row["case"] in controls and row["decision"] == "SELECTED" for row in rows):
    raise SystemExit("No positive control reproduced")
PY
    then failed=1; fi
    if [[ -f "$root/control-status.tsv" ]]; then cat "$root/control-status.tsv"; fi
    ;;
  batch123)
    run_corpus kpop1 lesserafim_antifragile,straykids_gods_menu,seventeen_very_nice
    run_corpus mixed2 ''
    run_corpus mixed3 ''
    ;;
  kpop1|mixed2|mixed3)
    run_corpus "$ARIA_LIVE_CORPUS" "${ARIA_LIVE_CASES:-}"
    ;;
  *) echo 'Unknown frozen corpus'; exit 1 ;;
esac
cat "$root/run-status.tsv"
if (( observed == 0 )); then
  echo "No real peer observations across the entire live."
  failed=1
fi
exit "$failed"
