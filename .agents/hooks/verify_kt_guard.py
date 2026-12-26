#!/usr/bin/env python3
"""PostToolUse + Stop hook:
- PostToolUse(run_command): record timestamp of successful `gradlew verifyJvm` or `verify-delivery.sh`.
- PostToolUse(edit_file|write_file): record modified `*.kt` paths + mtime for <100ms Stop checks.
- Stop (continuationActive == false): if any modified `*.kt` has mtime > lastVerifiedAt,
  return decision=continue asking for targeted verification.
"""

import hashlib
import json
import os
import re
import shlex
import subprocess
import sys
import tempfile
import time

STOP_BYPASS_REASONS = frozenset({
    "USER_CANCELED",
    "ERROR",
    "MAX_INVOCATIONS",
    "MAX_FORCED_INVOCATIONS",
    "MAX_TOKEN_BUDGET_EXCEEDED",
    "TERMINAL_CUSTOM_HOOK",
})
SHELL_SEPARATORS = frozenset({"&&", "||", ";", "|", "&", "\n", "(", ")"})
READONLY_INSPECTORS = frozenset({"cat", "grep", "rg", "head", "tail", "sed", "awk", "less", "more", "echo", "ls", "stat", "wc", "file"})
GRADLE_DRY_FLAGS = frozenset({"-m", "--dry-run", "-h", "--help", "-v", "--version"})
SKIP_SCAN_DIRS = frozenset({
    ".git", ".gradle", ".kotlin", "build", ".idea", "third-party",
    "release", "docs", "assets", "scripts", "plugins", "gradle", ".agents",
})
SCAN_BUDGET_SECONDS = 0.025


def emit(payload: dict) -> None:
    sys.stdout.write(json.dumps(payload, ensure_ascii=False) + "\n")


def resolve_repo_root(payload: dict) -> str:
    cwd = payload.get("cwd")
    if isinstance(cwd, str) and cwd:
        return os.path.realpath(cwd)
    workspaces = payload.get("workspacePaths")
    if isinstance(workspaces, list) and workspaces and isinstance(workspaces[0], str):
        return os.path.realpath(workspaces[0])
    return os.path.realpath(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))


def state_file_path(payload: dict, repo_root: str) -> str:
    artifact_dir = payload.get("artifactDirectoryPath")
    if isinstance(artifact_dir, str) and artifact_dir.strip():
        return os.path.join(artifact_dir, "scratch", "weilox_verify_state.json")
    conv_id = str(payload.get("conversationId") or "default")
    digest = hashlib.sha256(f"{repo_root}\0{conv_id}".encode("utf-8")).hexdigest()[:16]
    return os.path.join(tempfile.gettempdir(), f"weilox_verify_state_{digest}.json")


def load_state(path: str) -> dict:
    try:
        with open(path, "r", encoding="utf-8") as fh:
            data = json.load(fh)
        if isinstance(data, dict):
            return data
    except Exception:
        pass
    return {"lastVerifiedAt": 0.0, "touchedKtFiles": {}}


def save_state(path: str, state: dict) -> None:
    parent = os.path.dirname(path)
    if parent:
        os.makedirs(parent, exist_ok=True)
    tmp_path = f"{path}.{os.getpid()}.tmp"
    with open(tmp_path, "w", encoding="utf-8") as fh:
        json.dump(state, fh, ensure_ascii=False)
    os.replace(tmp_path, path)


def split_shell_segments(command_line: str) -> list[list[str]]:
    lexer = shlex.shlex(command_line, posix=True, punctuation_chars=";&|()\n")
    lexer.whitespace_split = True
    try:
        tokens = list(lexer)
    except ValueError:
        tokens = re.findall(r"&&|\|\||[;&|()\n]|[^\s;&|()\n]+", command_line)

    segments: list[list[str]] = []
    cur: list[str] = []
    for tok in tokens:
        if tok in SHELL_SEPARATORS:
            if cur:
                segments.append(cur)
                cur = []
        else:
            cur.append(tok)
    if cur:
        segments.append(cur)
    return segments


