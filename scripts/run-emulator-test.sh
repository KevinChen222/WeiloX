#!/usr/bin/env bash
set -euo pipefail

# One-click local Android Emulator & full JVM unit-test verification script for AmPlayer.
# Invoked via: bash scripts/run-emulator-test.sh
# Strictly targets the requested local emulator (ADB_SERIAL / --serial, default emulator-5554),
# never falls back to another online emulator, and never touches physical devices.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
export ANDROID_SDK_ROOT="${ANDROID_HOME}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}"
export PATH="${JAVA_HOME}/bin:${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${ANDROID_HOME}/emulator:${PATH}"

EXPLICIT_SERIAL=0
EXPLICIT_AVD=0
if [[ -n "${ADB_SERIAL:-}" ]]; then
    EXPLICIT_SERIAL=1
fi
if [[ -n "${AVD_NAME:-}" ]]; then
    EXPLICIT_AVD=1
fi

AVD_NAME="${AVD_NAME:-amplayer_api35}"
ADB_SERIAL="${ADB_SERIAL:-emulator-5554}"
APP_ID="com.amplayer.navidrome"
MAIN_ACTIVITY="${APP_ID}/.MainActivity"
BOOT_TIMEOUT_SECONDS="${BOOT_TIMEOUT_SECONDS:-240}"
OUTPUT_DIR="${OUTPUT_DIR:-${PROJECT_ROOT}/build/emulator-test-artifacts}"
SKIP_UNIT_TESTS="${SKIP_UNIT_TESTS:-0}"
SKIP_BUILD="${SKIP_BUILD:-0}"
KEEP_EMULATOR="${KEEP_EMULATOR:-0}"
NO_BOOT="${NO_BOOT:-0}"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --avd)
            if [[ $# -lt 2 ]]; then
                echo "ERROR: --avd requires a value" >&2
                exit 1
            fi
            AVD_NAME="$2"
            EXPLICIT_AVD=1
            shift 2
            ;;
        --serial)
            if [[ $# -lt 2 ]]; then
                echo "ERROR: --serial requires a value" >&2
                exit 1
            fi
            ADB_SERIAL="$2"
            EXPLICIT_SERIAL=1
            shift 2
            ;;
        --output-dir)
            if [[ $# -lt 2 ]]; then
                echo "ERROR: --output-dir requires a value" >&2
                exit 1
            fi
            OUTPUT_DIR="$2"
            shift 2
            ;;
        --skip-unit-tests)
            SKIP_UNIT_TESTS=1
            shift
            ;;
        --skip-build)
            SKIP_BUILD=1
            shift
            ;;
        --keep-emulator)
            KEEP_EMULATOR=1
            shift
            ;;
        --no-boot)
            NO_BOOT=1
            shift
            ;;
        -h|--help)
            cat <<'EOF'
Usage: bash scripts/run-emulator-test.sh [options]
  --avd <name>         AVD name to boot if the target emulator is not online (default: amplayer_api35)
  --serial <id>        Exact target emulator serial matching ^emulator-[0-9]+$ (default: emulator-5554)
  --output-dir <path>  Directory for screenshots, logcat, and dumpsys outputs
  --skip-unit-tests    Skip all-module JVM unit tests before emulator verification
  --skip-build         Skip assembling Release/Debug APKs before installing
  --keep-emulator      Do not shut down an emulator started by this script
  --no-boot            Fail instead of booting an AVD when the target emulator is offline
EOF
            exit 0
            ;;
        *)
            echo "Unknown option: $1" >&2
            exit 1
            ;;
    esac
done

if [[ ! "${ADB_SERIAL}" =~ ^emulator-[0-9]+$ ]]; then
    echo "ERROR: ADB_SERIAL ('${ADB_SERIAL}') must match '^emulator-[0-9]+$' to prevent touching physical devices." >&2
    exit 1
fi

mkdir -p "${OUTPUT_DIR}"

EMULATOR_PID=""
STARTED_BY_SCRIPT=0
STARTED_SERIAL=""
SERIAL="${ADB_SERIAL}"

log() {
    echo "[emulator-test] $(date '+%H:%M:%S') $*"
}

is_emulator_online() {
    local target="$1"
    adb devices | awk -v s="${target}" 'NR>1 && $1==s && $2=="device" {found=1} END {exit !found}'
}

