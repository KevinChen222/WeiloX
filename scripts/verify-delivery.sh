#!/usr/bin/env bash
set -euo pipefail

# Machine-verifiable delivery receipt script.
# Runs Gradle JVM guards/tests + lintVitalRelease (and optional arm64-v8a Release APK size gate),
# printing a structured receipt with real exit codes, repo state, doc size, and ratchet baseline totals.

WITH_APK=0
SKIP_LINT=0

usage() {
  cat <<'EOF'
Usage: scripts/verify-delivery.sh [options]

Options:
  --with-apk    Also build Release APK (:app:assembleRelease) and verify arm64-v8a APK < 30 MB
  --skip-lint   Fast mode: skip :app:lintVitalRelease
  -h, --help    Show this help message
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --with-apk)
      WITH_APK=1
      shift
      ;;
    --skip-lint)
      SKIP_LINT=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "ERROR: Unknown option: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

if [ -z "${JAVA_HOME:-}" ] && [ -d "/usr/lib/jvm/java-17-openjdk-amd64" ]; then
  export JAVA_HOME="/usr/lib/jvm/java-17-openjdk-amd64"
fi

APK_MAX_BYTES=31457280
DEV_GUIDE_MAX_BYTES=16384

VERIFY_JVM_EXIT="SKIPPED"
LINT_EXIT="SKIPPED"
APK_BUILD_EXIT="SKIPPED"
APK_SIZE_EXIT="SKIPPED"
APK_SIZE_REPORT="N/A"
OVERALL_EXIT=0

count_baseline_entries() {
  local file="$1"
  if [ ! -f "${file}" ]; then
    echo "missing"
    return
  fi
  awk '!/^[[:space:]]*#/ && NF > 0 { count++ } END { print count + 0 }' "${file}"
}

sum_baseline_values() {
  local file="$1"
  if [ ! -f "${file}" ]; then
    echo "missing"
    return
  fi
  awk -F '=' '!/^[[:space:]]*#/ && NF >= 2 { sum += $NF } END { print sum + 0 }' "${file}"
}

print_receipt() {
  local ts head_sha branch dirty_count dev_guide_bytes
  ts="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
  head_sha="$(git rev-parse --short HEAD 2>/dev/null || echo "unknown")"
  branch="$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo "unknown")"
  dirty_count="$(git status --short 2>/dev/null | wc -l | tr -d '[:space:]')"
  if [ -f "DEVELOPER_GUIDE.md" ]; then
    dev_guide_bytes="$(wc -c < "DEVELOPER_GUIDE.md" | tr -d '[:space:]')"
  else
    dev_guide_bytes="missing"
  fi

  local bdir="app/src/test/resources/hygiene"
  local b_lines b_comp b_cc_entries b_cc_total b_sup_files b_sup_total b_ghost_entries b_ghost_total
  b_lines="$(count_baseline_entries "${bdir}/file-line-count-baseline.txt")"
  b_comp="$(count_baseline_entries "${bdir}/composable-param-count-baseline.txt")"
  b_cc_entries="$(count_baseline_entries "${bdir}/coroutine-cancellation-baseline.txt")"
  b_cc_total="$(sum_baseline_values "${bdir}/coroutine-cancellation-baseline.txt")"
  b_sup_files="$(count_baseline_entries "${bdir}/dead-code-suppress-baseline.txt")"
  b_sup_total="$(sum_baseline_values "${bdir}/dead-code-suppress-baseline.txt")"
  b_ghost_entries="$(count_baseline_entries "${bdir}/ghost-doc-refs-baseline.txt")"
  b_ghost_total="$(sum_baseline_values "${bdir}/ghost-doc-refs-baseline.txt")"

  echo ""
  echo "==================== WEILOX DELIVERY VERIFICATION RECEIPT ===================="
  echo "Timestamp (UTC)      : ${ts}"
  echo "Git HEAD             : ${head_sha} (branch: ${branch})"
  echo "Git Status Changes   : ${dirty_count} file(s)"
  echo "JAVA_HOME            : ${JAVA_HOME:-<default>}"
  echo "------------------------------------------------------------------------------"
  echo "verifyJvm            : exit=${VERIFY_JVM_EXIT}"
  echo "lintVitalRelease     : exit=${LINT_EXIT}"
  echo "assembleRelease      : exit=${APK_BUILD_EXIT}"
  echo "arm64-v8a APK < 30MB : exit=${APK_SIZE_EXIT} (${APK_SIZE_REPORT})"
  echo "------------------------------------------------------------------------------"
  echo "DEVELOPER_GUIDE.md   : ${dev_guide_bytes} bytes (limit: ${DEV_GUIDE_MAX_BYTES} bytes)"
  echo "Ratchet Baselines    :"
  echo "  - >500-line .kt files        : ${b_lines} file(s)"
  echo "  - >15-param @Composable funs : ${b_comp} function(s)"
  echo "  - Coroutine CE findings      : ${b_cc_total} item(s) across ${b_cc_entries} bucket(s)"
  echo "  - Dead-code @Suppress items  : ${b_sup_total} item(s) across ${b_sup_files} file(s)"
  echo "  - Ghost .md comment refs     : ${b_ghost_total} item(s) across ${b_ghost_entries} file::ref(s)"
  echo "------------------------------------------------------------------------------"
  if [ "${OVERALL_EXIT}" -eq 0 ]; then
    echo "VERDICT              : PASS (exit=0)"
  else
    echo "VERDICT              : FAIL (exit=${OVERALL_EXIT})"
  fi
  echo "=============================================================================="
}

