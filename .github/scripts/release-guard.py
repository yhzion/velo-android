#!/usr/bin/env python3
"""Velo publication boundary. Only `tag` writes, and only against a separate owner approval."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[2]
REPO = "yhzion/velo-android"
ORIGIN = re.compile(
    r"(?:https://github\.com/|git@github\.com:)yhzion/velo-android(?:\.git)?"
)
SHA = re.compile("[0-9a-f]{40}")
TAG = re.compile(
    r"v(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})"
    r"(?:-(edge|preview)\.([1-9][0-9]{0,8}))?"
)
ARCHIVE_MAX = 3_000_035
FIRST = "v2.9.18"
CREATE_STEP = (
    "Publish the APK, its checksum and the update manifest to the existing tag"
)


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def run(*args):
    return subprocess.run(
        args, cwd=ROOT, check=True, stdout=subprocess.PIPE, text=True
    ).stdout.rstrip("\n")


def api(path, *, pages=False):
    flags = ("--paginate", "--slurp") if pages else ()
    return json.loads(
        run("gh", "api", "--hostname", "github.com", *flags, f"repos/{REPO}/{path}")
    )


def parse_tag(tag):
    match = TAG.fullmatch(tag)
    require(match, "Malformed release tag")
    version = tuple(map(int, match.group(1, 2, 3)))
    require((2, 5, 3) < version <= (2100, 0, 0), f"Invalid release base: {tag}")
    return version, match[4] or "stable"


def version_code(tag, number):
    # Use the build's version authority, including the public (not archive) offset.
    values = run(
        "bash",
        ".github/scripts/release-version.sh",
        tag,
        (ROOT / "VERSION").read_text().rstrip("\n"),
        str(number),
        REPO,
    )
    return values.rsplit("=", 1)[1]


def annotation(tag, commit, channel):
    require(
        SHA.fullmatch(commit) and parse_tag(tag)[1] == channel,
        "Candidate SHA or channel mismatch",
    )
    return f"{tag}\n\nrelease-commit: {commit}\nrelease-channel: {channel}"


def check_tag(tag, commit, channel, target, message):
    require(
        target["type"] == "commit"
        and target["sha"] == commit
        and message.rstrip("\n") == annotation(tag, commit, channel),
        "Tag target or approved channel changed",
    )


def source(tag, commit, obj, after):
    require(
        SHA.fullmatch(obj) and after in (commit, obj), "Push and checked-out tag differ"
    )
    channel = parse_tag(tag)[1]
    header, message = run("git", "cat-file", "tag", obj).split("\n\n", 1)
    require(
        header.startswith(f"object {commit}\ntype commit\ntag {tag}\n"),
        "Wrong annotated tag",
    )
    require(
        message == annotation(tag, commit, channel),
        "Tag does not carry the approved release",
    )
    return channel


def published(pages):
    """No filtering out a record just because its evidence is missing. Drafts need reconciliation too."""
    require(isinstance(pages, list) and pages, "Missing release pages")
    codes = {}
    seen = set()
    high = dict.fromkeys(("stable", "edge", "preview"), ARCHIVE_MAX)
    for page in pages:
        require(isinstance(page, list) and page, "Empty release page")
        for release in page:
            tag = release["tag_name"]
            version, channel = parse_tag(tag)
            require(
                release["draft"] is False
                and isinstance(release["published_at"], str)
                and release["published_at"].strip()
                and release["prerelease"] is (channel != "stable"),
                f"{tag}: unresolved release or wrong channel",
            )
            markers = [
                line
                for line in release["body"].splitlines()
                if "<!-- android-version-code" in line
            ]
            match = len(markers) == 1 and re.fullmatch(
                r"<!-- android-version-code: ([1-9][0-9]{0,9}) -->", markers[0]
            )
            require(match, f"{tag}: expected exactly one version-code marker line")
            code = int(match[1])
            require(
                ARCHIVE_MAX < code <= 2_100_000_000
                and tag not in codes
                and code not in seen,
                f"{tag}: out-of-range or duplicate release code/tag",
            )
            apk = f"velo-{tag}-arm64-v8a.apk"
            required = {apk, apk + ".sha256"}
            # Older public releases predate the update manifest.
            if version >= (2, 16, 1):
                required.add("velo-update.json")
            names = set()
            for asset in release["assets"]:
                require(
                    asset["state"] == "uploaded"
                    and type(asset["size"]) is int
                    and asset["size"] > 0
                    and asset["name"] not in names,
                    f"{tag}: unfinished asset",
                )
                names.add(asset["name"])
                required.discard(asset["name"])
            require(not required, f"{tag}: missing release assets")
            codes[tag] = code
            seen.add(code)
            high[channel] = max(high[channel], code)
    require(
        codes.get(FIRST) == ARCHIVE_MAX + 1,
        "No evidence of the public bootstrap release",
    )
    return codes, high


def check_order(tag, code, codes, high):
    require(tag not in codes, f"{tag}: already published; verify, do not recreate")
    require(
        code > max(high.values()),
        f"Stale versionCode {code}; distributed high water: {high}",
    )


def records(pages, key):
    require(isinstance(pages, list) and pages, f"Missing {key} pages")
    rows = []
    for page in pages:
        require(isinstance(page[key], list), f"Malformed {key} page")
        rows.extend(page[key])
    require(
        rows
        and all(p["total_count"] == len(rows) for p in pages)
        and len({item["id"] for item in rows}) == len(rows),
        f"Incomplete or changing {key} history",
    )
    return rows


def check_runs(runs, codes, tag, current=None):
    # A deleted release is not permission to reuse its code. Run 1 was skipped;
    # it is accounted for independently by the first public APK above.
    found = False
    for run_info in runs:
        if current and run_info["id"] == current["id"]:
            require(
                all(run_info[key] == value for key, value in current.items()),
                "Wrong release run or attempt",
            )
            found = True
            continue
        require(run_info["head_branch"] != tag, f"{tag}: another run already exists")
        if run_info["status"] != "completed":
            # Never make a queued successor block the run ahead of it. A
            # concurrently executing old workflow, on the other hand, is unsafe.
            require(
                current and run_info["status"] in ("queued", "pending", "requested"),
                "Another release is in flight",
            )
            continue
        require(run_info["conclusion"], "Missing earlier release outcome")
        # A failure after creation can still have distributed an APK. Cross-check
        # its marker too; only an unsuccessful run with no release may leave a gap.
        if run_info["conclusion"] == "success" or run_info["head_branch"] in codes:
            require(
                codes.get(run_info["head_branch"])
                == ARCHIVE_MAX + run_info["run_number"],
                "A successful run lacks matching distribution evidence",
            )
    require(current is None or found, "Missing current release run")


def check_previous_attempt(jobs):
    # Even a failed or cancelled create could have written a release or draft.
    publish = [job for job in jobs if job["name"] == "publish"]
    require(
        len(publish) == 1 and publish[0]["status"] == "completed",
        "Missing previous publish job evidence",
    )
    job = publish[0]
    if job["conclusion"] != "skipped":
        steps = [step for step in job["steps"] if step["name"] == CREATE_STEP]
        require(
            len(steps) == 1 and steps[0]["conclusion"] == "skipped",
            "Earlier attempt may have published; reconcile with the owner",
        )


def history(tag, current=None):
    codes, high = published(api("releases?per_page=100", pages=True))
    runs = records(
        api("actions/workflows/release.yml/runs?per_page=100", pages=True),
        "workflow_runs",
    )
    check_runs(runs, codes, tag, current)
    print("Distributed version codes (archive floor included):", high)
    return codes, high


def publish():
    env = os.environ
    tag, commit, obj = env["GITHUB_REF_NAME"], env["COMMIT"], env["TAG_OBJECT"]
    require(
        env["GITHUB_REPOSITORY_ID"] == "1470994129"
        and env["GITHUB_REPOSITORY"] == REPO
        and env["GITHUB_REF"] == f"refs/tags/{tag}"
        and env["GITHUB_EVENT_NAME"] == "push",
        "Wrong release context",
    )
    require(
        run("git", "rev-parse", "HEAD") == commit and SHA.fullmatch(obj),
        "Wrong publish checkout or tag",
    )
    number, attempt, run_id = (
        int(env["GITHUB_RUN_" + key]) for key in ("NUMBER", "ATTEMPT", "ID")
    )
    code = version_code(tag, number)
    require(
        code == env["APK_VERSION_CODE"] and attempt > 0,
        "APK versionCode or run attempt mismatch",
    )
    current = dict(
        id=run_id,
        run_number=number,
        run_attempt=attempt,
        event="push",
        head_sha=commit,
        head_branch=tag,
        status="in_progress",
    )
    for prior in range(1, attempt):
        jobs = api(
            f"actions/runs/{run_id}/attempts/{prior}/jobs?per_page=100", pages=True
        )
        check_previous_attempt(records(jobs, "jobs"))
    check_order(tag, int(code), *history(tag, current))
    ref = api(f"git/ref/tags/{tag}")["object"]
    require(ref["type"] == "tag" and ref["sha"] == obj, "Tag object changed")
    remote = api(f"git/tags/{obj}")
    require(remote["tag"] == tag and remote["sha"] == obj, "Wrong annotated tag")
    check_tag(tag, commit, env["CHANNEL"], remote["object"], remote["message"])


def check_approval(record, tag, channel, commit, tree):
    require(
        SHA.fullmatch(commit) and SHA.fullmatch(tree) and parse_tag(tag)[1] == channel,
        "Require full SHA, tested tree and matching tag/channel",
    )
    expected = dict(
        action="publish",
        repository=REPO,
        tag=tag,
        channel=channel,
        sha=commit,
        tree=tree,
    )
    require(
        all(record[key] == value for key, value in expected.items()),
        "Candidate differs from owner approval; obtain a new approval",
    )


def check_tip(refs, commit):
    require(
        refs == f"{commit}\trefs/heads/main",
        "Remote main is not the approved SHA; stop for review",
    )


def create_tag(args):
    tag, channel, commit, tree = args.tag, args.channel, args.sha, args.tree
    approval = args.approval
    require(
        approval.is_absolute()
        and approval.is_file()
        and ROOT not in approval.resolve().parents
        and approval.stat().st_uid == os.getuid()
        and not approval.stat().st_mode & 0o077,
        "Use a private owner approval outside the checkout",
    )
    check_approval(json.loads(approval.read_text()), tag, channel, commit, tree)
    for flags in ((), ("--push",)):
        require(
            ORIGIN.fullmatch(
                run("git", "remote", "get-url", *flags, "--all", "origin")
            ),
            "Unexpected origin",
        )
    require(
        run("git", "rev-parse", "HEAD") == commit
        and run("git", "rev-parse", "HEAD^{tree}") == tree
        and not run("git", "status", "--porcelain", "--untracked-files=all"),
        "Use a clean approved checkout",
    )
    # Check VERSION; the eventual run number is not known yet.
    version_code(tag, 1)
    base = tag[1:].split("-")[0]
    os.environ.pop("CHANGELOG", None)
    run("bash", ".github/scripts/changelog.sh", "order")
    print(run("bash", ".github/scripts/changelog.sh", "section", base))
    headings = (ROOT / "CHANGELOG.md").read_text().split("\n## ", 2)
    require(
        len(headings) == 3
        and headings[1].rstrip() == "Unreleased"
        and re.fullmatch(
            re.escape(base) + r" - [0-9]{4}-[0-9]{2}-[0-9]{2}",
            headings[2].split("\n")[0],
        ),
        "Require empty Unreleased immediately followed by the dated release",
    )
    codes, _ = history(tag)
    require(
        tag not in codes and "v" + base not in codes,
        "Release or stable base already published",
    )
    require(
        not run("git", "tag", "-l", tag, "v" + base), "Local tag or stable base exists"
    )
    ref = "refs/tags/" + tag
    existing = run(
        "git",
        "ls-remote",
        "--refs",
        "origin",
        "refs/tags/v" + base,
        "refs/tags/v" + base + "-*",
    )
    refs = [line.split("\t")[1] for line in existing.splitlines()]
    require(
        ref not in refs and "refs/tags/v" + base not in refs,
        "Remote tag or stable base exists",
    )
    if channel == "edge":
        nums = [
            int(r.rsplit(".", 1)[1])
            for r in refs
            if r.startswith("refs/tags/v" + base + "-edge.")
        ]
        require(
            tag == f"v{base}-edge.{max(nums, default=0) + 1}",
            "Not the next Edge number",
        )
    message = annotation(tag, commit, channel)
    check_tip(
        run("git", "ls-remote", "--exit-code", "origin", "refs/heads/main"), commit
    )
    run("git", "tag", "-a", tag, "-m", message, commit)
    obj = run("git", "rev-parse", ref)
    source(tag, commit, obj, obj)
    check_tip(
        run("git", "ls-remote", "--exit-code", "origin", "refs/heads/main"), commit
    )
    run("git", "push", "--no-follow-tags", "origin", f"{obj}:{ref}")
    remote = run("git", "ls-remote", "--exit-code", "origin", ref, ref + "^{}")
    require(
        remote.splitlines() == [f"{obj}\t{ref}", f"{commit}\t{ref}^{{}}"],
        "Tag changed after push; investigate, never re-push",
    )
    print(f"Pushed {tag} ({obj}) -> {commit}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    tag = commands.add_parser("tag", help="create and push the approved annotated tag")
    tag.add_argument("--approval", required=True, type=Path)
    for key in ("channel", "tag", "sha", "tree"):
        tag.add_argument("--" + key, required=True)
    build = commands.add_parser(
        "source", help="validate checked-out tag and print its channel"
    )
    for key in ("tag", "commit", "object", "after"):
        build.add_argument(key)
    commands.add_parser("publish", help="read-only check before gh release create")
    args = parser.parse_args()
    if args.command == "tag":
        create_tag(args)
    elif args.command == "source":
        print(source(args.tag, args.commit, args.object, args.after))
    else:
        publish()


if __name__ == "__main__":
    try:
        main()
    except (
        KeyError,
        TypeError,
        ValueError,
        IndexError,
        OSError,
        subprocess.CalledProcessError,
    ) as error:
        sys.exit(f"release-guard: STOP: {error}")
