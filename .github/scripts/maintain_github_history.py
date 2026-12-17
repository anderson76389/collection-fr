#!/usr/bin/env python3
"""Fail-closed release / Actions housekeeping.

Keep the four newest published releases and protect the live Mihon index and
a compatible recent rollback. Older release download URLs are intentionally
removed. Git commits, tags, branches and signing keys are never rewritten.
"""
import base64
import datetime as dt
import json
import os
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import quote, urlparse, unquote
from urllib.request import Request, urlopen

REPO = os.environ["GITHUB_REPOSITORY"]
TOKEN = os.environ["GH_TOKEN"]
DRY_RUN = os.environ.get("MAINTENANCE_DRY_RUN", "true").lower() not in ("0", "no", "false")
PRUNE_ACTIONS = os.environ.get("MAINTENANCE_PRUNE_ACTIONS", "false").lower() in ("1", "yes", "true")
KEEP_RELEASES = 4
SCAN_MANGA = "eu.kanade.tachiyomi.extension.fr.scanmanga"
RETIRED = {"eu.kanade.tachiyomi.extension.all.manhuarm", "eu.kanade.tachiyomi.extension.fr.manhuarm", "eu.kanade.tachiyomi.extension.fr.scanreader", "eu.kanade.tachiyomi.extension.fr.banchanscan"}
RUN_ID = int(os.environ.get("GITHUB_RUN_ID") or 0)
BASE = f"https://api.github.com/repos/{REPO}"
UTC = dt.timezone.utc
NOW = dt.datetime.now(UTC)
REPORT = {"dry_run": DRY_RUN, "repo": REPO, "checked_at": NOW.isoformat(),
          "eligible_releases": [], "deleted_releases": [], "eligible_action_runs": [],
          "deleted_action_runs": [], "protected_release_tags": [],
          "skipped": [], "warnings": []}


def api(path: str, method="GET", payload=None):
    url = path if path.startswith("https://") else BASE + path
    data = json.dumps(payload).encode() if payload is not None else None
    req = Request(url, data=data, method=method, headers={
        "Authorization": f"Bearer {TOKEN}",
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "collection-fr-maintenance",
        "Content-Type": "application/json",
    })
    try:
        with urlopen(req, timeout=35) as response:
            raw = response.read()
            return json.loads(raw) if raw else {}
    except HTTPError as exc:
        message = exc.read().decode("utf-8", "replace")[:500]
        raise RuntimeError(f"{method} {url} failed HTTP {exc.code}: {message}") from exc


