#!/usr/bin/env bash
# Run the updater suite on a disposable emulator with the CI signing identity.
set -euo pipefail
umask 077

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.."
: "${UPDATER_CI_LOGS:?Set the CI log directory}"
: "${WUMING_CONFIG_FILE:?Set the ephemeral signing configuration path}"
: "${UPDATER_BUILD_TOOLS:?Set the Android build-tools version}"
sdk="${ANDROID_HOME:?Set ANDROID_HOME}"
mkdir -p "$UPDATER_CI_LOGS"

mapfile -t devices < <("$sdk/platform-tools/adb" devices | awk '$2 == "device" && $1 ~ /^emulator-[0-9]+$/ {print $1}')
if [[ ${#devices[@]} != 1 ]]; then
    echo 'Updater CI needs exactly one connected Android emulator.' >&2
    exit 1
fi
adb=("$sdk/platform-tools/adb" -s "${devices[0]}")
[[ $("${adb[@]}" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
abis=$("${adb[@]}" shell getprop ro.product.cpu.abilist | tr -d '\r')
if [[ ,$abis, != *,arm64-v8a,* ]]; then
    echo "The emulator cannot run the ARM64 player APK. Supported ABIs: $abis" >&2
    exit 1
fi

out=app/build/outputs/apk
app="$out/leanbackArm64_v8a/verification"
runner="$out/androidTest/leanbackArm64_v8a/verification"
tools="$sdk/build-tools/$UPDATER_BUILD_TOOLS"
work=$(mktemp -d)
trap 'timeout 15 "${adb[@]}" logcat -d -s AndroidRuntime UpdateDownload UpdateFallbackSmoke > "$UPDATER_CI_LOGS/updater-logcat.txt" || true; rm -rf -- "$work"' EXIT

readarray -t artifacts < <(python3 - "$app" "$runner" "$work" <<'PY'
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

app, runner, work = map(Path, sys.argv[1:])
player = json.loads((app / 'output-metadata.json').read_text())
test = json.loads((runner / 'output-metadata.json').read_text())
player_apk, = player['elements']
test_apk, = test['elements']
package = player['applicationId']
assert package.endswith('.verification') and test['applicationId'] == package + '.test'
manifest = ET.Element('manifest', {'package': package, 'xmlns:android': 'http://schemas.android.com/apk/res/android',
                                   'android:versionCode': str(player_apk['versionCode'] + 1)})
ET.SubElement(manifest, 'uses-sdk', {'android:minSdkVersion': '26'})
ET.SubElement(manifest, 'application', {'android:hasCode': 'false', 'android:label': 'Updater CI fixture'})
ET.ElementTree(manifest).write(work / 'AndroidManifest.xml', encoding='utf-8')
print(package)
print(app / player_apk['outputFile'])
print(runner / test_apk['outputFile'])
PY
)
[[ ${#artifacts[@]} == 3 ]]
package=${artifacts[0]}
"$tools/aapt2" link -I "$sdk/platforms/android-37.0/android.jar" \
    --manifest "$work/AndroidManifest.xml" -o "$work/unsigned.apk"
PYTHONPATH=scripts python3 - "$tools/apksigner" "$work" <<'PY'
import os
from pathlib import Path
import subprocess
import sys

from user_config import read_config

signer, work = map(Path, sys.argv[1:])
signing = read_config()['signing']
env = dict(os.environ, UPDATER_CI_STORE_PASS=signing['storePassword'], UPDATER_CI_KEY_PASS=signing['keyPassword'])
subprocess.run([str(signer), 'sign', '--ks', signing['storeFile'], '--ks-type', signing['storeType'],
                '--ks-key-alias', signing['keyAlias'], '--ks-pass', 'env:UPDATER_CI_STORE_PASS',
                '--key-pass', 'env:UPDATER_CI_KEY_PASS', '--v4-signing-enabled', 'false',
                '--out', str(work / 'fixture.apk'), str(work / 'unsigned.apk')], env=env, check=True)
PY

"${adb[@]}" install "${artifacts[1]}"
"${adb[@]}" install "${artifacts[2]}"
"${adb[@]}" shell input keyevent KEYCODE_WAKEUP
"${adb[@]}" shell wm dismiss-keyguard
"${adb[@]}" shell -T "run-as $package sh -c 'test ! -e cache/update-controls-fixture.apk && cat > cache/update-controls-fixture.apk'" < "$work/fixture.apk"
checksum=$(sha256sum "$work/fixture.apk" | cut -d' ' -f1)
log="$UPDATER_CI_LOGS/instrumentation.txt"
if ! timeout 180 "${adb[@]}" shell -T am instrument -w -r \
    -e class com.wuming.android.tv.update.InstalledUpdateControlsTest -e fixture_sha "$checksum" \
    "$package.test/com.wuming.android.tv.ui.ForegroundSmokeRunner" | tee "$log" ||
    ! grep -Fxq 'OK (3 tests)' "$log"; then
    timeout 15 "${adb[@]}" shell dumpsys window displays > "$UPDATER_CI_LOGS/emulator-windows.txt" || true
    exit 1
fi
