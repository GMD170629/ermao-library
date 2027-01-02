#!/usr/bin/env bash

set -euo pipefail

startup_stage=build
app_id=com.ermao.library.releasecheck
capture_failure() {
  status=$?
  trap - EXIT
  if [[ "$status" != 0 ]]; then
    echo "Android validation failed during $startup_stage (exit $status)." >&2
    report_dir=androidApp/build/reports/androidTests/manual
    mkdir -p "$report_dir"
    adb shell dumpsys activity activities > "$report_dir/startup-activity.txt" 2>&1 || echo 'Could not capture activities.' >&2
    adb logcat -d -b crash > "$report_dir/startup-crash.txt" 2>&1 || echo 'Could not capture crash log.' >&2
    adb shell uiautomator dump /sdcard/mobile-stage-1.xml || echo 'Could not dump startup UI.' >&2
    adb shell cat /sdcard/mobile-stage-1.xml > "$report_dir/startup-ui.xml" 2>&1 || echo 'Could not capture startup UI.' >&2
  fi
  exit "$status"
}
trap capture_failure EXIT

if [[ ${1:-} != --test-installed ]]; then
  native_tasks=()
  if [[ ${1:-} == --install-only ]]; then
    native_tasks=(:chapterCore:buildHostJni externalNativeBuildRelease)
  fi
  ./gradlew -I test-support/release-live/android-ui.init.gradle -PisolatedDebugTests=true "${native_tasks[@]}" :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest
  adb install -r -t androidApp/build/outputs/apk/debug/androidApp-debug.apk
  adb install -r -t androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk
  if [[ ${1:-} == --install-only ]]; then exit 0; fi
fi

instrumentation_args=()
startup_stage=instrumentation
if [[ "${RUN_FULL_ANDROID_REGRESSION:-false}" == "true" ]]; then
  echo 'Running complete Android instrumented regression.'
else
  instrumentation_args=(
    -e class
    'com.ermao.library.AndroidShellSmokeTest,com.ermao.library.features.reader.infrastructure.ReaderSafetyConformanceInstrumentedTest'
  )
fi

mkdir -p androidApp/build/reports/androidTests/manual
adb shell am instrument -w -r \
  "${instrumentation_args[@]}" \
  "$app_id.test/androidx.test.runner.AndroidJUnitRunner" \
  | tee androidApp/build/reports/androidTests/manual/instrumentation.txt
grep -q 'OK (' androidApp/build/reports/androidTests/manual/instrumentation.txt
if grep -q 'FAILURES!!!' androidApp/build/reports/androidTests/manual/instrumentation.txt; then
  exit 1
fi

mkdir -p androidApp/build/reports/reader-safety-conformance
startup_stage=safety-conformance
adb exec-out run-as "$app_id" \
  cat files/reader-safety-conformance/android.json \
  > androidApp/build/reports/reader-safety-conformance/android.json
test -s androidApp/build/reports/reader-safety-conformance/android.json
python3 ../../packages/reader-contracts/verify-reader-safety-conformance.py \
  --require-consumer ANDROID \
  androidApp/build/reports/reader-safety-conformance/android.json

launch_time="$(adb shell date +%s | tr -d '\r')"
startup_stage=cold-start-process
adb shell am force-stop "$app_id"
adb shell monkey -p "$app_id" -c android.intent.category.LAUNCHER 1
app_started=false
for attempt in $(seq 1 20); do
  if app_pid="$(adb shell pidof "$app_id" 2>/dev/null)" \
    && grep -E '[0-9]+' <<<"$app_pid" >/dev/null; then
    app_started=true
    break
  fi
  sleep 1
done
test "$app_started" = true

package_dump="$(adb shell dumpsys package "$app_id")"
startup_stage=package-version
expected_code="$(sed -n 's/^[[:space:]]*versionCode = \([0-9]*\).*/\1/p' androidApp/build.gradle.kts)"
expected_version="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' androidApp/build.gradle.kts)"
test -n "$expected_code" && test -n "$expected_version"
grep -E "versionCode=$expected_code([[:space:]]|$)" <<<"$package_dump" >/dev/null
grep -Fx "    versionName=$expected_version" <<<"$package_dump" >/dev/null

app_ready=false
launcher_recovered=false
startup_stage=login-screen
for attempt in $(seq 1 20); do
  # The API 36 emulator can leave Quickstep's ANR dialog over the running app.
  # Recover that exact system process once; never dismiss an application ANR.
  if [[ "$launcher_recovered" == false ]] \
    && adb shell dumpsys activity activities \
      | grep -E 'mCurrentFocus=.*Application Not Responding: com\.android\.launcher3\}' >/dev/null; then
    echo 'Recovering the emulator Quickstep ANR blocking the login screen.'
    adb shell am force-stop com.android.launcher3
    launcher_recovered=true
  fi
  if adb shell uiautomator dump /sdcard/mobile-stage-1.xml >/dev/null \
    && ui_dump="$(adb shell cat /sdcard/mobile-stage-1.xml)" \
    && grep -F -e 'content-desc="IP address or domain"' -e 'content-desc="IP 地址或域名"' <<<"$ui_dump" >/dev/null \
    && grep -F -e 'text="Scan to sign in"' -e 'text="扫码登录"' <<<"$ui_dump" >/dev/null; then
    app_ready=true
    break
  fi
  sleep 1
done
test "$app_ready" = true

crash_log="$(adb logcat -d -b crash -T "$launch_time.000")"
startup_stage=crash-check
if grep 'FATAL EXCEPTION' <<<"$crash_log" >/dev/null; then
  printf '%s\n' "$crash_log"
  exit 1
fi