cleanup() {
    local exit_code=$?
    if [[ "${STARTED_BY_SCRIPT}" -eq 1 && "${KEEP_EMULATOR}" -ne 1 ]]; then
        log "Shutting down script-started emulator (${STARTED_SERIAL:-pid=${EMULATOR_PID}})..."
        if [[ -n "${STARTED_SERIAL}" ]] && is_emulator_online "${STARTED_SERIAL}"; then
            adb -s "${STARTED_SERIAL}" emu kill >/dev/null 2>&1 || true
        fi
        if [[ -n "${EMULATOR_PID}" ]] && kill -0 "${EMULATOR_PID}" 2>/dev/null; then
            for _ in $(seq 1 20); do
                if ! kill -0 "${EMULATOR_PID}" 2>/dev/null; then
                    break
                fi
                sleep 1
            done
            if kill -0 "${EMULATOR_PID}" 2>/dev/null; then
                log "Force-stopping emulator PID ${EMULATOR_PID}"
                kill -9 "${EMULATOR_PID}" 2>/dev/null || true
            fi
        fi
        log "Emulator stopped."
    fi
    exit "${exit_code}"
}
trap cleanup EXIT INT TERM

wait_for_boot() {
    local serial="$1"
    local elapsed=0

    log "Waiting for ${serial} to complete Android boot (timeout ${BOOT_TIMEOUT_SECONDS}s)..."
    adb -s "${serial}" wait-for-device

    while [[ "${elapsed}" -lt "${BOOT_TIMEOUT_SECONDS}" ]]; do
        local boot_completed
        boot_completed="$(adb -s "${serial}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n')"
        local pm_ready
        pm_ready="$(adb -s "${serial}" shell pm path android 2>/dev/null | tr -d '\r\n' || true)"

        if [[ "${boot_completed}" == "1" && -n "${pm_ready}" ]]; then
            log "Device ${serial} boot completed in ${elapsed}s."
            return 0
        fi
        sleep 2
        elapsed=$((elapsed + 2))
    done

    echo "ERROR: Timed out waiting for ${serial} to finish booting." >&2
    return 1
}

configure_device_for_tests() {
    local serial="$1"
    log "Disabling animations and waking screen on ${serial}..."
    adb -s "${serial}" shell settings put global window_animation_scale 0
    adb -s "${serial}" shell settings put global transition_animation_scale 0
    adb -s "${serial}" shell settings put global animator_duration_scale 0
    adb -s "${serial}" shell svc power stayon true || true
    adb -s "${serial}" shell input keyevent KEYCODE_WAKEUP || true
    adb -s "${serial}" shell wm dismiss-keyguard || true
}

tap_node_by_text() {
    local serial="$1"
    local target_text="$2"
    local dump_xml="${OUTPUT_DIR}/window_dump.xml"

    adb -s "${serial}" shell uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1
    adb -s "${serial}" pull /sdcard/window_dump.xml "${dump_xml}" >/dev/null 2>&1

    local coords
    coords="$(python3 - "${dump_xml}" "${target_text}" <<'PY'
import re, sys, xml.etree.ElementTree as ET

xml_path, needle = sys.argv[1], sys.argv[2]
tree = ET.parse(xml_path)
root = tree.getroot()
for node in root.iter('node'):
    text = node.attrib.get('text', '') or ''
    desc = node.attrib.get('content-desc', '') or ''
    if needle in text or needle in desc:
        bounds = node.attrib.get('bounds', '')
        m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', bounds)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
            sys.exit(0)
sys.exit(1)
PY
)"
    if [[ -z "${coords}" ]]; then
        return 1
    fi
    log "Tapping '${target_text}' at (${coords})..."
    # shellcheck disable=SC2086
    adb -s "${serial}" shell input tap ${coords}
}

capture_screenshot() {
    local serial="$1"
    local dest="$2"
    adb -s "${serial}" exec-out screencap -p > "${dest}"
    log "Saved screenshot: ${dest}"
}

check_no_fatal_crash() {
    local log_file="$1"
    local label="$2"
    if grep -qE "FATAL EXCEPTION|Fatal signal" "${log_file}"; then
        echo "ERROR: Crash detected in ${label} logcat (${log_file})!" >&2
        grep -n -C 10 -E "FATAL EXCEPTION|Fatal signal" "${log_file}" >&2 || true
        return 1
    fi
    log "Zero fatal crashes verified in ${label} logcat."
}

