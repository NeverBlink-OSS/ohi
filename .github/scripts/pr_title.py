#!/usr/bin/env python3
"""Checks that a PR title starts with the branch's issue tag, possibly among others:
`LNK-1: Make the repo` or `LNK-1, ABC-2: Make the repo`.

Run by .github/workflows/git-lint.yml. Reads BRANCH_TAG, PR_TITLE and the GITHUB_OUTPUT that
GitHub Actions sets, and writes the title's other tags to the other-tags output.

This is a Python script because it can run more than once on a PR: each time it is opened,
edited, pushed to or reopened.
"""

import os
import re
import sys


def main():
    branch_tag = os.environ["BRANCH_TAG"]
    title = os.environ["PR_TITLE"]

    match = re.match(r"([A-Z]+-[0-9]+(?:,\s*[A-Z]+-[0-9]+)*):\s+\S", title)
    if not match:
        print(
            f"::error::Bad PR title: '{title}'. "
            f"Use '{branch_tag}: Title' or '{branch_tag}, ABC-123: Title'."
        )
        sys.exit(1)

    tags = re.split(r",\s*", match.group(1))
    if branch_tag not in tags:
        print(
            f"::error::The PR title tags ({', '.join(tags)}) "
            f"don't include the branch's issue tag {branch_tag}."
        )
        sys.exit(1)

    # The branch's own tag is already searched for in the `git-lint` job.
    other_tags = [tag for tag in tags if tag != branch_tag]
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        print(f"other-tags={' '.join(other_tags)}", file=output)


if __name__ == "__main__":
    main()
