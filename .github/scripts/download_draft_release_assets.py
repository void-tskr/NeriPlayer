#!/usr/bin/env python3
"""Download assets from a release (including draft) by tag using GITHUB_TOKEN."""
from __future__ import annotations

import argparse
import json
import os
import urllib.request
from pathlib import Path


def request(url: str, token: str, accept: str = "application/vnd.github+json") -> urllib.request.Request:
    return urllib.request.Request(
        url,
        headers={
            "Authorization": f"Bearer {token}",
            "Accept": accept,
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "prologue-release-verification",
        },
    )


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    repo = os.environ.get("GITHUB_REPOSITORY")
    if not token or not repo:
        raise SystemExit("GH_TOKEN/GITHUB_TOKEN and GITHUB_REPOSITORY are required")
    args.out.mkdir(parents=True, exist_ok=True)
    release = None
    page = 1
    while release is None:
        url = f"https://api.github.com/repos/{repo}/releases?per_page=100&page={page}"
        with urllib.request.urlopen(request(url, token), timeout=60) as response:
            items = json.load(response)
        if not items:
            break
        for item in items:
            if item.get("tag_name") == args.tag:
                release = item
                break
        page += 1
    if release is None:
        raise SystemExit(f"release not found: {args.tag}")
    for asset in release.get("assets", []):
        name = asset["name"]
        url = f"https://api.github.com/repos/{repo}/releases/assets/{asset['id']}"
        target = args.out / name
        with urllib.request.urlopen(request(url, token, "application/octet-stream"), timeout=180) as response, target.open("wb") as handle:
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                handle.write(chunk)
        print(f"downloaded {name} ({target.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