def paginated(path: str, limit=1000):
    found = []
    for page in range(1, 1 + (limit + 99) // 100):
        sep = "&" if "?" in path else "?"
        data = api(f"{path}{sep}per_page=100&page={page}")
        elements = data if isinstance(data, list) else data.get("workflow_runs", [])
        found.extend(elements)
        if len(elements) < 100:
            break
    else:
        raise AssertionError(f"Refusing to prune: pagination limit reached for {path}")
    return found


def read_index_document(ref="repo"):
    response = api(f"/contents/index.json?ref={quote(ref, safe='')}")
    content = base64.b64decode(response["content"]).decode("utf-8")
    index = json.loads(content)
    assert len(index.get("signingKey", "")) == 64, "Unexpected signing key"
    return index


def retained_extensions(index, allow_retired=False):
    extensions = index["extensionList"]["extensions"]
    if allow_retired:
        extensions = [ext for ext in extensions if ext["packageName"] not in RETIRED]
    expected = 26 if allow_retired and not any(e["packageName"] == SCAN_MANGA for e in extensions) else 27
    assert len(extensions) == expected, "Unexpected Mihon extension count; abort maintenance"
    assert all(ext["packageName"] not in RETIRED for ext in extensions)
    assert len({ext["packageName"] for ext in extensions}) == expected
    return extensions


def read_index(ref="repo"):
    return retained_extensions(read_index_document(ref))


def live_assets(extensions, releases):
    tags = set()
    by_tag = {release["tag_name"]: release for release in releases}
    for ext in extensions:
        for field in ("apkUrl", "jarUrl"):
            url = ext["resources"][field]
            parsed = urlparse(url)
            assert parsed.netloc == "github.com", f"External asset URL in index: {url}"
            prefix = f"/{REPO}/releases/download/"
            assert parsed.path.startswith(prefix), f"Unexpected release URL: {url}"
            tag_and_name = parsed.path[len(prefix):].split("/", 1)
            assert len(tag_and_name) == 2, f"Bad asset path: {url}"
            tag, filename = tag_and_name
            release = by_tag.get(tag)
            assert release is not None, f"Indexed release {tag} does not exist"
            names = {asset["name"] for asset in release["assets"] if asset.get("state") == "uploaded" and asset.get("size", 0) > 0}
            assert unquote(filename) in names, f"Indexed asset missing: {url}"
            tags.add(tag)
    return tags


def published_releases(releases):
    return sorted(
        (r for r in releases if r.get("published_at") and not r.get("draft")),
        key=lambda r: (r["published_at"], r["id"]),
        reverse=True,
    )


def compatible_upgrade(previous, current):
    if previous["signingKey"] != current["signingKey"]:
        return False
    old = {e["packageName"]: e for e in retained_extensions(previous, allow_retired=True)}
    new = {e["packageName"]: e for e in retained_extensions(current)}
    if old.keys() - new.keys() or new.keys() - old.keys() - {SCAN_MANGA}:
        return False
    return all(
        {str(x["id"]) for x in old[pkg]["sources"]} ==
        {str(x["id"]) for x in new[pkg]["sources"]}
        and int(old[pkg]["versionCode"]) <= int(new[pkg]["versionCode"])
        for pkg in old
    )


def select_upgrade_indexes(releases):
    """Choose a real previous published index, never a hard-coded deleted tag."""
    current_ref = api("/branches/repo")["commit"]["sha"]
    current = read_index_document(current_ref)
    current_tags = live_assets(retained_extensions(current), releases)
    assert len(current_tags) == 1, "The live index must refer to one release"
    current_tag = next(iter(current_tags))
    ordered = published_releases(releases)
    keep = {r["tag_name"] for r in ordered[:KEEP_RELEASES]}
    assert current_tag in keep, "Live release outside retention window; refusing maintenance"
    commits = api(f"/commits?sha={quote(current_ref, safe='')}&path=index.json&per_page=100")
    for commit in commits:
        if commit["sha"] == current_ref:
            continue
        previous = read_index_document(commit["sha"])
        try:
            previous_tags = live_assets(retained_extensions(previous, allow_retired=True), releases)
            if len(previous_tags) != 1 or previous_tags == current_tags or not previous_tags <= keep:
                continue
            if compatible_upgrade(previous, current):
                return previous, current, next(iter(previous_tags)), current_tag
        except AssertionError:
            continue
    raise AssertionError("No compatible rollback among the four newest releases; refusing deletion")


def maintain_releases():
    releases = paginated("/releases")
    ordered = published_releases(releases)
    assert ordered, "No published releases"
    # Never prune a partially published release or a stale live index.
    current = live_assets(read_index(), releases)
    assert current == {ordered[0]["tag_name"]}, "Latest release is not the live index; refusing deletion"
    if len(ordered) < 2:
        REPORT["protected_release_tags"] = sorted(current)
        return
    _, _, rollback_tag, current_tag = select_upgrade_indexes(releases)
    keep = {r["tag_name"] for r in ordered[:KEEP_RELEASES]}
    assert {rollback_tag, current_tag} <= keep
    REPORT["protected_release_tags"] = sorted(keep)
    for release in ordered[KEEP_RELEASES:]:
        tag = release["tag_name"]
        # Re-read before each deletion. If publication changed the index, abort
        # rather than making assumptions about a new tag or download URL.
        if live_assets(read_index(), releases) != {current_tag}:
            raise AssertionError("Live index changed during maintenance; stopping")
        assert tag not in keep
        REPORT["eligible_releases"].append(tag)
        if not DRY_RUN:
            api(f"/releases/{release['id']}", method="DELETE")
            REPORT["deleted_releases"].append(tag)


def maintain_actions():
    runs = sorted(paginated("/actions/runs"), key=lambda r: (r["created_at"], r["id"]), reverse=True)
    # Keep the four latest runs and latest result of each kind per workflow.
    newest = {}
    counts = {}
    keep = set()
    for run in runs:
        workflow = run.get("workflow_id")
        counts[workflow] = counts.get(workflow, 0) + 1
        if counts[workflow] <= 4:
            keep.add(run["id"])
        newest.setdefault((workflow, run.get("conclusion")), run["id"])
    keep.update(newest.values())
    threshold = NOW - dt.timedelta(days=7)
    protected_sha_prefixes = REPORT["protected_release_tags"]
    for run in runs:
        if len(REPORT["eligible_action_runs"]) >= 500:
            break
        created = dt.datetime.fromisoformat(run["created_at"].replace("Z", "+00:00"))
        if (created >= threshold or run.get("status") != "completed"
                or run["id"] == RUN_ID or run["id"] in keep
                or any(run.get("head_sha", "").startswith(tag) for tag in protected_sha_prefixes)):
            continue
        REPORT["eligible_action_runs"].append(run["id"])
        if DRY_RUN or not PRUNE_ACTIONS:
            continue
        try:
            api(f"/actions/runs/{run['id']}", method="DELETE")
        except RuntimeError as exc:
            REPORT["warnings"].append(str(exc))
            continue
        REPORT["deleted_action_runs"].append(run["id"])


def main():
    try:
        # A build may be uploading a release or replacing the index.
        # Let the post-publication workflow run handle maintenance instead.
        if any(run.get("status") != "completed" for run in
               api("/actions/workflows/build-and-publish.yml/runs?per_page=20")["workflow_runs"]):
            REPORT["warnings"].append("Publication active; no deletion")
            return
        maintain_releases()
        maintain_actions()
    finally:
        Path("maintenance-report.json").write_text(
            json.dumps(REPORT, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
        )
    print(json.dumps({key: value if not isinstance(value, list) else len(value)
                      for key, value in REPORT.items()}, indent=2))
    if REPORT["warnings"]:
        print("WARNINGS", "\n".join(REPORT["warnings"]))


if __name__ == "__main__":
    main()
