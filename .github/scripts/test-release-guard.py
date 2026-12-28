#!/usr/bin/env python3
"""Offline publication decisions; no tag writes, network, credentials or Android SDK."""

from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path
import unittest

spec = spec_from_file_location("guard", Path(__file__).with_name("release-guard.py"))
guard = module_from_spec(spec)
spec.loader.exec_module(guard)

SHA = "a" * 40
TREE = "b" * 40
TAG = "v2.55.0-edge.1"


def release(tag, code):
    apk = f"velo-{tag}-arm64-v8a.apk"
    names = [apk, apk + ".sha256"]
    if tag != "v2.9.18":
        names.append("velo-update.json")
    return dict(
        tag_name=tag,
        draft=False,
        published_at="2026-12-21T12:00:00Z",
        prerelease="-" in tag,
        body=f"<!-- android-version-code: {code} -->\r\nNotes",
        assets=[dict(name=name, size=123, state="uploaded") for name in names],
    )


class PublicationTest(unittest.TestCase):
    def setUp(self):
        self.first = release("v2.9.18", 3000036)
        self.stable = release("v2.54.0", 3000161)

    def test_archive_floor_and_two_asset_bootstrap(self):
        _, high = guard.published([[self.first]])
        self.assertEqual(high, dict(stable=3000036, edge=3000035, preview=3000035))
        for pages in ([], [[]], [[self.stable]], [[release("v2.9.18", 3000037)]]):
            with self.subTest(pages=pages), self.assertRaises(ValueError):
                guard.published(pages)

    def test_rerun_below_a_later_page_or_equal_to_a_prerelease(self):
        codes, high = guard.published(
            [
                [self.stable],
                [release("v2.54.1-preview.1", 3000165)],
                [release("v2.54.1-edge.1", 3000167), self.first],
            ]
        )
        self.assertEqual(high, dict(stable=3000161, preview=3000165, edge=3000167))
        for candidate in (TAG, "v2.55.0", "v2.55.0-preview.1"):
            for code in (3000162, 3000167):
                with (
                    self.subTest(candidate=candidate, code=code),
                    self.assertRaisesRegex(ValueError, "Stale"),
                ):
                    guard.check_order(candidate, code, codes, high)
        with self.assertRaisesRegex(ValueError, "already published"):
            guard.check_order("v2.54.0", 3000168, codes, high)

    def test_no_ignoring_drafts_partial_publications_or_bad_markers(self):
        assets = self.stable["assets"]
        for changes in (
            dict(draft=True),
            dict(published_at=None),
            dict(prerelease=True),
            dict(assets=assets[:-1]),
            dict(assets=[dict(assets[0], size=0)] + assets[1:]),
            dict(assets=assets[:2] + [dict(assets[2], state="new")]),
            dict(body=""),
            dict(body=self.stable["body"] + "\n<!-- android-version-code: ??? -->"),
            dict(body="<!-- android-version-code: 03000161 -->"),
            dict(body="<!-- android-version-code: 2100000001 -->"),
            dict(body="<!-- android-version-code: 3000036 -->"),
        ):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                guard.published([[self.first], [dict(self.stable, **changes)]])

    def test_cannot_adopt_new_tip_tree_tag_or_channel(self):
        approved = dict(
            action="publish",
            repository="yhzion/velo-android",
            tag=TAG,
            channel="edge",
            sha=SHA,
            tree=TREE,
        )
        for change in (
            dict(action="prepare"),
            dict(sha="c" * 40),
            dict(tree=SHA),
            dict(channel="stable"),
            dict(tag="v2.55.0-edge.2"),
        ):
            with (
                self.subTest(change=change),
                self.assertRaisesRegex(ValueError, "approval"),
            ):
                guard.check_approval(dict(approved, **change), TAG, "edge", SHA, TREE)
        for remote in ("", f"{TREE}\trefs/heads/main", f"{SHA}\trefs/heads/other"):
            with self.assertRaisesRegex(ValueError, "Remote main"):
                guard.check_tip(remote, SHA)

    def test_changed_annotation_or_peeled_target(self):
        message = f"{TAG}\n\nrelease-commit: {SHA}\nrelease-channel: edge\n"
        target = dict(type="commit", sha=SHA)
        with self.assertRaisesRegex(ValueError, "Tag target"):
            guard.check_tag(TAG, SHA, "edge", dict(target, sha=TREE), message)
        with self.assertRaisesRegex(ValueError, "Tag target"):
            guard.check_tag(
                TAG,
                SHA,
                "edge",
                target,
                message.replace("channel: edge", "channel: stable"),
            )
        with self.assertRaisesRegex(ValueError, "Push"):
            guard.source(TAG, SHA, "c" * 40, "d" * 40)

    def test_no_retry_after_a_possible_create_even_without_a_visible_release(self):
        for result in ("success", "failure", "cancelled", None):
            step = dict(
                name="Publish the APK, its checksum and the update manifest to the existing tag",
                conclusion=result,
            )
            jobs = [
                dict(
                    name="publish", status="completed", conclusion=result, steps=[step]
                )
            ]
            with (
                self.subTest(result=result),
                self.assertRaisesRegex(ValueError, "may have published"),
            ):
                guard.check_previous_attempt(jobs)
        with self.assertRaisesRegex(ValueError, "Missing previous"):
            guard.check_previous_attempt([])

    def test_run_evidence_must_be_complete_and_match(self):
        current = dict(id=91, head_branch=TAG, head_sha=SHA, run_attempt=2)
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            guard.records(
                [dict(total_count=2, workflow_runs=[current])], "workflow_runs"
            )
        for change in (
            dict(head_sha=TREE),
            dict(head_branch="v2.55.0"),
            dict(run_attempt=1),
        ):
            with self.assertRaisesRegex(ValueError, "Wrong release run"):
                guard.check_runs([dict(current, **change)], {}, TAG, current)
        earlier = dict(
            id=90,
            head_branch="v2.54.1",
            status="completed",
            conclusion="success",
            run_number=127,
        )
        with self.assertRaisesRegex(ValueError, "distribution evidence"):
            guard.check_runs([current, earlier], {}, TAG, current)
        with self.assertRaisesRegex(ValueError, "another run"):
            guard.check_runs(
                [current, dict(earlier, head_branch=TAG)], {}, TAG, current
            )


if __name__ == "__main__":
    unittest.main()
