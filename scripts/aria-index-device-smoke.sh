#!/usr/bin/env bash
set -euo pipefail
apk="$(find app/build/outputs/apk/dev/debug -maxdepth 1 -name '*x86_64*.apk' -type f -print -quit)"
testapk="$(find app/build/outputs/apk/androidTest/dev/debug -name '*.apk' -type f -print -quit)"
test -n "$apk" && test -n "$testapk"
adb install -r "$apk"
adb install -r "$testapk"
# Mint a bounded session. Stream it into the ephemeral emulator app sandbox;
# don't put credentials in an argument, file artifact, output, or APK.
trap 'adb shell run-as com.dev.aria rm -f files/aria-live-session.json >/dev/null 2>&1 || true' EXIT
node --input-type=module <<'JS' | adb shell -T "run-as com.dev.aria sh -c 'mkdir -p files; umask 077; cat > files/aria-live-session.json'"
const r=await fetch('https://aria-index-gateway.joaoprs2007.workers.dev/v1/login',{
  method:'POST',redirect:'error',headers:{'Content-Type':'application/json'},
  body:JSON.stringify({username:process.env.ARIA_INDEX_LIVE_USERNAME,password:process.env.ARIA_INDEX_LIVE_PASSWORD})
});
if(r.status!==200)throw Error('live smoke login status '+r.status);
const s=await r.json();
if(!/^aria_s1\./.test(s.token)||!/^aria_r1\./.test(s.refresh_token))throw Error('live smoke session invalid');
process.stdout.write(JSON.stringify(s));
JS
adb logcat -c
adb shell am instrument -w -e class com.music.aria.AriaIndexGatewayDeviceSmokeTest com.dev.aria.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/aria-device-result.txt"
grep -F 'OK (1 test)' "$RUNNER_TEMP/aria-device-result.txt"
adb logcat -d -s AriaIndexDeviceSmoke:I | grep -F 'ARIA_ANDROID_DEVICE_FRAMED_VERIFIED'