cd "${PROJECT_ROOT}"

# 0. Run all-module JVM unit tests first (fast feedback before booting emulator)
if [[ "${SKIP_UNIT_TESTS}" -ne 1 ]]; then
    log "Running all-module JVM unit tests (verifyJvm)..."
    bash ./gradlew verifyJvm --no-daemon
fi

# 1. Reuse the exact requested emulator or boot strictly onto its port (never fall back to other devices)
adb start-server >/dev/null
if is_emulator_online "${ADB_SERIAL}"; then
    SERIAL="${ADB_SERIAL}"
    log "Reusing online emulator: ${SERIAL}"
else
    if [[ "${NO_BOOT}" -eq 1 ]]; then
        echo "ERROR: Target emulator '${ADB_SERIAL}' is not online (--no-boot enabled). Refusing to target any other emulator." >&2
        exit 1
    fi
    if [[ "${EXPLICIT_SERIAL}" -eq 1 && "${EXPLICIT_AVD}" -ne 1 ]]; then
        echo "ERROR: Specified emulator '${ADB_SERIAL}' is not online. Refusing to fall back to another online emulator (pass --avd <name> to explicitly boot an AVD on '${ADB_SERIAL}')." >&2
        exit 1
    fi

    if ! command -v emulator >/dev/null 2>&1; then
        echo "ERROR: 'emulator' binary not found under ${ANDROID_HOME}/emulator" >&2
        exit 1
    fi
    if ! emulator -list-avds | grep -qx "${AVD_NAME}"; then
        echo "ERROR: AVD '${AVD_NAME}' not found. Available AVDs:" >&2
        emulator -list-avds >&2
        exit 1
    fi

    EMU_PORT="${ADB_SERIAL#emulator-}"
    EMULATOR_LOG="${OUTPUT_DIR}/emulator.log"
    log "Starting headless AVD '${AVD_NAME}' on port ${EMU_PORT} (log: ${EMULATOR_LOG})..."
    emulator \
        -avd "${AVD_NAME}" \
        -port "${EMU_PORT}" \
        -no-window \
        -no-audio \
        -no-boot-anim \
        -gpu swiftshader_indirect \
        -no-snapshot \
        > "${EMULATOR_LOG}" 2>&1 &
    EMULATOR_PID=$!
    STARTED_BY_SCRIPT=1
    STARTED_SERIAL="${ADB_SERIAL}"

    elapsed=0
    while [[ "${elapsed}" -lt 60 ]]; do
        if ! kill -0 "${EMULATOR_PID}" 2>/dev/null; then
            echo "ERROR: Emulator exited prematurely. Tail of ${EMULATOR_LOG}:" >&2
            tail -n 40 "${EMULATOR_LOG}" >&2 || true
            exit 1
        fi
        if is_emulator_online "${ADB_SERIAL}"; then
            SERIAL="${ADB_SERIAL}"
            break
        fi
        sleep 2
        elapsed=$((elapsed + 2))
    done

    if ! is_emulator_online "${ADB_SERIAL}"; then
        echo "ERROR: Emulator started (PID ${EMULATOR_PID}) but '${ADB_SERIAL}' did not come online. Refusing to target any other emulator." >&2
        exit 1
    fi
    SERIAL="${ADB_SERIAL}"
fi

export ANDROID_SERIAL="${SERIAL}"
wait_for_boot "${SERIAL}"
configure_device_for_tests "${SERIAL}"

# 2. Run full Android instrumentation suites (:core:database Room v1->v7 + :app M0~M6)
log "Running :core:database:connectedDebugAndroidTest :app:connectedDebugAndroidTest on ${SERIAL}..."
ANDROID_SERIAL="${SERIAL}" bash ./gradlew \
    :core:database:connectedDebugAndroidTest \
    :app:connectedDebugAndroidTest \
    --no-daemon

# 3. Ensure x86_64 Debug & Release APKs exist
DEBUG_APK="${PROJECT_ROOT}/app/build/outputs/apk/debug/app-x86_64-debug.apk"
RELEASE_APK="${PROJECT_ROOT}/app/build/outputs/apk/release/app-x86_64-release.apk"

