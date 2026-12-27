#!/usr/bin/env python3
"""Unit tests for scripts/release_retention.py covering all 3-slot permutations."""

from __future__ import annotations

import hashlib
import io
import json
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

import release_retention
from release_retention import (
    DEFAULT_PLUGIN_TAG,
    classify_release,
    compute_retention_and_order_plan,
    republish_release_preserving_tag,
    select_promote_target,
)


def make_release(
    tag: str,
    published_at: str,
    *,
    prerelease: bool = False,
    latest: bool = False,
    draft: bool = False,
    name: str | None = None,
) -> dict:
    return {
        "tagName": tag,
        "name": name or tag,
        "isDraft": draft,
        "isPrerelease": prerelease,
        "isLatest": latest,
        "publishedAt": published_at,
        "createdAt": published_at,
    }


class ReleaseRetentionTests(unittest.TestCase):
    def test_classify_release_channels(self) -> None:
        self.assertEqual(
            classify_release(make_release("v2.0.79", "2026-12-25T16:42:13Z", latest=True)),
            "stable",
        )
        self.assertEqual(
            classify_release(make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T10:00:00Z")),
            "plugin",
        )
        # Even if someone manually marked plugin-navidrome as prerelease, it stays in the plugin slot.
        self.assertEqual(
            classify_release(
                make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T10:00:00Z", prerelease=True)
            ),
            "plugin",
        )
        self.assertEqual(
            classify_release(make_release("v2.0.88", "2026-12-26T14:05:12Z", prerelease=True)),
            "test",
        )
        self.assertEqual(
            classify_release(make_release("v2.0.89", "2026-12-26T15:00:00Z", draft=True)),
            "draft",
        )

    def test_push_test_keeps_all_3_slots_and_reorders_plugin_then_stable(self) -> None:
        releases = [
            make_release("v2.0.88", "2026-12-26T14:05:12Z", prerelease=True),
            make_release("v2.0.87", "2026-12-26T12:00:00Z", prerelease=True),
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T10:00:00Z"),
            make_release("v2.0.79", "2026-12-25T16:42:13Z", latest=True),
            make_release("v2.0.78", "2026-12-24T16:42:13Z"),
        ]
        plan = compute_retention_and_order_plan(
            releases, active_tag="v2.0.88", action_channel="prerelease"
        )
        self.assertEqual(plan["kept_stable"], "v2.0.79")
        self.assertEqual(plan["kept_plugin"], DEFAULT_PLUGIN_TAG)
        self.assertEqual(plan["kept_test"], "v2.0.88")
        self.assertEqual(plan["display_order"], ["v2.0.79", DEFAULT_PLUGIN_TAG, "v2.0.88"])
        self.assertEqual(set(plan["delete_tags"]), {"v2.0.87", "v2.0.78"})
        self.assertEqual(
            plan["republish_order"],
            [
                {
                    "slot": "plugin",
                    "tag": DEFAULT_PLUGIN_TAG,
                    "prerelease": False,
                    "make_latest": "false",
                },
                {
                    "slot": "stable",
                    "tag": "v2.0.79",
                    "prerelease": False,
                    "make_latest": "true",
                },
            ],
        )

    def test_publish_plugin_keeps_newer_test_even_when_stable_timestamp_is_newer(self) -> None:
        # Realistic state after a previous push-test reordered stable > plugin > test:
        # stable (v2.0.79) has a newer published_at than test (v2.0.88), and now plugin
        # was just updated at T=15:00:00Z.
        releases = [
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T15:00:00Z"),
            make_release("v2.0.79", "2026-12-26T14:06:00Z", latest=True),
            make_release("v2.0.88", "2026-12-26T14:05:12Z", prerelease=True),
        ]
        plan = compute_retention_and_order_plan(
            releases, active_tag=DEFAULT_PLUGIN_TAG, action_channel="plugin"
        )
        self.assertEqual(plan["kept_stable"], "v2.0.79")
        self.assertEqual(plan["kept_plugin"], DEFAULT_PLUGIN_TAG)
        # CRITICAL: v2.0.88 must NOT be pruned because semver 2.0.88 > 2.0.79!
        self.assertEqual(plan["kept_test"], "v2.0.88")
        self.assertEqual(plan["delete_tags"], [])
        # Only stable needs to be republished above plugin; plugin is already above test.
        self.assertEqual(
            plan["republish_order"],
            [
                {
                    "slot": "stable",
                    "tag": "v2.0.79",
                    "prerelease": False,
                    "make_latest": "true",
                }
            ],
        )

    def test_promote_stable_preserves_plugin_and_prunes_old_stable_and_older_test(self) -> None:
        # After gh release edit promoted v2.0.88 to stable (with its old timestamp 14:05),
        # plugin-navidrome is newer (14:10), old stable v2.0.79 is at 14:06, old test v2.0.87 is at 12:00.
        releases = [
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T14:10:00Z"),
            make_release("v2.0.79", "2026-12-26T14:06:00Z", latest=False),
            make_release("v2.0.88", "2026-12-26T14:05:12Z", prerelease=False, latest=True),
            make_release("v2.0.87", "2026-12-26T12:00:00Z", prerelease=True),
        ]
        plan = compute_retention_and_order_plan(
            releases, active_tag="v2.0.88", action_channel="stable"
        )
        self.assertEqual(plan["kept_stable"], "v2.0.88")
        self.assertEqual(plan["kept_plugin"], DEFAULT_PLUGIN_TAG)
        self.assertEqual(plan["kept_test"], "")
        self.assertEqual(set(plan["delete_tags"]), {"v2.0.79", "v2.0.87"})
        # Promoted stable v2.0.88 has timestamp 14:05 < plugin 14:10, so republish stable only.
        self.assertEqual(
            plan["republish_order"],
            [
                {
                    "slot": "stable",
                    "tag": "v2.0.88",
                    "prerelease": False,
                    "make_latest": "true",
                }
            ],
        )

    def test_direct_stable_already_in_order_needs_zero_republishes(self) -> None:
        releases = [
            make_release("v2.0.89", "2026-12-26T16:00:00Z", latest=True),
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T15:00:00Z"),
            make_release("v2.0.79", "2026-12-25T16:42:13Z"),
        ]
        plan = compute_retention_and_order_plan(
            releases, active_tag="v2.0.89", action_channel="stable"
        )
        self.assertEqual(plan["kept_stable"], "v2.0.89")
        self.assertEqual(plan["kept_plugin"], DEFAULT_PLUGIN_TAG)
        self.assertEqual(plan["kept_test"], "")
        self.assertEqual(plan["delete_tags"], ["v2.0.79"])
        self.assertEqual(plan["republish_order"], [])

    def test_already_ordered_3_slots_needs_zero_republishes(self) -> None:
        releases = [
            make_release("v2.0.79", "2026-12-26T16:04:00Z", latest=True),
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T16:02:00Z"),
            make_release("v2.0.88", "2026-12-26T16:00:00Z", prerelease=True),
        ]
        plan = compute_retention_and_order_plan(
            releases, active_tag="v2.0.79", action_channel="stable"
        )
        self.assertEqual(plan["republish_order"], [])
        self.assertEqual(plan["delete_tags"], [])
        self.assertEqual(plan["ensure_latest_tag"], "")

    def test_two_slots_stable_and_test_without_plugin(self) -> None:
        releases = [
            make_release("v2.0.88", "2026-12-26T14:05:12Z", prerelease=True),
            make_release("v2.0.79", "2026-12-25T16:42:13Z", latest=True),
        ]
        plan = compute_retention_and_order_plan(
            releases, active_tag="v2.0.88", action_channel="prerelease"
        )
        self.assertEqual(plan["kept_stable"], "v2.0.79")
        self.assertEqual(plan["kept_plugin"], "")
        self.assertEqual(plan["kept_test"], "v2.0.88")
        self.assertEqual(
            plan["republish_order"],
            [
                {
                    "slot": "stable",
                    "tag": "v2.0.79",
                    "prerelease": False,
                    "make_latest": "true",
                }
            ],
        )

    def test_two_slots_plugin_and_test_without_stable(self) -> None:
        releases = [
            make_release("v2.0.88", "2026-12-26T14:05:12Z", prerelease=True),
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T10:00:00Z"),
        ]
        plan = compute_retention_and_order_plan(
            releases, active_tag="v2.0.88", action_channel="prerelease"
        )
        self.assertEqual(plan["kept_stable"], "")
        self.assertEqual(plan["kept_plugin"], DEFAULT_PLUGIN_TAG)
        self.assertEqual(plan["kept_test"], "v2.0.88")
        self.assertEqual(
            plan["republish_order"],
            [
                {
                    "slot": "plugin",
                    "tag": DEFAULT_PLUGIN_TAG,
                    "prerelease": False,
                    "make_latest": "false",
                }
            ],
        )

    def test_equal_timestamps_trigger_republish_for_strict_order(self) -> None:
        releases = [
            make_release("v2.0.79", "2026-12-26T16:00:00Z", latest=True),
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T16:00:00Z"),
            make_release("v2.0.88", "2026-12-26T15:00:00Z", prerelease=True),
        ]
        plan = compute_retention_and_order_plan(
            releases, active_tag=DEFAULT_PLUGIN_TAG, action_channel="plugin"
        )
        self.assertEqual(
            [item["tag"] for item in plan["republish_order"]],
            ["v2.0.79"],
        )

    def test_select_promote_target_excludes_plugin_release(self) -> None:
        releases = [
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T16:00:00Z", prerelease=True),
            make_release("v2.0.88", "2026-12-26T14:05:12Z", prerelease=True),
            make_release("v2.0.79", "2026-12-25T16:42:13Z", latest=True),
        ]
        self.assertEqual(select_promote_target(releases), "v2.0.88")
        self.assertEqual(select_promote_target(releases, requested_tag="2.0.88"), "v2.0.88")
        with self.assertRaises(ValueError):
            select_promote_target(releases, requested_tag=DEFAULT_PLUGIN_TAG)

    def test_select_promote_target_errors_when_only_plugin_and_stable_exist(self) -> None:
        releases = [
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T16:00:00Z"),
            make_release("v2.0.79", "2026-12-25T16:42:13Z", latest=True),
        ]
        with self.assertRaises(ValueError):
            select_promote_target(releases)

    def test_republish_release_preserving_tag_happy_path_and_sha256_check(self) -> None:
        payload_bytes = b"fake-wlxplugin-zip-bytes"
        sha = hashlib.sha256(payload_bytes).hexdigest()
        sums_bytes = f"{sha}  weilox.navidrome.wlxplugin\n".encode("utf-8")

        api_calls: list[tuple[str, str, dict | None]] = []

        def fake_gh_api(method: str, endpoint: str, payload: dict | None = None):
            api_calls.append((method, endpoint, payload))
            if method == "GET" and endpoint == "repos/o/r/releases/tags/plugin-navidrome":
                return {
                    "id": 101,
                    "name": "WeiloX Official Navidrome Plugin (v1.1.1)",
                    "body": "notes",
                    "target_commitish": "abc123",
                    "assets": [
                        {
                            "name": "weilox.navidrome.wlxplugin",
                            "size": len(payload_bytes),
                            "content_type": "application/octet-stream",
                        },
                        {
                            "name": "SHA256SUMS.txt",
                            "size": len(sums_bytes),
                            "content_type": "text/plain",
                        },
                    ],
                }
            if method == "POST" and endpoint == "repos/o/r/releases":
                self.assertTrue(payload["draft"])
                self.assertTrue(payload["tag_name"].startswith("__restage-plugin-navidrome-"))
                return {"id": 202}
            if method == "GET" and endpoint == "repos/o/r/releases/202":
                return {
                    "id": 202,
                    "assets": [
                        {"name": "weilox.navidrome.wlxplugin", "size": len(payload_bytes)},
                        {"name": "SHA256SUMS.txt", "size": len(sums_bytes)},
                    ],
                }
            if method == "DELETE" and endpoint == "repos/o/r/releases/101":
                return None
            if method == "PATCH" and endpoint == "repos/o/r/releases/202":
                return {"id": 202, "draft": False}
            raise AssertionError(f"Unexpected API call: {method} {endpoint}")

        def fake_run_cmd(cmd: list[str], *, input_text: str | None = None) -> str:
            self.assertEqual(cmd[:3], ["gh", "release", "download"])
            out_dir = Path(cmd[cmd.index("--dir") + 1])
            (out_dir / "weilox.navidrome.wlxplugin").write_bytes(payload_bytes)
            (out_dir / "SHA256SUMS.txt").write_bytes(sums_bytes)
            return ""

        def fake_upload(repo: str, release_id: int, asset_path: Path, content_type: str):
            self.assertEqual(release_id, 202)
            return {"name": asset_path.name, "size": asset_path.stat().st_size}

        with (
            mock.patch.object(release_retention, "_gh_api_json", side_effect=fake_gh_api),
            mock.patch.object(release_retention, "_run_cmd", side_effect=fake_run_cmd),
            mock.patch.object(release_retention, "_upload_asset_to_release", side_effect=fake_upload),
        ):
            republish_release_preserving_tag(
                "o/r",
                "plugin-navidrome",
                prerelease=False,
                make_latest="false",
            )

        methods_endpoints = [(m, e) for m, e, _ in api_calls]
        self.assertEqual(
            methods_endpoints,
            [
                ("GET", "repos/o/r/releases/tags/plugin-navidrome"),
                ("POST", "repos/o/r/releases"),
                ("GET", "repos/o/r/releases/202"),
                ("DELETE", "repos/o/r/releases/101"),
                ("PATCH", "repos/o/r/releases/202"),
            ],
        )
        patch_payload = api_calls[-1][2]
        self.assertEqual(patch_payload["tag_name"], "plugin-navidrome")
        self.assertFalse(patch_payload["draft"])
        self.assertFalse(patch_payload["prerelease"])
        self.assertEqual(patch_payload["make_latest"], "false")

    def test_republish_cleans_up_draft_and_preserves_old_release_on_upload_error(self) -> None:
        payload_bytes = b"apk-bytes"
        api_calls: list[tuple[str, str]] = []

        def fake_gh_api(method: str, endpoint: str, payload: dict | None = None):
            api_calls.append((method, endpoint))
            if method == "GET" and endpoint == "repos/o/r/releases/tags/v2.0.79":
                return {
                    "id": 101,
                    "name": "WeiloX v2.0.79",
                    "body": "notes",
                    "target_commitish": "def456",
                    "assets": [{"name": "a.apk", "size": len(payload_bytes)}],
                }
            if method == "POST" and endpoint == "repos/o/r/releases":
                return {"id": 303}
            if method == "DELETE" and endpoint == "repos/o/r/releases/303":
                return None
            raise AssertionError(f"Unexpected API call: {method} {endpoint}")

        def fake_run_cmd(cmd: list[str], *, input_text: str | None = None) -> str:
            out_dir = Path(cmd[cmd.index("--dir") + 1])
            (out_dir / "a.apk").write_bytes(payload_bytes)
            return ""

        with (
            mock.patch.object(release_retention, "_gh_api_json", side_effect=fake_gh_api),
            mock.patch.object(release_retention, "_run_cmd", side_effect=fake_run_cmd),
            mock.patch.object(
                release_retention,
                "_upload_asset_to_release",
                side_effect=RuntimeError("simulated upload failure"),
            ),
        ):
            with self.assertRaises(RuntimeError):
                republish_release_preserving_tag(
                    "o/r", "v2.0.79", prerelease=False, make_latest="true"
                )

        # Draft 303 was cleaned up, and old published release 101 was NEVER deleted!
        self.assertIn(("DELETE", "repos/o/r/releases/303"), api_calls)
        self.assertNotIn(("DELETE", "repos/o/r/releases/101"), api_calls)

    def test_cli_plan_and_select_promote_subcommands(self) -> None:
        releases = [
            make_release("v2.0.88", "2026-12-26T14:05:12Z", prerelease=True),
            make_release(DEFAULT_PLUGIN_TAG, "2026-12-26T10:00:00Z"),
            make_release("v2.0.79", "2026-12-25T16:42:13Z", latest=True),
        ]
        raw = json.dumps(releases)

        buf = io.StringIO()
        with redirect_stdout(buf):
            rc = release_retention.main(["select-promote", "--releases-json", raw])
        self.assertEqual(rc, 0)
        self.assertEqual(buf.getvalue().strip(), "v2.0.88")

        buf2 = io.StringIO()
        with redirect_stdout(buf2):
            rc2 = release_retention.main(
                ["plan", "--active-tag", "v2.0.88", "--action-channel", "prerelease", "--releases-json", raw]
            )
        self.assertEqual(rc2, 0)
        parsed = json.loads(buf2.getvalue())
        self.assertEqual(parsed["display_order"], ["v2.0.79", DEFAULT_PLUGIN_TAG, "v2.0.88"])


if __name__ == "__main__":
    unittest.main()