echo "[1/3] Running bash ./gradlew verifyJvm --no-daemon ..."
set +e
bash ./gradlew verifyJvm --no-daemon
VERIFY_JVM_EXIT=$?
set -e
if [ "${VERIFY_JVM_EXIT}" -ne 0 ]; then
  OVERALL_EXIT="${VERIFY_JVM_EXIT}"
  print_receipt
  exit "${OVERALL_EXIT}"
fi

if [ "${SKIP_LINT}" -eq 0 ]; then
  echo "[2/3] Running bash ./gradlew :app:lintVitalRelease --no-daemon ..."
  set +e
  bash ./gradlew :app:lintVitalRelease --no-daemon
  LINT_EXIT=$?
  set -e
  if [ "${LINT_EXIT}" -ne 0 ]; then
    OVERALL_EXIT="${LINT_EXIT}"
    print_receipt
    exit "${OVERALL_EXIT}"
  fi
else
  echo "[2/3] Skipping :app:lintVitalRelease (--skip-lint)"
fi

if [ "${WITH_APK}" -eq 1 ]; then
  echo "[3/3] Running bash ./gradlew :app:assembleRelease --no-daemon ..."
  set +e
  bash ./gradlew :app:assembleRelease --no-daemon
  APK_BUILD_EXIT=$?
  set -e
  if [ "${APK_BUILD_EXIT}" -ne 0 ]; then
    OVERALL_EXIT="${APK_BUILD_EXIT}"
    print_receipt
    exit "${OVERALL_EXIT}"
  fi

  APK_PATH="app/build/outputs/apk/release/app-arm64-v8a-release.apk"
  if [ ! -f "${APK_PATH}" ]; then
    APK_SIZE_EXIT=1
    APK_SIZE_REPORT="MISSING (${APK_PATH})"
    OVERALL_EXIT=1
    print_receipt
    exit "${OVERALL_EXIT}"
  fi

  ACTUAL_BYTES="$(wc -c < "${APK_PATH}" | tr -d '[:space:]')"
  ACTUAL_MB="$(awk "BEGIN { printf \"%.2f\", ${ACTUAL_BYTES} / 1048576 }")"
  APK_SIZE_REPORT="${ACTUAL_BYTES} bytes / ${ACTUAL_MB} MB (limit: ${APK_MAX_BYTES} bytes)"
  if [ "${ACTUAL_BYTES}" -ge "${APK_MAX_BYTES}" ]; then
    APK_SIZE_EXIT=1
    OVERALL_EXIT=1
    print_receipt
    exit "${OVERALL_EXIT}"
  fi
  APK_SIZE_EXIT=0
else
  echo "[3/3] Skipping Release APK build (pass --with-apk to enable)"
fi

print_receipt
exit 0
