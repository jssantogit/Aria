#!/usr/bin/env bash
set -euo pipefail

validate_result() {
  local report="$1"
  grep -Eq '^OK \(4 tests\)[[:space:]]*$' "$report" || return 1
  grep -Eq '^INSTRUMENTATION_CODE: -1[[:space:]]*$' "$report" || return 1
  if grep -Eq '^(FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -[12])' "$report"; then
    return 1
  fi
  return 0
}
if [[ "$#" == 2 && "$1" == "--validate-result" ]]; then
  validate_result "$2"
  exit
fi
source scripts/acquisition_live_install.sh
aria_install_live_apks
adb shell am instrument -w -r \
  -e class com.music.aria.acquisition.offline.A0V2LocalReceiptInstrumentedTest \
  com.dev.aria.test/androidx.test.runner.AndroidJUnitRunner \
  > acquisition-v2-receipt-result.txt 2>&1
cat acquisition-v2-receipt-result.txt
validate_result acquisition-v2-receipt-result.txt