def is_verification_command(command_line: str) -> bool:
    for seg in split_shell_segments(command_line):
        # Skip leading env assignments like JAVA_HOME=...
        pos = 0
        while pos < len(seg) and re.match(r"^[A-Za-z_][A-Za-z0-9_]*=.*$", seg[pos]):
            pos += 1
        if pos >= len(seg):
            continue

        cmd_base = os.path.basename(seg[pos].strip("\"'"))
        if cmd_base in READONLY_INSPECTORS:
            continue

        # Support `bash ./gradlew ...` / `./gradlew ...` / `bash scripts/verify-delivery.sh ...`
        effective = seg[pos:]
        if cmd_base in ("bash", "sh", "zsh") and len(effective) > 1 and not effective[1].startswith("-"):
            effective = effective[1:]

        exec_base = os.path.basename(effective[0].strip("\"'"))
        rest = effective[1:]

        if exec_base in ("gradlew", "gradlew.bat"):
            if any(flag in GRADLE_DRY_FLAGS for flag in rest):
                continue
            if any(tok in ("verifyJvm", ":verifyJvm") for tok in rest):
                return True
        elif exec_base == "verify-delivery.sh":
            if any(flag in ("-h", "--help") for flag in rest):
                continue
            return True
    return False


def to_repo_relative(raw_path: str, repo_root: str) -> tuple[str, str] | None:
    if not raw_path:
        return None
    full = raw_path if os.path.isabs(raw_path) else os.path.join(repo_root, raw_path)
    real_full = os.path.realpath(full)
    try:
        if os.path.commonpath([repo_root, real_full]) != repo_root:
            return None
    except ValueError:
        return None
    rel = os.path.relpath(real_full, repo_root).replace(os.sep, "/")
    if rel in (".", "") or rel.startswith(".git/"):
        return None
    return rel, real_full


def handle_post_tool_use(payload: dict, repo_root: str, st_path: str) -> dict:
    if payload.get("error"):
        return {}

    tool_call = payload.get("toolCall") or {}
    tool_name = str(tool_call.get("name") or "")
    args = tool_call.get("args") or {}

    if tool_name == "run_command":
        cmd = args.get("CommandLine") or args.get("commandLine") or args.get("command") or ""
        if isinstance(cmd, str) and is_verification_command(cmd):
            state = load_state(st_path)
            state["lastVerifiedAt"] = time.time()
            state["lastVerifiedCommand"] = cmd.strip()[:240]
            save_state(st_path, state)
        return {}

    if tool_name in ("edit_file", "write_file"):
        raw_path = args.get("Path") or args.get("path") or ""
        if isinstance(raw_path, str) and raw_path.endswith(".kt"):
            resolved = to_repo_relative(raw_path, repo_root)
            if resolved is not None:
                rel, real_full = resolved
                try:
                    mtime = os.stat(real_full).st_mtime
                except OSError:
                    mtime = time.time()
                state = load_state(st_path)
                touched = state.setdefault("touchedKtFiles", {})
                if isinstance(touched, dict):
                    touched[rel] = mtime
                save_state(st_path, state)
    return {}


def collect_staged_kt_files(repo_root: str) -> list[str]:
    if not os.path.exists(os.path.join(repo_root, ".git")):
        return []
    try:
        res = subprocess.run(
            ["git", "diff", "--cached", "--name-only", "--", "*.kt"],
            cwd=repo_root,
            capture_output=True,
            text=True,
            timeout=1,
        )
        if res.returncode == 0:
            return [line.strip() for line in res.stdout.splitlines() if line.strip().endswith(".kt")]
    except Exception:
        pass
    return []


