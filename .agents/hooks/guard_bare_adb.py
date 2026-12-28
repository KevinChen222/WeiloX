#!/usr/bin/env python3
"""PreToolUse hook (run_command): block bare `adb` invocations missing `-s <serial>`."""

import json
import os
import re
import shlex
import sys

ALLOWED_BARE_SUBCOMMANDS = frozenset({
    "devices",
    "start-server",
    "kill-server",
    "version",
    "mdns",
})
SHELL_SEPARATORS = frozenset({"&&", "||", ";", "|", "&", "\n", "(", ")"})
CONTROL_KEYWORDS = frozenset({"if", "then", "else", "elif", "do", "while", "until", "!"})
WRAPPER_COMMANDS = {
    "env": {"value_flags": {"-u", "-C", "--chdir", "--unset"}},
    "sudo": {"value_flags": {"-u", "-g", "-p", "-C", "-h", "-r", "-t"}},
    "command": {"value_flags": set()},
    "exec": {"value_flags": {"-a"}},
    "nohup": {"value_flags": set()},
    "time": {"value_flags": set()},
    "nice": {"value_flags": {"-n"}},
    "timeout": {"value_flags": {"-k", "-s", "--kill-after", "--signal"}, "positional": 1},
    "stdbuf": {"value_flags": {"-i", "-o", "-e"}},
}
ADB_VALUE_FLAGS = frozenset({"-s", "-t", "-H", "-P", "-L", "-p", "--one-device"})
SHELL_BINARIES = frozenset({"sh", "bash", "zsh", "dash"})
ENV_ASSIGN_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*=.*$")


def emit(payload: dict) -> None:
    sys.stdout.write(json.dumps(payload, ensure_ascii=False) + "\n")


def tokenize(command_line: str) -> list[str]:
    lexer = shlex.shlex(command_line, posix=True, punctuation_chars=";&|()\n")
    lexer.whitespace_split = True
    try:
        return list(lexer)
    except ValueError:
        # Unmatched quotes (e.g., multiline script); fall back to whitespace/operator split.
        return re.findall(r"&&|\|\||[;&|()\n]|[^\s;&|()\n]+", command_line)


def is_adb_binary(token: str) -> bool:
    base = os.path.basename(token.strip("\"'")).lower()
    return base in ("adb", "adb.exe")


def inspect_adb_segment(args: list[str]) -> tuple[bool, str]:
    """Return (allowed, subcommand_or_desc) for arguments following `adb`."""
    has_serial = False
    subcommand = ""
    i = 0
    while i < len(args):
        tok = args[i]
        if tok == "-s":
            if i + 1 < len(args) and args[i + 1] and not args[i + 1].startswith("-"):
                has_serial = True
                i += 2
                continue
            return False, "(缺少 -s 序列号)"
        if tok.startswith("-s") and len(tok) > 2:
            serial_part = tok[3:] if tok.startswith("-s=") else tok[2:]
            if serial_part and not serial_part.startswith("-"):
                has_serial = True
                i += 1
                continue
            return False, "(无效的 -s 序列号)"
        if tok in ADB_VALUE_FLAGS:
            i += 2
            continue
        if tok.startswith("-"):
            i += 1
            continue
        subcommand = tok
        break

    if has_serial:
        return True, subcommand
    if subcommand in ALLOWED_BARE_SUBCOMMANDS:
        return True, subcommand
    return False, subcommand or "(无子命令)"


def find_bare_adb(command_line: str, depth: int = 0) -> str | None:
    if depth > 3 or not command_line:
        return None
    tokens = tokenize(command_line)
    n = len(tokens)
    i = 0
    while i < n:
        # Collect one pipeline/list segment up to next shell separator.
        while i < n and tokens[i] in SHELL_SEPARATORS:
            i += 1
        if i >= n:
            break
        seg_start = i
        while i < n and tokens[i] not in SHELL_SEPARATORS:
            i += 1
        seg = tokens[seg_start:i]

        # Skip leading control keywords, env assignments, and wrapper commands.
        pos = 0
        while pos < len(seg):
            tok = seg[pos]
            if tok in CONTROL_KEYWORDS or ENV_ASSIGN_RE.match(tok):
                pos += 1
                continue
            base = os.path.basename(tok.strip("\"'")).lower()
            if base in WRAPPER_COMMANDS:
                spec = WRAPPER_COMMANDS[base]
                pos += 1
                value_flags = spec["value_flags"]
                while pos < len(seg) and seg[pos].startswith("-"):
                    if seg[pos] in value_flags:
                        pos += 2
                    else:
                        pos += 1
                pos += spec.get("positional", 0)
                continue
            break

        if pos >= len(seg):
            continue

        cmd_tok = seg[pos]
        if is_adb_binary(cmd_tok):
            allowed, sub = inspect_adb_segment(seg[pos + 1 :])
            if not allowed:
                return f"adb {sub}".strip()
            continue

        # Check `sh -c "..."` / `bash -c "..."` nested command strings.
        cmd_base = os.path.basename(cmd_tok.strip("\"'")).lower()
        if cmd_base in SHELL_BINARIES:
            j = pos + 1
            while j < len(seg):
                flag = seg[j]
                if flag in ("-c", "-lc", "-ec") and j + 1 < len(seg):
                    nested = find_bare_adb(seg[j + 1], depth + 1)
                    if nested:
                        return nested
                    break
                if not flag.startswith("-"):
                    break
                j += 1

    return None


def main() -> int:
    try:
        payload = json.load(sys.stdin)
    except Exception:
        emit({"decision": "allow"})
        return 0

    tool_call = payload.get("toolCall") or {}
    args = tool_call.get("args") or {}
    cmd = args.get("CommandLine") or args.get("commandLine") or args.get("command") or ""
    if not isinstance(cmd, str) or not cmd.strip():
        emit({"decision": "allow"})
        return 0

    violation = find_bare_adb(cmd)
    if violation:
        emit({
            "decision": "deny",
            "reason": (
                f"禁止执行不带 `-s <serial>` 的裸 adb 命令（命中 `{violation}`；"
                "仅放行 devices / start-server / kill-server / version / mdns）。"
                "请先运行 `adb devices -l` 确认目标序列号，再使用 `adb -s <serial> <subcommand>`。"
            ),
        })
        return 0

    emit({"decision": "allow"})
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