if [[ "${SKIP_BUILD}" -ne 1 || ! -f "${DEBUG_APK}" || ! -f "${RELEASE_APK}" ]]; then
    log "Building x86_64 Debug and Release APKs..."
    bash ./gradlew :app:assembleDebug :app:assembleRelease --no-daemon
fi

if [[ ! -f "${DEBUG_APK}" ]]; then
    echo "ERROR: Debug APK not found at ${DEBUG_APK}" >&2
    exit 1
fi
if [[ ! -f "${RELEASE_APK}" ]]; then
    echo "ERROR: Release APK not found at ${RELEASE_APK}" >&2
    exit 1
fi

# 4. Install & verify Debug APK + capture onboarding/home & licenses screenshots
SHOT_PREFIX="${SHOT_PREFIX:-}"
log "Installing Debug APK (${DEBUG_APK}) on ${SERIAL}..."
adb -s "${SERIAL}" uninstall "${APP_ID}" >/dev/null 2>&1 || true
adb -s "${SERIAL}" install -r "${DEBUG_APK}"
adb -s "${SERIAL}" logcat -c
log "Launching Debug MainActivity on ${SERIAL}..."
adb -s "${SERIAL}" shell am start -W -n "${MAIN_ACTIVITY}"
sleep 3
capture_screenshot "${SERIAL}" "${OUTPUT_DIR}/${SHOT_PREFIX}debug_home_hud.png"

if tap_node_by_text "${SERIAL}" "开源许可与致谢"; then
    sleep 3
    capture_screenshot "${SERIAL}" "${OUTPUT_DIR}/${SHOT_PREFIX}debug_open_source_licenses.png"
else
    log "INFO: '开源许可与致谢' not immediately visible on initial screen; skipping optional tap."
fi

adb -s "${SERIAL}" logcat -d > "${OUTPUT_DIR}/${SHOT_PREFIX}logcat-debug.txt"
check_no_fatal_crash "${OUTPUT_DIR}/${SHOT_PREFIX}logcat-debug.txt" "Debug"

# 5. Uninstall Debug, install R8 Release APK, verify zero-crash cold start & measure PSS
log "Uninstalling Debug APK before Release verification on ${SERIAL}..."
adb -s "${SERIAL}" uninstall "${APP_ID}" >/dev/null 2>&1 || true
log "Installing R8 Release APK (${RELEASE_APK}) on ${SERIAL}..."
adb -s "${SERIAL}" install -r "${RELEASE_APK}"
adb -s "${SERIAL}" logcat -c
log "Cold-starting Release MainActivity on ${SERIAL}..."
adb -s "${SERIAL}" shell am start -W -n "${MAIN_ACTIVITY}" | tee "${OUTPUT_DIR}/${SHOT_PREFIX}release-launch.txt"
sleep 4

RELEASE_PID="$(adb -s "${SERIAL}" shell pidof "${APP_ID}" | tr -d '\r\n' || true)"
if [[ -z "${RELEASE_PID}" ]]; then
    adb -s "${SERIAL}" logcat -d > "${OUTPUT_DIR}/${SHOT_PREFIX}logcat-release.txt"
    echo "ERROR: Release app process (${APP_ID}) is not running after launch!" >&2
    exit 1
fi
log "Release process running with PID ${RELEASE_PID}."

capture_screenshot "${SERIAL}" "${OUTPUT_DIR}/${SHOT_PREFIX}release_home.png"

adb -s "${SERIAL}" logcat -d > "${OUTPUT_DIR}/${SHOT_PREFIX}logcat-release.txt"
check_no_fatal_crash "${OUTPUT_DIR}/${SHOT_PREFIX}logcat-release.txt" "Release"

adb -s "${SERIAL}" shell dumpsys meminfo "${APP_ID}" > "${OUTPUT_DIR}/${SHOT_PREFIX}meminfo-release.txt"
log "Release dumpsys meminfo summary:"
grep -E "TOTAL PSS|TOTAL:|Native Heap|Dalvik Heap|Graphics|GL mtrack" "${OUTPUT_DIR}/${SHOT_PREFIX}meminfo-release.txt" || true

# Clean app data on emulator after verification
adb -s "${SERIAL}" shell pm clear "${APP_ID}" >/dev/null 2>&1 || true

log "All emulator verification checks PASSED! Artifacts stored in ${OUTPUT_DIR}"
