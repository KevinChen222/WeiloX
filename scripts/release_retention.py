#!/usr/bin/env python3
"""WeiloX 3-slot GitHub Release retention, promotion, and display-ordering helper.

Maintains up to 3 published GitHub Release slots in top-to-bottom display order:
  1. `stable` — latest Stable app release (`v<version>`, `prerelease=false`, `--latest`)
  2. `plugin` — official Navidrome plugin release (`plugin-navidrome`, fixed tag/URL,
                `prerelease=false`, `--latest=false`)
  3. `test`   — at most 1 Test Pre-release (`v<version>`, `prerelease=true`, `--latest=false`)
                strictly newer than `stable`

GitHub's Releases page displays published releases in descending `published_at` order.
When a lower-priority slot (e.g., `test` or `plugin`) is published more recently than a
higher-priority slot (`stable` or `plugin`), this script restores `stable -> plugin -> test`
by atomically restaging and republishing only the minimal out-of-order subset of releases
onto their exact existing git tags (preserving tags, URLs, titles, notes, and byte-identical
assets).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.parse
from pathlib import Path
from typing import Any

DEFAULT_PLUGIN_TAG = "plugin-navidrome"
VALID_CHANNELS = {"stable", "plugin", "test", "prerelease"}
_SEMVER_RE = re.compile(r"^v?(\d+(?:\.\d+)*)$")
_VER_PREFIX_RE = re.compile(r"^v?(\d+(?:\.\d+)*)")


def normalize_channel(channel: str) -> str:
    c = (channel or "").strip().lower()
    if c == "prerelease":
        return "test"
    if c not in {"stable", "plugin", "test"}:
        raise ValueError(f"Unsupported action channel: {channel!r}")
    return c


def parse_semver(tag: str) -> tuple[int, ...] | None:
    m = _SEMVER_RE.match((tag or "").strip())
    if not m:
        return None
    return tuple(int(p) for p in m.group(1).split("."))


def ver_prefix_key(tag: str) -> tuple[int, tuple[int, ...]]:
    m = _VER_PREFIX_RE.match((tag or "").strip())
    if not m:
        return (0, ())
    return (1, tuple(int(p) for p in m.group(1).split(".")))


def release_tag(release: dict[str, Any]) -> str:
    return str(release.get("tagName") or release.get("tag_name") or "").strip()


def release_is_draft(release: dict[str, Any]) -> bool:
    if "isDraft" in release:
        return bool(release["isDraft"])
    return bool(release.get("draft", False))


def release_is_prerelease(release: dict[str, Any]) -> bool:
    if "isPrerelease" in release:
        return bool(release["isPrerelease"])
    return bool(release.get("prerelease", False))


def release_is_latest(release: dict[str, Any]) -> bool:
    return bool(release.get("isLatest", False))


def release_timestamp(release: dict[str, Any]) -> str:
    return str(
        release.get("publishedAt")
        or release.get("published_at")
        or release.get("createdAt")
        or release.get("created_at")
        or ""
    )


def classify_release(release: dict[str, Any], plugin_tag: str = DEFAULT_PLUGIN_TAG) -> str:
    if release_is_draft(release):
        return "draft"
    if release_tag(release) == plugin_tag:
        return "plugin"
    if release_is_prerelease(release):
        return "test"
    return "stable"


def _sort_key(release: dict[str, Any]) -> tuple[str, int, tuple[int, ...]]:
    ver = parse_semver(release_tag(release))
    return (
        release_timestamp(release),
        1 if ver is not None else 0,
        ver or (),
    )


def select_promote_target(
    releases: list[dict[str, Any]],
    requested_tag: str = "",
    plugin_tag: str = DEFAULT_PLUGIN_TAG,
) -> str:
    """Resolve the app Pre-release tag to promote to Stable, strictly excluding plugin releases."""
    published = [r for r in releases if not release_is_draft(r)]
    req = (requested_tag or "").strip()

    if req:
        if req == plugin_tag:
            raise ValueError(
                f"Refusing to promote plugin release '{plugin_tag}' to app Stable."
            )
        by_tag = {release_tag(r): r for r in published}
        resolved = None
        if req in by_tag:
            resolved = req
        elif not req.startswith("v") and f"v{req}" in by_tag:
            resolved = f"v{req}"
        if resolved is None:
            raise ValueError(
                f"Requested promote_tag '{req}' was not found among published GitHub Releases."
            )
        if classify_release(by_tag[resolved], plugin_tag) == "plugin":
            raise ValueError(
                f"Refusing to promote plugin release '{resolved}' to app Stable."
            )
        return resolved

    prereleases = [
        r for r in published if classify_release(r, plugin_tag) == "test"
    ]
    if not prereleases:
        raise ValueError(
            "No published Test Pre-release found to promote. Specify promote_tag or push a build first."
        )

    prereleases.sort(
        key=lambda r: (release_timestamp(r), ver_prefix_key(release_tag(r))),
        reverse=True,
    )
    return release_tag(prereleases[0])


def compute_retention_and_order_plan(
    releases: list[dict[str, Any]],
    active_tag: str = "",
    action_channel: str = "stable",
    plugin_tag: str = DEFAULT_PLUGIN_TAG,
) -> dict[str, Any]:
    """Compute the 3-slot retention plan and minimal bottom-to-top republish list."""
    channel = normalize_channel(action_channel)
    published = [r for r in releases if not release_is_draft(r)]

    stables = sorted(
        [r for r in published if classify_release(r, plugin_tag) == "stable"],
        key=_sort_key,
        reverse=True,
    )
    plugins = sorted(
        [r for r in published if classify_release(r, plugin_tag) == "plugin"],
        key=_sort_key,
        reverse=True,
    )
    tests = sorted(
        [r for r in published if classify_release(r, plugin_tag) == "test"],
        key=_sort_key,
        reverse=True,
    )

    kept_stable: dict[str, Any] | None = None
    if stables:
        if channel == "stable" and active_tag:
            kept_stable = next((r for r in stables if release_tag(r) == active_tag), None)
        if kept_stable is None:
            kept_stable = next((r for r in stables if release_is_latest(r)), None)
        if kept_stable is None:
            kept_stable = stables[0]

    kept_plugin: dict[str, Any] | None = None
    if plugins:
        if channel == "plugin" and active_tag:
            kept_plugin = next((r for r in plugins if release_tag(r) == active_tag), None)
        if kept_plugin is None:
            kept_plugin = plugins[0]

    kept_test: dict[str, Any] | None = None
    if channel == "test":
        if active_tag:
            kept_test = next((r for r in tests if release_tag(r) == active_tag), None)
        if kept_test is None and tests:
            kept_test = tests[0]
    elif kept_stable is None:
        if tests:
            kept_test = tests[0]
    else:
        stable_tag = release_tag(kept_stable)
        stable_ver = parse_semver(stable_tag)
        stable_time = release_timestamp(kept_stable)
        newer_tests: list[dict[str, Any]] = []
        for candidate in tests:
            cand_tag = release_tag(candidate)
            if cand_tag == stable_tag:
                continue
            cand_ver = parse_semver(cand_tag)
            if cand_ver is not None and stable_ver is not None:
                # Compare semver directly so reordering `stable` above `test` never
                # causes a newer `test` pre-release to be pruned by timestamp.
                if cand_ver <= stable_ver:
                    continue
            else:
                cand_time = release_timestamp(candidate)
                if cand_time and stable_time and cand_time <= stable_time:
                    continue
            newer_tests.append(candidate)
        if newer_tests:
            kept_test = newer_tests[0]

    kept_slots: list[tuple[str, dict[str, Any]]] = []
    for slot_name, rel in (
        ("stable", kept_stable),
        ("plugin", kept_plugin),
        ("test", kept_test),
    ):
        if rel is not None:
            kept_slots.append((slot_name, rel))

    kept_tags = {release_tag(rel) for _, rel in kept_slots}
    delete_tags = [
        release_tag(r) for r in published if release_tag(r) not in kept_tags
    ]

    # Compute minimal bottom-to-top republish sequence so published_at is strictly
    # descending across desired top-to-bottom slots: stable > plugin > test.
    republish_order: list[dict[str, Any]] = []
    out_of_order_idx = -1
    for i in range(len(kept_slots) - 2, -1, -1):
        ts_i = release_timestamp(kept_slots[i][1])
        max_below = max(
            release_timestamp(kept_slots[j][1])
            for j in range(i + 1, len(kept_slots))
        )
        if not ts_i or (max_below and ts_i <= max_below):
            out_of_order_idx = i
            break

    if out_of_order_idx >= 0:
        for i in range(out_of_order_idx, -1, -1):
            slot_name, rel = kept_slots[i]
            republish_order.append(
                {
                    "slot": slot_name,
                    "tag": release_tag(rel),
                    "prerelease": slot_name == "test",
                    "make_latest": "true" if slot_name == "stable" else "false",
                }
            )

    republish_tags = {item["tag"] for item in republish_order}
    ensure_latest_tag = (
        release_tag(kept_stable)
        if kept_stable is not None
        and not release_is_latest(kept_stable)
        and release_tag(kept_stable) not in republish_tags
        else ""
    )

    return {
        "kept_stable": release_tag(kept_stable) if kept_stable else "",
        "kept_plugin": release_tag(kept_plugin) if kept_plugin else "",
        "kept_test": release_tag(kept_test) if kept_test else "",
        "display_order": [release_tag(rel) for _, rel in kept_slots],
        "ensure_latest_tag": ensure_latest_tag,
        "delete_tags": delete_tags,
        "republish_order": republish_order,
    }


def _run_cmd(cmd: list[str], *, input_text: str | None = None) -> str:
    proc = subprocess.run(
        cmd,
        input=input_text,
        text=True,
        capture_output=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(
            f"Command failed ({proc.returncode}): {' '.join(cmd)}\n"
            f"stdout: {proc.stdout.strip()}\n"
            f"stderr: {proc.stderr.strip()}"
        )
    return proc.stdout


def _gh_api_json(method: str, endpoint: str, payload: dict[str, Any] | None = None) -> Any:
    cmd = ["gh", "api", "-X", method, endpoint]
    input_text = None
    if payload is not None:
        cmd.extend(["--input", "-"])
        input_text = json.dumps(payload)
    out = _run_cmd(cmd, input_text=input_text)
    return json.loads(out) if out.strip() else None


def _verify_sha256sums_if_present(assets_dir: Path) -> None:
    sums_file = assets_dir / "SHA256SUMS.txt"
    if not sums_file.is_file():
        return
    for raw_line in sums_file.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line:
            continue
        parts = line.split(None, 1)
        if len(parts) != 2:
            continue
        expected_hex, raw_name = parts
        name = raw_name.lstrip("*").strip()
        target = assets_dir / name
        if not target.is_file():
            raise RuntimeError(f"Asset '{name}' referenced in SHA256SUMS.txt is missing")
        actual_hex = hashlib.sha256(target.read_bytes()).hexdigest()
        if actual_hex.lower() != expected_hex.lower():
            raise RuntimeError(
                f"SHA-256 mismatch for '{name}': expected {expected_hex}, got {actual_hex}"
            )


def _upload_asset_to_release(
    repo: str,
    release_id: int,
    asset_path: Path,
    content_type: str,
) -> dict[str, Any]:
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if not token:
        raise RuntimeError("GH_TOKEN or GITHUB_TOKEN is required to upload release assets")
    encoded_name = urllib.parse.quote(asset_path.name, safe="")
    url = f"https://uploads.github.com/repos/{repo}/releases/{release_id}/assets?name={encoded_name}"
    out = _run_cmd(
        [
            "curl",
            "--silent",
            "--show-error",
            "--fail-with-body",
            "-X",
            "POST",
            "-H",
            f"Authorization: Bearer {token}",
            "-H",
            "Accept: application/vnd.github+json",
            "-H",
            "X-GitHub-Api-Version: 2022-11-28",
            "-H",
            f"Content-Type: {content_type or 'application/octet-stream'}",
            "--data-binary",
            f"@{asset_path}",
            url,
        ]
    )
    return json.loads(out)


def republish_release_preserving_tag(
    repo: str,
    tag: str,
    *,
    prerelease: bool,
    make_latest: str,
) -> None:
    """Refresh a release's published_at/created_at while preserving its git tag and assets.

    Stages a fresh draft with a temporary tag name (drafts never create git tags), uploads
    and verifies all assets, then swaps in <1s by deleting the old Release object (never the
    git tag) and publishing the draft onto the original tag.
    """
    encoded_tag = urllib.parse.quote(tag, safe="")
    old_release = _gh_api_json("GET", f"repos/{repo}/releases/tags/{encoded_tag}")
    old_id = int(old_release["id"])
    old_assets = old_release.get("assets") or []

    with tempfile.TemporaryDirectory(prefix="weilox-restage-") as tmp:
        assets_dir = Path(tmp) / "assets"
        assets_dir.mkdir(parents=True, exist_ok=True)

        if old_assets:
            _run_cmd(
                [
                    "gh",
                    "release",
                    "download",
                    tag,
                    "--repo",
                    repo,
                    "--dir",
                    str(assets_dir),
                ]
            )
            for asset in old_assets:
                local_file = assets_dir / asset["name"]
                if not local_file.is_file():
                    raise RuntimeError(
                        f"Failed to download asset '{asset['name']}' from release '{tag}'"
                    )
                if local_file.stat().st_size != int(asset["size"]):
                    raise RuntimeError(
                        f"Size mismatch for downloaded asset '{asset['name']}': "
                        f"expected {asset['size']}, got {local_file.stat().st_size}"
                    )
            _verify_sha256sums_if_present(assets_dir)

        temp_draft_tag = f"__restage-{tag}-{int(time.time())}"
        draft_payload: dict[str, Any] = {
            "tag_name": temp_draft_tag,
            "name": old_release.get("name") or tag,
            "body": old_release.get("body") or "",
            "draft": True,
            "prerelease": prerelease,
        }
        if old_release.get("target_commitish"):
            draft_payload["target_commitish"] = old_release["target_commitish"]

        draft_release = _gh_api_json("POST", f"repos/{repo}/releases", draft_payload)
        draft_id = int(draft_release["id"])

        swapped = False
        try:
            for asset in old_assets:
                local_file = assets_dir / asset["name"]
                uploaded = _upload_asset_to_release(
                    repo=repo,
                    release_id=draft_id,
                    asset_path=local_file,
                    content_type=str(asset.get("content_type") or "application/octet-stream"),
                )
                if int(uploaded.get("size", -1)) != int(asset["size"]):
                    raise RuntimeError(
                        f"Uploaded size mismatch for '{asset['name']}' on draft {draft_id}"
                    )

            verified_draft = _gh_api_json("GET", f"repos/{repo}/releases/{draft_id}")
            draft_asset_sizes = {
                a["name"]: int(a["size"]) for a in (verified_draft.get("assets") or [])
            }
            for asset in old_assets:
                if draft_asset_sizes.get(asset["name"]) != int(asset["size"]):
                    raise RuntimeError(
                        f"Draft {draft_id} missing verified asset '{asset['name']}'"
                    )

            # Atomic swap (<1s): remove old Release object (git tag preserved), then publish draft onto tag.
            _gh_api_json("DELETE", f"repos/{repo}/releases/{old_id}")
            swapped = True

            publish_payload: dict[str, Any] = {
                "tag_name": tag,
                "name": old_release.get("name") or tag,
                "body": old_release.get("body") or "",
                "draft": False,
                "prerelease": prerelease,
                "make_latest": make_latest,
            }
            if old_release.get("target_commitish"):
                publish_payload["target_commitish"] = old_release["target_commitish"]
            _gh_api_json("PATCH", f"repos/{repo}/releases/{draft_id}", publish_payload)
        except Exception:
            if not swapped:
                try:
                    _gh_api_json("DELETE", f"repos/{repo}/releases/{draft_id}")
                except Exception:
                    pass
            raise


def apply_retention_and_ordering(
    repo: str,
    active_tag: str,
    action_channel: str,
    *,
    plugin_tag: str = DEFAULT_PLUGIN_TAG,
    enforce_order: bool = True,
    republish_delay_seconds: float = 2.0,
) -> dict[str, Any]:
    raw_json = _run_cmd(
        [
            "gh",
            "release",
            "list",
            "--repo",
            repo,
            "--exclude-drafts",
            "--limit",
            "200",
            "--json",
            "tagName,isDraft,isPrerelease,isLatest,publishedAt,createdAt,name",
        ]
    )
    releases = json.loads(raw_json)
    plan = compute_retention_and_order_plan(
        releases=releases,
        active_tag=active_tag,
        action_channel=action_channel,
        plugin_tag=plugin_tag,
    )

    deleted_tags: list[str] = []
    for del_tag in plan["delete_tags"]:
        print(
            f"Pruning historical GitHub Release object (preserving git tag): {del_tag}",
            file=sys.stderr,
        )
        _run_cmd(["gh", "release", "delete", del_tag, "--repo", repo, "--yes"])
        deleted_tags.append(del_tag)

    republished_tags: list[str] = []
    if enforce_order and plan["republish_order"]:
        for idx, item in enumerate(plan["republish_order"]):
            if idx > 0 and republish_delay_seconds > 0:
                time.sleep(republish_delay_seconds)
            print(
                f"Restoring display order ({item['slot']}): republishing {item['tag']} "
                f"(prerelease={item['prerelease']}, make_latest={item['make_latest']})",
                file=sys.stderr,
            )
            republish_release_preserving_tag(
                repo=repo,
                tag=item["tag"],
                prerelease=bool(item["prerelease"]),
                make_latest=str(item["make_latest"]),
            )
            republished_tags.append(item["tag"])
    elif plan["ensure_latest_tag"]:
        print(
            f"Ensuring Stable release {plan['ensure_latest_tag']} is marked --latest",
            file=sys.stderr,
        )
        _run_cmd(
            [
                "gh",
                "release",
                "edit",
                plan["ensure_latest_tag"],
                "--repo",
                repo,
                "--latest",
            ]
        )

    if plan["ensure_latest_tag"] and plan["ensure_latest_tag"] not in republished_tags and enforce_order and plan["republish_order"]:
        print(
            f"Ensuring Stable release {plan['ensure_latest_tag']} is marked --latest",
            file=sys.stderr,
        )
        _run_cmd(
            [
                "gh",
                "release",
                "edit",
                plan["ensure_latest_tag"],
                "--repo",
                repo,
                "--latest",
            ]
        )

    plan["deleted_tags"] = deleted_tags
    plan["republished_tags"] = republished_tags
    return plan


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="WeiloX 3-slot GitHub Release retention, promotion, and ordering tool"
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_promote = sub.add_parser("select-promote", help="Select target tag for promote_stable")
    p_promote.add_argument("--requested-tag", default="")
    p_promote.add_argument("--plugin-tag", default=DEFAULT_PLUGIN_TAG)
    p_promote.add_argument("--releases-json", default="")

    p_plan = sub.add_parser("plan", help="Compute 3-slot retention and display-order plan")
    p_plan.add_argument("--active-tag", default="")
    p_plan.add_argument("--action-channel", required=True)
    p_plan.add_argument("--plugin-tag", default=DEFAULT_PLUGIN_TAG)
    p_plan.add_argument("--releases-json", default="")

    p_apply = sub.add_parser("apply", help="Apply 3-slot retention and display ordering via gh")
    p_apply.add_argument("--repo", required=True)
    p_apply.add_argument("--active-tag", default="")
    p_apply.add_argument("--action-channel", required=True)
    p_apply.add_argument("--plugin-tag", default=DEFAULT_PLUGIN_TAG)
    p_apply.add_argument("--skip-order", action="store_true")
    p_apply.add_argument("--republish-delay", type=float, default=2.0)

    args = parser.parse_args(argv)

    if args.command == "select-promote":
        raw = args.releases_json or sys.stdin.read()
        releases = json.loads(raw)
        try:
            print(
                select_promote_target(
                    releases=releases,
                    requested_tag=args.requested_tag,
                    plugin_tag=args.plugin_tag,
                )
            )
            return 0
        except ValueError as exc:
            print(f"ERROR: {exc}", file=sys.stderr)
            return 1

    if args.command == "plan":
        raw = args.releases_json or sys.stdin.read()
        releases = json.loads(raw)
        plan = compute_retention_and_order_plan(
            releases=releases,
            active_tag=args.active_tag,
            action_channel=args.action_channel,
            plugin_tag=args.plugin_tag,
        )
        print(json.dumps(plan, indent=2))
        return 0

    if args.command == "apply":
        result = apply_retention_and_ordering(
            repo=args.repo,
            active_tag=args.active_tag,
            action_channel=args.action_channel,
            plugin_tag=args.plugin_tag,
            enforce_order=not args.skip_order,
            republish_delay_seconds=args.republish_delay,
        )
        print(json.dumps(result, indent=2))
        return 0

    return 2


if __name__ == "__main__":
    raise SystemExit(main())
