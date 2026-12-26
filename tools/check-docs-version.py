#!/usr/bin/env python3
"""Checks that the Kest version the docs name is at most one release behind GitHub.

The docs name a release in several places: the site's version, install pins, BOM coordinates and
the "current release" sentences. Each of them must be one of the two newest stable releases: the
latest, or the release before it. Prereleases (the dev channel) and drafts are ignored, so a dev
build does not count as a release the docs must follow.

Run from the repository root. A token is optional, but avoids GitHub's anonymous rate limit:

    GITHUB_TOKEN=... python3 tools/check-docs-version.py

Exit status 0: every version the docs name is allowed. 1: a version is out of range, or the
release list or the site version could not be read.
"""
import json
import os
import re
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPO = os.environ.get("GITHUB_REPOSITORY", "jamie-codez/kest")
SITE_FILE = ROOT / "website" / "src" / "lib" / "site.ts"
DOC_FILES = sorted([ROOT / "README.md", *(ROOT / "website" / "content").rglob("*.mdx")])
SITE_PATTERN = re.compile(r'version: "(\d+\.\d+\.\d+)"')
# Each pattern captures the version in group 1. A leading "v" (a JitPack tag) is allowed.
DOC_PATTERNS = [
    re.compile(r"KEST_VERSION=v?(\d+\.\d+\.\d+)"),
    re.compile(r"--kest-version[ `]+v?(\d+\.\d+\.\d+)"),
    re.compile(r"such as `v?(\d+\.\d+\.\d+)`"),
    re.compile(r"bom:v?(\d+\.\d+\.\d+)"),
    re.compile(r"Kest is at version `v?(\d+\.\d+\.\d+)`"),
    re.compile(r"current release is \*\*v?(\d+\.\d+\.\d+)\*\*"),
    re.compile(r"released packages are v?(\d+\.\d+\.\d+)"),
    re.compile(r"stable version \(`v?(\d+\.\d+\.\d+)`\)"),
]
TAG = re.compile(r"v(\d+)\.(\d+)\.(\d+)")


def fetch_stable_releases():
    """Returns the stable release versions, newest first, as (major, minor, patch, text)."""
    headers = {"Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28"}
    token = os.environ.get("GITHUB_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    releases = []
    for page in range(1, 11):
        url = f"https://api.github.com/repos/{REPO}/releases?per_page=100&page={page}"
        with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=30) as resp:
            batch = json.load(resp)
        releases.extend(batch)
        if len(batch) < 100:
            break
    stable = []
    for release in releases:
        if release.get("draft") or release.get("prerelease"):
            continue
        match = TAG.fullmatch(release["tag_name"])
        if match:
            major, minor, patch = (int(part) for part in match.groups())
            stable.append((major, minor, patch, f"{major}.{minor}.{patch}"))
    return sorted(stable, reverse=True)


def find_doc_versions():
    """Yields (file, line number, version) for every version the docs name."""
    for path in [SITE_FILE, *DOC_FILES]:
        for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
            patterns = [SITE_PATTERN] if path == SITE_FILE else DOC_PATTERNS
            for pattern in patterns:
                for match in pattern.finditer(line):
                    yield path, number, match.group(1)


def main():
    try:
        stable = fetch_stable_releases()
    except (OSError, ValueError, KeyError) as error:
        print(f"could not read the GitHub releases of {REPO}: {error}", file=sys.stderr)
        return 1
    if len(stable) < 2:
        print(f"expected at least two stable releases on {REPO}, found {len(stable)}", file=sys.stderr)
        return 1
    allowed = [release[3] for release in stable[:2]]

    site = SITE_PATTERN.search(SITE_FILE.read_text(encoding="utf-8"))
    if site is None:
        print(f"no version found in {SITE_FILE.relative_to(ROOT)}", file=sys.stderr)
        return 1

    found = list(find_doc_versions())
    bad = [(path, number, version) for path, number, version in found if version not in allowed]
    for path, number, version in bad:
        print(f"{path.relative_to(ROOT)}:{number}: names {version}, but the docs may only name "
              f"{' or '.join(allowed)} (the latest stable release and the one before it)")
    if bad:
        print(f"\n{len(bad)} version reference(s) out of range. Update them to {allowed[0]}.")
        return 1
    print(f"{len(found)} version reference(s) in the docs, all within one release of {allowed[0]}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
