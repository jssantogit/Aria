#!/usr/bin/env bash
set -euo pipefail
source scripts/acquisition_live_install.sh
aria_install_live_apks
adb shell am instrument -w -r \
  -e class com.music.aria.acquisition.offline.A0V2LocalReceiptInstrumentedTest \
  com.dev.aria.test/androidx.test.runner.AndroidJUnitRunner \
  > acquisition-v2-receipt-result.txt 2>&1
cat acquisition-v2-receipt-result.txt
grep -q 'OK (3 tests)' acquisition-v2-receipt-result.txt
