#!/usr/bin/env bash
set -euo pipefail
source scripts/acquisition_live_install.sh
aria_install_live_apks
adb shell am instrument -w -r \
  -e class com.music.aria.acquisition.offline.A0V2LocalReceiptInstrumentedTest \
  com.dev.aria.test/androidx.test.runner.AndroidJUnitRunner \
  > acquisition-v2-receipt-result.txt 2>&1
cat acquisition-v2-receipt-result.txt
# Require the exact four test methods in the frozen Android suite.
grep -Eq '^OK \(4 tests\)[[:space:]]*
 acquisition-v2-receipt-result.txt
grep -Eq '^INSTRUMENTATION_CODE: -1[[:space:]]*
 acquisition-v2-receipt-result.txt
if grep -Eq '^(FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -[12])' acquisition-v2-receipt-result.txt; then
  exit 1
fi
