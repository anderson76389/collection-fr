#!/usr/bin/env python3
"""Permanently remove only the explicitly retired extension's APK/JAR assets.

Runs after publishing the retained catalogue. Never delete releases, tags, branches,
or other extensions' assets. Fail closed if live or retained rollback assets are missing.
"""
import re
from maintain_github_history import api, paginated, read_index, live_assets, ROLLBACK_INDEX

RETIRED_ASSET = re.compile(
    r"(?i)^(?:MAKOFF-|tachiyomi-)(?:(?:all|fr)\.)?manhuarm-v\d+(?:\.\d+)+\.(?:apk|jar)$"
)


def main():
    current = read_index()
    baseline = read_index(ROLLBACK_INDEX)
    releases = paginated("/releases")
    live_assets(current, releases)
    live_assets(baseline, releases)
    protected = {url for ext in current + baseline for url in (
        ext["resources"]["apkUrl"], ext["resources"]["jarUrl"]
    )}
    candidates = [
        asset for release in releases for asset in release["assets"]
        if RETIRED_ASSET.fullmatch(asset["name"])
    ]
    assert not any(asset["browser_download_url"] in protected for asset in candidates)
    for asset in candidates:
        api(f"/releases/assets/{asset['id']}", method="DELETE")
        print("REMOVED_RETIRED_ASSET", asset["name"], asset["id"], flush=True)
    refreshed = paginated("/releases")
    live_assets(read_index(), refreshed)
    live_assets(baseline, refreshed)
    assert not any(RETIRED_ASSET.fullmatch(a["name"]) for r in refreshed for a in r["assets"])
    print(f"OK: removed {len(candidates)} retired APK/JAR assets; retained catalogue and rollback assets verified.")


if __name__ == "__main__":
    main()
