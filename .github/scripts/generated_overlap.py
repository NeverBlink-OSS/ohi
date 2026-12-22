#!/usr/bin/env python3
"""Marks the open PRs that changed some of the same generated files as a push to main.

Run by .github/workflows/generated-overlap.yml, which says why. Reads BEFORE and AFTER, the
commits of main before and after the push, RUN_URL, the page of the workflow run, and the
GITHUB_REPOSITORY and GITHUB_STEP_SUMMARY that GitHub Actions sets. gh needs GH_TOKEN.

This is a Python script because it can run more than once on a PR: once for each push to main
while the PR is open.
"""

import json
import os
import re
import subprocess

STATUS = "Generated sources overlap"


def run(*args, input=None):
    return subprocess.run(args, check=True, stdout=subprocess.PIPE, text=True, input=input).stdout


def generated(*diff):
    """The files of a diff that .gitattributes marks linguist-generated. The "Generated sources"
    job in test.yml checks that this list is complete."""
    names = run("git", "diff", "--name-only", "-z", *diff)
    if not names:
        return set()
    # With -z, check-attr prints path, attribute and value, each ended by a NUL
    attrs = run("git", "check-attr", "--stdin", "-z", "linguist-generated", input=names)
    fields = attrs.split("\0")
    return {fields[i] for i in range(0, len(fields) - 2, 3) if fields[i + 2] == "set"}


def blob(rev, path):
    """The id of the file at rev, or "" if it has none."""
    return subprocess.run(
        ["git", "rev-parse", "--quiet", "--verify", f"{rev}:{path}"],
        stdout=subprocess.PIPE,
        text=True,
    ).stdout.strip()


def merged_pr(commit):
    """The PR squashed into commit, from the "(#123)" GitHub puts at the end of the subject."""
    subject = run("git", "log", "-1", "--format=%s", commit).strip()
    match = re.search(r"\(#(\d+)\)$", subject)
    return int(match.group(1)) if match else None


def overlap(before, after, main_files, head):
    """The generated files that both main and the PR at head changed, and that differ."""
    # A PR that already holds the new commits ran its CI against them
    if subprocess.run(["git", "merge-base", "--is-ancestor", after, head]).returncode == 0:
        return []
    # The PR's own changes: from where it left the old main to its head. Leave out the files
    # that are the same in the PR as on main, such as in a PR stacked on the one that was merged.
    return sorted(
        path
        for path in main_files & generated(f"{before}...{head}")
        if blob(head, path) != blob(after, path)
    )


def mark(number, head, files):
    print(f"::warning::#{number} changes {len(files)} of the same generated files as main")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        print(f"### #{number}\n", file=summary)
        for path in files:
            print(f"- {path}", file=summary)
        print(file=summary)
    run(
        "gh", "api", "--silent", f"repos/{os.environ['GITHUB_REPOSITORY']}/statuses/{head}",
        "-f", "state=failure",
        "-f", f"context={STATUS}",
        "-f", f"description=main changed {len(files)} of the same generated files. "
        "Rebase and run ./mill regenerate.",
        "-f", f"target_url={os.environ['RUN_URL']}",
    )  # fmt: skip


def main():
    before = os.environ["BEFORE"]
    after = os.environ["AFTER"]

    main_files = generated(before, after)
    if not main_files:
        print("The new commits on main change no generated file.")
        return
    print(f"Generated files changed on main by {before}..{after}:")
    print("\n".join(sorted(main_files)))

    # Skipped in case GitHub still lists it as open
    merged = merged_pr(after)
    list_prs = "gh pr list --base main --state open --limit 1000 --json number,headRefOid"
    prs = json.loads(run(*list_prs.split()))
    for pr in prs:
        number, head = pr["number"], pr["headRefOid"]
        if number == merged:
            continue
        run("git", "fetch", "--quiet", "--no-tags", "origin", f"refs/pull/{number}/head")
        files = overlap(before, after, main_files, head)
        if files:
            mark(number, head, files)


if __name__ == "__main__":
    main()
