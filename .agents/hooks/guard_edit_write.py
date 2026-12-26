#!/usr/bin/env python3
"""PreToolUse hook (edit_file|write_file):
- Return decision=deny when writing `.local.md` references or private LAN IPs into Git-tracked files.
- Return decision=force_ask when edits touch versionCode/versionName in app/build.gradle.kts.
"""

from collections import Counter
import json
import os
import re
import subprocess
import sys

# Built dynamically to avoid triggering repository privacy scanners on this guard script itself.
LOCAL_MD_RE = re.compile(r"(?i)(?:[A-Za-z0-9_./-]*\." + r"local\.md\b|\." + r"local\.md\b)")
VERSION_FIELD_RE = re.compile(r"\b(?:versionCode|versionName)\b")

OCTET = r"(?:25[0-5]|2[0-4]\d|1?\d?\d)"
PRIVATE_LAN_IP_PATTERNS = (
    ("RFC1918 10/8", re.compile(rf"(?<![.\d])10(?:\.{OCTET}){{3}}(?![.\d])")),
    ("RFC1918 172.16/12", re.compile(rf"(?<![.\d])172\.(?:1[6-9]|2\d|3[01])(?:\.{OCTET}){{2}}(?![.\d])")),
    ("RFC1918 192.168/16", re.compile(rf"(?<![.\d])192\.168(?:\.{OCTET}){{2}}(?![.\d])")),
    ("RFC6598 CGNAT 100.64/10", re.compile(rf"(?<![.\d])100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7])(?:\.{OCTET}){{2}}(?![.\d])")),
    ("RFC3927 Link-Local 169.254/16", re.compile(rf"(?<![.\d])169\.254(?:\.{OCTET}){{2}}(?![.\d])")),
)


def emit(payload: dict) -> None:
    sys.stdout.write(json.dumps(payload, ensure_ascii=False) + "\n")


def resolve_repo_root(payload: dict) -> str:
    cwd = payload.get("cwd")
    if isinstance(cwd, str) and cwd:
        return os.path.realpath(cwd)
    workspaces = payload.get("workspacePaths")
    if isinstance(workspaces, list) and workspaces and isinstance(workspaces[0], str):
        return os.path.realpath(workspaces[0])
    # <repo>/.agents/hooks/guard_edit_write.py -> <repo>
    return os.path.realpath(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))


def to_repo_relative(raw_path: str, repo_root: str) -> str | None:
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
    if rel in (".", "") or rel == ".git" or rel.startswith(".git/"):
        return None
    return rel


def is_git_tracked_candidate(rel_path: str, repo_root: str) -> bool:
    """True if rel_path is inside the repo and not excluded by .gitignore / .git/info/exclude."""
    try:
        res = subprocess.run(
            ["git", "check-ignore", "-q", "--", rel_path],
            cwd=repo_root,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            timeout=2,
        )
        if res.returncode == 0:
            return False
        if res.returncode == 1:
            return True
    except Exception:
        pass
    # Fallback when invoked outside a git repository (e.g., synthetic test directory).
    base = os.path.basename(rel_path)
    return not (base == "GEMINI.md" or base.endswith("." + "local.md"))


def extract_change_pairs(tool_name: str, args: dict) -> list[tuple[str, str]]:
    """Return list of (old_text, new_text) pairs introduced by edit_file or write_file."""
    if tool_name == "write_file":
        content = args.get("Content")
        if content is None:
            content = args.get("content", "")
        return [("", content if isinstance(content, str) else "")]

    edits = args.get("Edits") or args.get("edits")
    if isinstance(edits, list) and edits:
        pairs: list[tuple[str, str]] = []
        for item in edits:
            if isinstance(item, dict):
                old = item.get("Target") if "Target" in item else item.get("target", "")
                new = item.get("Replacement") if "Replacement" in item else item.get("replacement", "")
                pairs.append((old if isinstance(old, str) else "", new if isinstance(new, str) else ""))
        return pairs

    old = args.get("Target") if "Target" in args else args.get("target", "")
    new = args.get("Replacement") if "Replacement" in args else args.get("replacement", "")
    return [(old if isinstance(old, str) else "", new if isinstance(new, str) else "")]


def find_added_matches(regex: re.Pattern[str], pairs: list[tuple[str, str]]) -> list[str]:
    """Return matches newly introduced in new_text compared to old_text."""
    added: list[str] = []
    for old, new in pairs:
        if not new:
            continue
        old_counts = Counter(regex.findall(old)) if old else Counter()
        for match in regex.findall(new):
            if old_counts[match] > 0:
                old_counts[match] -= 1
            else:
                added.append(match)
    return added


def check_privacy_violations(pairs: list[tuple[str, str]]) -> str | None:
    local_hits = find_added_matches(LOCAL_MD_RE, pairs)
    if local_hits:
        sample = ", ".join(dict.fromkeys(local_hits[:3]))
        return f"检测到向 Git 跟踪文件写入私有本地文档引用（{sample}）。请将本机私有内容保留在本地忽略文件中。"

    for label, pattern in PRIVATE_LAN_IP_PATTERNS:
        ip_hits = find_added_matches(pattern, pairs)
        if ip_hits:
            sample = ", ".join(dict.fromkeys(ip_hits[:3]))
            return f"检测到向 Git 跟踪文件写入私有局域网 IP（{label}: {sample}）。请改用占位符（如 `<DEVICE_IP>`）或 RFC 5737 示例地址。"
    return None


def touches_app_version(rel_path: str, pairs: list[tuple[str, str]]) -> bool:
    if rel_path != "app/build.gradle.kts":
        return False
    for old, new in pairs:
        if VERSION_FIELD_RE.search(old) or VERSION_FIELD_RE.search(new):
            return True
    return False


def main() -> int:
    try:
        payload = json.load(sys.stdin)
    except Exception:
        emit({"decision": "allow"})
        return 0

    tool_call = payload.get("toolCall") or {}
    tool_name = str(tool_call.get("name") or "")
    args = tool_call.get("args") or {}
    raw_path = args.get("Path") or args.get("path") or ""
    if not isinstance(raw_path, str) or not raw_path.strip():
        emit({"decision": "allow"})
        return 0

    repo_root = resolve_repo_root(payload)
    rel_path = to_repo_relative(raw_path, repo_root)
    if rel_path is None:
        emit({"decision": "allow"})
        return 0

    pairs = extract_change_pairs(tool_name, args)

    # Priority 1: hard deny privacy leaks into Git-tracked files.
    if is_git_tracked_candidate(rel_path, repo_root):
        violation = check_privacy_violations(pairs)
        if violation:
            emit({"decision": "deny", "reason": f"[{rel_path}] {violation}"})
            return 0

    # Priority 2: require explicit confirmation for app version changes.
    if touches_app_version(rel_path, pairs):
        emit({
            "decision": "force_ask",
            "reason": (
                "检测到即将修改 `app/build.gradle.kts` 中的 `versionCode` 或 `versionName`，"
                "请确认该版本号变更符合当前发版流程。"
            ),
        })
        return 0

    emit({"decision": "allow"})
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
