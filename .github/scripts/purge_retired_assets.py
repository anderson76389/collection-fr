#!/usr/bin/env python3
"""Permanently remove only explicitly retired extensions' APK/JAR assets.

Runs after publishing the retained catalogue. Never delete releases, tags, branches,
or other extensions' assets. Fail closed if live or retained rollback assets are missing.
"""
import re
from maintain_github_history import (
    api, paginated, read_index, live_assets, retained_extensions, select_upgrade_indexes,
)

RETIRED_ASSET = re.compile(
    r"(?i)^(?:MAKOFF-|tachiyomi-)(?:(?:all|fr|en|es)\.)?"
    r"(?:manhuarm|banana-?scan|epsilon-?scan|soft-?epsilon-?scan|"
    r"crunchyscan(?:unoriginal)?|harmony-?scans?|japscan|sushiscan(?:fr)?|phenixscans|scan-?reader|banchan-?scan|solaris-?scans?|cosplay-?tele|say-?manhwa)"
    r"-v\d+(?:\.\d+)+\.(?:apk|jar)$"
)


def main():
    releases = paginated("/releases")
    previous, current_index, _, _ = select_upgrade_indexes(releases)
    current = retained_extensions(current_index)
    baseline = retained_extensions(previous, allow_retired=True)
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
    candidate_ids = {asset["id"] for asset in candidates}
    retained_ids = {asset["id"] for release in releases for asset in release["assets"]
                    if asset["id"] not in candidate_ids}
    assert len(candidate_ids) == len(candidates), "Duplicate asset IDs"
    for asset in candidates:
        api(f"/releases/assets/{asset['id']}", method="DELETE")
        print("REMOVED_RETIRED_ASSET", asset["name"], asset["id"], flush=True)
    refreshed = paginated("/releases")
    remaining_ids = {asset["id"] for release in refreshed for asset in release["assets"]}
    assert retained_ids <= remaining_ids, "A retained historical asset disappeared"
    live_assets(read_index(), refreshed)
    live_assets(baseline, refreshed)
    assert not any(RETIRED_ASSET.fullmatch(a["name"]) for r in refreshed for a in r["assets"])
    print(f"OK: removed {len(candidates)} retired APK/JAR assets; retained catalogue and rollback assets verified.")


if __name__ == "__main__":
    main()
