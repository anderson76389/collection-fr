"""Exercise published source APKs in a disposable Android emulator, without accounts.

Reader screenshots require manual review; workflow success is not source success.
Only our verified signing certificate is trusted in this fresh test installation.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sqlite3
import time
import urllib.request
import xml.etree.ElementTree as ET

OUT = Path("android-audit")
OUT.mkdir(exist_ok=True)
PACKAGE = "app.mihon"
ACTIVITY = PACKAGE + "/eu.kanade.tachiyomi.ui.main.MainActivity"
INDEX_REF = os.environ.get("SOURCE_AUDIT_INDEX_REF", "repo")
assert INDEX_REF == "repo" or re.fullmatch(r"[a-f0-9]{40}", INDEX_REF), "Invalid pinned index ref"
INDEX_URL = f"https://raw.githubusercontent.com/anderson76389/collection-fr/{INDEX_REF}/index.json"
PUBLISHED_ONLY = os.environ.get("SOURCE_AUDIT_PUBLISHED_ONLY") == "1"
LOCAL_DEBUG = os.environ.get("SOURCE_AUDIT_LOCAL_DEBUG") == "1"
CAPTURE_IMAGES = True
APP_VERSION = "0.21.3"
APP_URL = f"https://github.com/mihonapp/mihon/releases/download/v{APP_VERSION}/mihon-x86_64-v{APP_VERSION}.apk"
SIGNING_KEY = "2ec986fe48cf05af20c75337668597fc505b2b2c872070bf74667406d58c043a"


def adb(*args, binary=False, check=True, timeout=45):
    return subprocess.run(["adb", *args], check=check, capture_output=True,
                          text=not binary, encoding=None if binary else "utf-8",
                          errors=None if binary else "replace", timeout=timeout).stdout


def download(url, path):
    with urllib.request.urlopen(url, timeout=60) as response:
        path.write_bytes(response.read())


def ui(label, screenshot=False):
    try:
        adb("shell", "rm", "-f", "/sdcard/audit.xml")
        adb("shell", "uiautomator", "dump", "/sdcard/audit.xml", timeout=20)
        xml = adb("shell", "cat", "/sdcard/audit.xml")
        root = ET.fromstring(xml)
    except Exception as exc:
        print("UI_ERROR", label, str(exc), flush=True)
        return None
    (OUT / (label + ".xml")).write_text(xml)
    texts = [{"text": n.get("text"), "description": n.get("content-desc"),
              "bounds": n.get("bounds"), "class": n.get("class")}
             for n in root.iter("node") if n.get("text") or n.get("content-desc")]
    print("UI_STATE " + json.dumps({"label": label, "nodes": texts}), flush=True)
    if screenshot and CAPTURE_IMAGES:
        raw = adb("exec-out", "screencap", "-p", binary=True)
        (OUT / (label + ".png")).write_bytes(raw)
    return root


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def source_screen():
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-n", ACTIVITY, "-a", "eu.kanade.tachiyomi.SHOW_CATALOGUES")
    time.sleep(4)
    # The update notification must never mask the catalogue being audited.
    for attempt in range(6):
        state = ui("navigation-" + str(attempt))
        if state is None:
            time.sleep(2)
            continue
        nodes = list(state.iter("node"))
        # This is a disposable test emulator, not the user's device.
        # Recover from the launcher ANR that previously masked every source.
        launcher_anr = any("Pixel Launcher isn't responding" in (n.get("text") or "") for n in nodes)
        if launcher_anr:
            close = next((n for n in nodes if n.get("text") == "Close app"), None)
            if close is not None:
                tap(close)
            adb("shell", "am", "start", "-n", ACTIVITY, "-a", "eu.kanade.tachiyomi.SHOW_CATALOGUES")
            time.sleep(4)
            continue
        dismiss = next((n for n in nodes if n.get("text") == "Not now"), None)
        if dismiss is not None:
            tap(dismiss)
            time.sleep(2)
            continue
        browse = next((n for n in nodes if n.get("text") == "Browse"), None)
        if browse is not None and not any(n.get("text") == "Sources" for n in nodes):
            tap(browse)
            time.sleep(2)
            continue
        if any(n.get("text") == "Sources" for n in nodes):
            return True
        adb("shell", "am", "start", "-n", ACTIVITY, "-a", "eu.kanade.tachiyomi.SHOW_CATALOGUES")
        time.sleep(3)
    return False


def main():
    assert adb("shell", "getprop", "ro.kernel.qemu").strip() == "1", "Emulator required"
    adb("root", check=False)
    adb("wait-for-device")
    assert adb("shell", "id", "-u").strip() == "0", "Rooted test emulator required"
    adb("shell", "input", "keyevent", "82")
    adb("shell", "wm", "size", "1080x1920")
    adb("shell", "wm", "density", "420")
    adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed", check=False)
    download(APP_URL, OUT / "mihon.apk")
    print("INSTALL_APP", adb("install", "-r", str(OUT / "mihon.apk"), timeout=120), flush=True)
    download(INDEX_URL, OUT / "index.json")
    index = json.loads((OUT / "index.json").read_text())
    assert index["signingKey"] == SIGNING_KEY
    candidates = {slug: "src/fr/" + slug for slug in ("rimuscans", "scanmanga", "solarisscans")}
    all_extensions = index["extensionList"]["extensions"]
    selected = {slug for slug in os.environ.get("SOURCE_AUDIT_ONLY", "").split(",") if slug}
    trusted_key = SIGNING_KEY
    if LOCAL_DEBUG:
        assert not PUBLISHED_ONLY and selected == {"scanmanga"}, "Debug candidate mode is Scan-Manga-only"
        debug_key = Path.home() / ".android/debug.keystore"
        assert debug_key.is_file(), "Local Android debug keystore required"
        certificate = subprocess.check_output([
            "keytool", "-exportcert", "-keystore", str(debug_key),
            "-storepass", "android", "-alias", "androiddebugkey",
        ])
        trusted_key = hashlib.sha256(certificate).hexdigest()
    if PUBLISHED_ONLY:
        assert len(all_extensions) == 29, "Unexpected published catalogue count"
        assert selected, "Published audit requires an explicit batch"
        extensions = [e for e in all_extensions if e["packageName"].split(".")[-1] in selected]
        assert len(extensions) == len(selected), "Missing or duplicate selected package"
    else:
        extensions = [e for e in all_extensions if e["packageName"].split(".")[-1] in candidates
                      and (not LOCAL_DEBUG or e["packageName"].split(".")[-1] in selected)]
        for ext in extensions:
            module = Path(candidates[ext["packageName"].split(".")[-1]])
            info = json.loads((module / "build/keiyoushi-source-info.json").read_text())
            ext["versionCode"] = str(info["versionCode"])
            ext["versionName"] = str(info["versionName"])
            ext["resources"]["apkUrl"] = next((module / "build/outputs/apk/release").glob("*.apk")).resolve().as_uri()
    sdk = Path(os.environ["ANDROID_HOME"])
    signer = sorted((sdk / "build-tools").glob("*/apksigner"))[-1]
    for ext in extensions:
        path = OUT / (ext["packageName"] + ".apk")
        download(ext["resources"]["apkUrl"], path)
        signatures = subprocess.check_output([str(signer), "verify", "--print-certs", str(path)], text=True)
        assert trusted_key in signatures.lower(), ext["packageName"]
        print("INSTALL_EXTENSION", ext["name"], ext["versionName"],
              adb("install", "-r", str(path), timeout=90).strip(), flush=True)
        path.unlink()
    (OUT / "mihon.apk").unlink()

    # Initialize app migrations before setting test preferences.
    adb("shell", "am", "start", "-n", ACTIVITY)
    time.sleep(8)
    adb("shell", "am", "force-stop", PACKAGE)
    directory = "/data/data/" + PACKAGE + "/shared_prefs"
    pref = directory + "/" + PACKAGE + "_preferences.xml"
    raw = adb("shell", "cat", pref, check=False)
    root = ET.fromstring(raw) if raw.strip().startswith("<?xml") else ET.Element("map")
    def preference(tag, name, value=None, items=None):
        for old in list(root):
            if old.get("name") == name:
                root.remove(old)
        node = ET.SubElement(root, tag, name=name)
        if value is not None:
            node.set("value", value)
        for item in items or []:
            ET.SubElement(node, "string").text = item
    preference("boolean", "__APP_STATE_onboarding_complete", "true")
    preference("boolean", "__APP_STATE_donation_campaign_shown", "true")
    preference("boolean", "verbose_logging", "true")
    # Avoid the system full-screen tutorial masking every reader in this test emulator.
    preference("boolean", "fullscreen", "false")
    preference("boolean", "pref_show_page_number_key", "true")
    preference("set", "source_languages", items=["fr", "all"])
    preference("set", "__APP_STATE_trusted_extensions", items=[
        e["packageName"] + ":" + e["versionCode"] + ":" + trusted_key for e in extensions])
    test_preferences = OUT / "test-preferences.xml"
    ET.ElementTree(root).write(test_preferences, encoding="utf-8", xml_declaration=True)
    adb("push", str(test_preferences), "/data/local/tmp/audit-prefs.xml")
    uid = adb("shell", "stat", "-c", "%u", "/data/data/" + PACKAGE).strip()
    adb("shell", "mkdir", "-p", directory)
    adb("shell", "cp", "/data/local/tmp/audit-prefs.xml", pref)
    adb("shell", "chown", uid + ":" + uid, pref)
    adb("shell", "chmod", "660", pref)
    adb("shell", "restorecon", pref)
    adb("logcat", "-c")
    source_screen()
    ui("initial-sources", screenshot=True)
    results = []
    priority = {"rimuscans": 0, "scanmanga": 1}
    extensions.sort(key=lambda e: priority.get(e["packageName"].split(".")[-1], 10))
    if selected:
        extensions = [e for e in extensions if e["packageName"].split(".")[-1] in selected]
    expected_slugs = {e["packageName"].split(".")[-1] for e in extensions}
    def checkpoint():
        (OUT / "result.json").write_text(json.dumps({
            "app": "Mihon " + APP_VERSION, "android": 35,
            "index_ref": INDEX_REF, "published_only": PUBLISHED_ONLY,
            "expected_sources": sorted(expected_slugs),
            "chapter_reading_validated": False, "sources": results,
            "note": "Reader screenshots require manual review; this is a sampled audit.",
        }, indent=2))
    global CAPTURE_IMAGES
    for ext in extensions[:int(os.environ.get("SOURCE_AUDIT_LIMIT", str(len(extensions))))]:
        slug = ext["packageName"].split(".")[-1]
        CAPTURE_IMAGES = ext.get("contentWarning") == "CONTENT_WARNING_SAFE"
        result = {"source": slug, "version": ext["versionName"], "stages": {},
                  "checks": {}, "seconds_to_catalogue_result": {}, "status": "audit_started"}
        results.append(result)
        checkpoint()
        try:
            (OUT / (slug + "-start-log.txt")).write_text(adb("logcat", "-d", "-v", "threadtime", timeout=30))
            names = {s["name"] for s in ext["sources"] if s["language"] in ("fr", "all")}
            if not source_screen():
                result["status"] = "test_environment_navigation_failed"
                continue
            found = None
            for step in range(8):
                state = ui(slug + "-sources-" + str(step))
                if state is None:
                    break
                found = next((n for n in state.iter("node") if n.get("text") in names), None)
                if found is not None:
                    break
                adb("shell", "input", "swipe", "540", "1550", "540", "550", "500")
                time.sleep(1)
            if found is None:
                result["status"] = "source_not_visible"
                continue
            def texts(tree):
                return [n.get("text") for n in tree.iter("node") if n.get("text")] if tree is not None else []
            def cards(tree):
                return [n for n in tree.iter("node") if n.get("clickable") == "true"
                        and n.get("long-clickable") == "true"
                        and int(re.findall(r"\d+", n.get("bounds"))[1]) > 350
                        and any(c.get("text") for c in n.iter("node"))] if tree is not None else []
            def find(tree, text=None, description=None):
                return next((n for n in tree.iter("node") if
                            (text is not None and n.get("text") == text) or
                            (description is not None and n.get("content-desc") == description)), None) if tree is not None else None
            def catalogue_state(stage, timeout=46):
                started = time.monotonic()
                deadline = started + timeout
                state = None
                attempt = 0
                while time.monotonic() < deadline:
                    time.sleep(3)
                    state = ui(slug + "-" + stage + "-poll-" + str(attempt))
                    attempt += 1
                    if cards(state) or find(state, text="Retry") is not None or find(state, text="No results found") is not None:
                        break
                final_state = ui(slug + "-" + stage, screenshot=True)
                if final_state is not None:
                    state = final_state
                result["seconds_to_catalogue_result"][stage] = round(time.monotonic() - started, 2)
                messages = texts(state)
                error = next((msg for msg in messages if re.search(
                    r"HTTP [45]\d\d|Cloudflare|Unable to resolve host|No results found|Failed to load|No pages found",
                    msg, re.I)), None)
                if cards(state):
                    result["checks"][stage] = "cards_found"
                elif error:
                    result["checks"][stage] = "explicit_error_or_empty"
                    result.setdefault("stage_errors", {})[stage] = error
                else:
                    result["checks"][stage] = "empty_or_timeout"
                result["stages"][stage] = texts(state)
                return state

            tap(found)
            state = catalogue_state("popular")
            popular_titles = [t for card in cards(state) for t in texts(card)]
            query = next((word for title in popular_titles for word in re.findall(r"[A-Za-z0-9]{3,24}", title)
                          if word.lower() not in ("the", "les", "des", "chapter", "chapitre")), "One")
            if not cards(state):
                web = find(state, text="Open in WebView")
                if web is not None:
                    tap(web)
                    time.sleep(25)
                    ui(slug + "-webview", screenshot=True)
                    adb("shell", "input", "keyevent", "4")
                    time.sleep(2)
                    state = ui(slug + "-returned")
                    retry = find(state, text="Retry")
                    if retry is not None:
                        tap(retry)
                        state = catalogue_state("retry")
            latest = find(state, text="Latest")
            if latest is not None:
                tap(latest)
                state = catalogue_state("latest")
            else:
                result["checks"]["latest"] = "not_available_in_ui"
            search = find(state, description="Search")
            if search is not None:
                tap(search)
                adb("shell", "input", "text", query)
                result["search_query"] = query
                adb("shell", "input", "keyevent", "66")
                state = catalogue_state("search")
            else:
                result["checks"]["search"] = "not_available_in_ui"
            candidates = cards(state)
            if not candidates or slug == "scanmanga":
                # Search failures must not hide a working popular catalogue.
                reset = find(state, description="Reset")
                if reset is not None:
                    tap(reset)
                    time.sleep(2)
                state = ui(slug + "-search-closed")
                popular = find(state, text="Popular")
                if popular is not None:
                    tap(popular)
                    state = catalogue_state("popular-fallback")
                    candidates = cards(state)
            if not candidates:
                result["status"] = "no_manga_card_available"
                continue
            def chapter_target(tree):
                if tree is None:
                    return None
                for label in ("Start", "Resume", "Start reading", "Resume reading"):
                    node = find(tree, text=label)
                    if node is None:
                        node = find(tree, description=label)
                    if node is not None:
                        return node
                if LOCAL_DEBUG:
                    # Tap the chapter title itself instead of an Unread marker's
                    # ancestor, whose bounds may cover a larger Compose container.
                    for node in tree.iter("node"):
                        label = node.get("text", "")
                        if not re.match(r"^(?:Chapitre|Ch\.|Chapter)\s*[\d#]", label, re.I):
                            continue
                        bounds = re.findall(r"\d+", node.get("bounds", ""))
                        if len(bounds) != 4:
                            continue
                        x1, y1, x2, y2 = map(int, bounds)
                        if x2 > x1 and y2 > y1:
                            return node
                parents = {child: parent for parent in tree.iter() for child in parent}
                for node in tree.iter("node"):
                    text = node.get("text", "")
                    is_label = re.match(
                        r"^(?:Chapitre|Ch\.|Chapter|Cap[ií]tulo|Tome|Vol(?:ume)?\.?|[EÉ]pisode|Episode)\s*[\d#]",
                        text, re.I,
                    )
                    is_marker = node.get("content-desc") in ("Unread", "Read")
                    if not is_label and not is_marker:
                        continue
                    target = parents.get(node) if is_marker else node
                    while target is not None:
                        if target.get("clickable") == "true" and target.get("long-clickable") == "true":
                            return target
                        target = parents.get(target)
                    if is_label:
                        return node
                return None

            # A series with no chapters does not prove that the entire source is broken.
            attempted_titles = set()
            start = None
            for sample in range(3):
                available = [card for card in candidates if tuple(texts(card)) not in attempted_titles]
                if not available:
                    break
                preferred = available[0]
                attempted_titles.add(tuple(texts(preferred)))
                result["sample_title"] = texts(preferred)
                tap(preferred)
                time.sleep(18)
                state = ui(slug + "-details-" + str(sample), screenshot=True)
                result["stages"]["details"] = texts(state)
                result["checks"]["details"] = "opened" if state is not None else "not_verified"
                result["checks"]["cover_quality"] = "requires_visual_review"
                for scroll in range(5):
                    start = chapter_target(state)
                    if start is not None:
                        break
                    if any(re.fullmatch(r"0 chapters?", item, re.I) for item in texts(state)):
                        break
                    adb("shell", "input", "swipe", "540", "1500", "540", "500", "500")
                    time.sleep(2)
                    state = ui(slug + "-chapters-" + str(sample) + "-" + str(scroll))
                if start is not None:
                    break
                adb("shell", "input", "keyevent", "4")
                time.sleep(3)
                state = ui(slug + "-sample-return-" + str(sample))
                candidates = cards(state)
            result["sampled_series_count"] = len(attempted_titles)
            if start is None:
                result["status"] = "no_visible_chapter"
                continue
            result["sample_chapter"] = start.get("text") or start.get("content-desc") or "chapter row"
            (OUT / (slug + "-before-reader.txt")).write_text(adb("logcat", "-d", "-v", "threadtime", timeout=30))
            adb("logcat", "-c")
            if LOCAL_DEBUG:
                print("CANDIDATE_CHAPTER_TARGET", json.dumps({
                    "text": start.get("text"), "description": start.get("content-desc"),
                    "bounds": start.get("bounds"),
                }), flush=True)
            tap(start)
            if LOCAL_DEBUG:
                # Record immediate navigation and errors before the reader can close.
                for delay in (2, 8, 15, 30):
                    time.sleep(delay)
                    activity = adb("shell", "dumpsys", "activity", "activities", check=False)
                    resumed_now = [line.strip() for line in activity.splitlines()
                                   if "mResumedActivity" in line or "topResumedActivity" in line]
                    print("CANDIDATE_ACTIVITY", json.dumps(resumed_now[-3:]), flush=True)
                    ui(slug + "-reader-after-" + str(delay), screenshot=True)
                    logs_now = adb("logcat", "-d", "-v", "threadtime", timeout=30)
                    (OUT / (slug + "-reader-after-" + str(delay) + ".txt")).write_text(logs_now)
                    for line in logs_now.splitlines():
                        if ("CollectionFrScanManga" in line
                                or ("ReaderActivity" in line and ("Exception" in line or "Error" in line or "START" in line))
                                or ("AndroidRuntime" in line and "FATAL EXCEPTION" in line)):
                            print("CANDIDATE_EARLY_LOG", line, flush=True)
            else:
                time.sleep(55)
            state = ui(slug + "-reader-initial")
            prompt = find(state, text="Got it")
            if prompt is not None:
                tap(prompt)
                time.sleep(4)
            state = ui(slug + "-reader", screenshot=True)
            result["stages"]["reader"] = texts(state)
            def page_counts(tree):
                counts = []
                for item in texts(tree):
                    match = re.fullmatch(r"\s*(\d+)\s*/\s*(\d+)\s*", item)
                    if match:
                        current, total = map(int, match.groups())
                        if 0 < current <= total:
                            counts.append([current, total])
                return counts
            result["page_counters"] = page_counts(state)
            reader_activity = adb("shell", "dumpsys", "activity", "activities", check=False)
            resumed = [line for line in reader_activity.splitlines() if "mResumedActivity" in line or "topResumedActivity" in line]
            result["reader_activity"] = resumed[-3:]
            reader_logs = adb("logcat", "-d", "-v", "threadtime", timeout=30)
            (OUT / (slug + "-reader-log.txt")).write_text(reader_logs)
            if LOCAL_DEBUG:
                for line in reader_logs.splitlines():
                    if "CollectionFrScanManga" in line or "ReaderActivity" in line and ("Exception" in line or "Error" in line):
                        print("CANDIDATE_READER_LOG", line, flush=True)
            reader_error = any("ReaderActivity" in line and ("Exception" in line or "Error" in line)
                               for line in reader_logs.splitlines())
            reader_ui_error = any(text in ("Retry", "No pages found") for text in texts(state))
            active_reader = any("ReaderActivity" in line for line in resumed)
            if not active_reader or reader_error or reader_ui_error:
                result["status"] = "reader_not_open_or_closed_after_error"
            elif not result["page_counters"]:
                result["status"] = "reader_open_no_page_counter"
            else:
                result["status"] = "page_list_available_requires_visual_review"
            result["checks"]["reader"] = result["status"]
            result["checks"]["page_images"] = "not_visually_verified"
            if active_reader and not reader_error and not reader_ui_error:
                adb("shell", "input", "swipe", "540", "1500", "540", "450", "500")
                time.sleep(5)
                after = ui(slug + "-reader-scrolled", screenshot=True)
                result["page_counters_after_scroll"] = page_counts(after)
                result["checks"]["page_position_changed"] = bool(
                    result["page_counters"] and result["page_counters_after_scroll"]
                    and result["page_counters"] != result["page_counters_after_scroll"]
                )
        except Exception as exc:
            result["status"] = "audit_infrastructure_error"
            result["audit_error"] = type(exc).__name__ + ": " + str(exc)[:300]
        finally:
            checkpoint()
            print("SOURCE_RESULT", json.dumps({
                "source": slug, "status": result["status"],
                "checks": result["checks"], "page_counters": result.get("page_counters", []),
            }), flush=True)

    checkpoint()
    logs = adb("logcat", "-d", "-v", "threadtime", timeout=30)
    (OUT / "logcat.txt").write_text(logs)
    for line in logs.splitlines():
        if any(word in line for word in ("Exception", "Error", "HTTP FAILED", "<-- 4", "<-- 5", "Failed to load", "Lib version")):
            print("RUNTIME_LOG", line, flush=True)
    adb("shell", "am", "force-stop", PACKAGE)
    adb("pull", "/data/data/" + PACKAGE + "/databases", str(OUT / "databases"), check=False)
    database_urls = {}
    for db in (OUT / "databases").glob("*"):
        if db.name.endswith(("-wal", "-shm", "-journal")):
            continue
        try:
            connection = sqlite3.connect(db)
            connection.row_factory = sqlite3.Row
            for row in connection.execute("SELECT name FROM sqlite_master WHERE type='table'"):
                table = row[0]
                if not re.fullmatch(r"[a-zA-Z_]+", table):
                    continue
                columns = [c[1] for c in connection.execute("PRAGMA table_info(" + table + ")")]
                if "url" in columns:
                    wanted = [c for c in ("id", "manga_id", "source", "title", "name", "url") if c in columns]
                    database_urls[db.name + ":" + table] = [dict(r) for r in connection.execute("SELECT " + ",".join(wanted) + " FROM " + table)]
            connection.close()
        except Exception as exc:
            print("DATABASE_AUDIT_ERROR", db.name, str(exc), flush=True)
    (OUT / "database-urls.json").write_text(json.dumps(database_urls, indent=2))
    print("AUDIT_RESULT", json.dumps(results), flush=True)
    if {r["source"] for r in results} != expected_slugs or any(r.get("status") != "page_list_available_requires_visual_review" for r in results):
        raise SystemExit("Runtime audit incomplete: inspect result.json; APK installation is not reader success.")


if __name__ == "__main__":
    main()