def collect_budgeted_scan_kt(repo_root: str, last_verified_at: float) -> list[str]:
    """Bounded scandir fallback (<25ms) for external edits after lastVerifiedAt."""
    deadline = time.perf_counter() + SCAN_BUDGET_SECONDS
    stale: list[str] = []
    stack = [repo_root]
    while stack:
        if time.perf_counter() >= deadline:
            break
        cur = stack.pop()
        try:
            with os.scandir(cur) as it:
                for entry in it:
                    name = entry.name
                    if entry.is_dir(follow_symlinks=False):
                        if name not in SKIP_SCAN_DIRS:
                            stack.append(entry.path)
                    elif name.endswith(".kt"):
                        try:
                            if entry.stat(follow_symlinks=False).st_mtime > last_verified_at:
                                rel = os.path.relpath(entry.path, repo_root).replace(os.sep, "/")
                                stale.append(rel)
                                if len(stale) >= 5:
                                    return stale
                        except OSError:
                            continue
        except OSError:
            continue
    return stale


def infer_modules(rel_paths: list[str]) -> list[str]:
    modules: list[str] = []
    for rel in rel_paths:
        parts = rel.split("/")
        if parts[0] == "app":
            mod = ":app"
        elif parts[0] == "benchmark":
            mod = ":benchmark"
        elif len(parts) >= 2 and parts[0] == "core":
            mod = f":core:{parts[1]}"
        else:
            continue
        if mod not in modules:
            modules.append(mod)
    return modules


def handle_stop(payload: dict, repo_root: str, st_path: str) -> dict:
    if bool(payload.get("continuationActive", False)):
        return {"decision": "allow"}

    term_reason = str(payload.get("terminationReason") or "")
    if term_reason in STOP_BYPASS_REASONS:
        return {"decision": "allow"}

    state = load_state(st_path)
    last_verified_at = float(state.get("lastVerifiedAt") or 0.0)
    touched = state.get("touchedKtFiles")
    if not isinstance(touched, dict):
        touched = {}

    stale: list[str] = []

    # 1. O(k) check of `.kt` files touched via edit_file/write_file in this conversation.
    for rel, recorded_mtime in touched.items():
        if not isinstance(rel, str) or not rel.endswith(".kt"):
            continue
        full = os.path.join(repo_root, rel)
        try:
            mtime = os.stat(full).st_mtime
        except OSError:
            mtime = float(recorded_mtime or 0.0)
        if mtime > last_verified_at:
            stale.append(rel)

    # 2. Fast staged index check (~13ms) without working-tree walk.
    if not stale:
        for rel in collect_staged_kt_files(repo_root):
            full = os.path.join(repo_root, rel)
            try:
                if os.stat(full).st_mtime > last_verified_at:
                    stale.append(rel)
            except OSError:
                continue

    # 3. Time-budgeted fallback scan (<=25ms) when a prior verification exists.
    if not stale and last_verified_at > 0.0:
        stale.extend(collect_budgeted_scan_kt(repo_root, last_verified_at))

    if not stale:
        return {"decision": "allow"}

    unique_stale = sorted(set(stale))
    preview = ", ".join(f"`{p}`" for p in unique_stale[:5])
    if len(unique_stale) > 5:
        preview += f" 等共 {len(unique_stale)} 个文件"

    modules = infer_modules(unique_stale)
    hint = (
        " / ".join(f"{m}:testDebugUnitTest" if m == ":app" else f"{m}:test" for m in modules[:2])
        if modules
        else "verifyJvm"
    )
    return {
        "decision": "continue",
        "reason": (
            f"检测到 Kotlin 源码修改时间晚于最后一次验证（{preview}）。"
            f"请补跑定向验证（如 `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyModuleBoundaries verifyJvm --no-daemon` "
            f"或 `{hint}`）确认无回归后再结束。"
        ),
    }


def main() -> int:
    try:
        payload = json.load(sys.stdin)
    except Exception:
        emit({"decision": "allow"})
        return 0

    repo_root = resolve_repo_root(payload)
    st_path = state_file_path(payload, repo_root)
    event = str(payload.get("hookEventName") or "")

    if event == "PostToolUse" or (not event and "toolCall" in payload):
        emit(handle_post_tool_use(payload, repo_root, st_path))
    elif event == "Stop" or (not event and ("continuationActive" in payload or "terminationReason" in payload)):
        emit(handle_stop(payload, repo_root, st_path))
    else:
        emit({})
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
