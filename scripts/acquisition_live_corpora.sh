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
  rm -f acquisition-live-report.tsv acquisition-live-search.tsv acquisition-live-candidates.jsonl
  mkdir -p "$root/$corpus"
  echo "=== Frozen corpus: $corpus ==="
  ARIA_LIVE_CORPUS="$corpus" ARIA_LIVE_CASES="$cases" bash scripts/acquisition_live_selection.sh || rc=$?
  for f in acquisition-live-report.tsv acquisition-live-search.tsv acquisition-live-candidates.jsonl; do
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
