#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
serial=${ADB_SERIAL:?Set ADB_SERIAL to the test emulator serial}
[[ "$serial" == emulator-* ]] || { echo "Select an emulator" >&2; exit 2; }
adb_cmd=("${ANDROID_HOME:+$ANDROID_HOME/platform-tools/}adb" -s "$serial")
app=com.amplayer.navidrome
fixture_dir=$(mktemp -d)
server_pid=
cleanup() {
    if [[ -n "$server_pid" ]]; then kill "$server_pid" 2>/dev/null || true; fi
    "${adb_cmd[@]}" shell run-as "$app" rm -rf cache/stage3-fixtures || true
    rm -rf "$fixture_dir"
}
trap cleanup EXIT
python3 scripts/stage3-formats/generate-fixtures.py "$fixture_dir"
python3 scripts/stage3-formats/serve-fixtures.py "$fixture_dir" >"$fixture_dir/port" &
server_pid=$!
for ((i=0; i<100; i++)); do
    [[ ! -s "$fixture_dir/port" ]] || break
    sleep 0.1
done
read -r port <"$fixture_dir/port"
"${adb_cmd[@]}" shell run-as "$app" mkdir -p cache/stage3-fixtures
tar -C "$fixture_dir" --exclude=port -cf - . |
    "${adb_cmd[@]}" shell -T run-as "$app" tar -xf - -C cache/stage3-fixtures

runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
results=$(mktemp)
trap 'rm -f "$results"; cleanup' EXIT
"${adb_cmd[@]}" shell am instrument -w -r \
    -e class "${TEST_CLASS:-$app.stage3.Stage3FormatTest}" \
    -e fixtureHttp "http://10.0.2.2:$port" "$@" "$runner" | tee "$results"
grep -Eq '^OK \([1-9][0-9]* tests?\)' "$results"
