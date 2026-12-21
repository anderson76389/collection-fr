"""PR-only reader check. Inspect pixels locally and never upload page images."""
import io
import re
import time
from PIL import Image, ImageChops, ImageStat


def frame(adb):
    image = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True)))
    width, height = image.size
    return image.crop((width // 8, height // 6, 7 * width // 8, 5 * height // 6)).convert("L").resize((96, 128))


def rows(tree):
    return [node for node in tree.iter("node")
            if re.match(r"^(?:Ch\.|Chapitre)\s*\d", node.get("text", ""), re.I)
            and 220 < int(re.findall(r"\d+", node.get("bounds"))[1]) < 1710] if tree is not None else []


def check_reader(adb, ui, tap, cards, texts, catalogue_state, result):
    state = catalogue_state("popular")
    def reference(tree):
        return next((c for c in cards(tree) if any("Swordmaster" in t and "Youngest" in t for t in texts(c))), None)

    card = reference(state)
    if card is None and state is not None:
        search = next((node for node in state.iter("node") if node.get("content-desc") == "Search"), None)
        if search is not None:
            tap(search)
            adb("shell", "input", "text", "Swordmaster")
            adb("shell", "input", "keyevent", "66")
            state = catalogue_state("search")
            card = reference(state)
    if card is None:
        return "reference_series_missing"
    tap(card)
    time.sleep(10)
    detail = ui("series")
    for step in range(3):
        if len(rows(detail)) >= 3:
            break
        adb("shell", "input", "swipe", "540", "1550", "540", "620", "500")
        time.sleep(2)
        detail = ui("series-" + str(step))
    labels = list(dict.fromkeys(n.get("text") for n in rows(detail)))[:3]
    print("CHAPTER_SELECTION", labels, flush=True)
    if len(labels) != 3:
        return "missing_chapters"
    passed = []
    for index, label in enumerate(labels):
        target = next((n for n in rows(detail) if n.get("text") == label), None)
        if target is None:
            return "lost_chapter_list"
        adb("logcat", "-c")
        tap(target)
        time.sleep(8)
        counters = []
        for attempt in range(15):
            state = ui(f"reader-{index}-{attempt}")
            if any("Scan-Manga · " in t for t in texts(state)):
                print("INTERACTIVE_VERIFICATION", label, flush=True)
                # No interaction with the website. Only dismiss the native dialog if still pending.
                if attempt >= 5:
                    cancel = next((n for n in state.iter("node") if n.get("text", "").lower() == "annuler"
                                   and n.get("resource-id") == "android:id/button2"), None)
                    if cancel is not None:
                        tap(cancel)
                        time.sleep(3)
                        state = ui(f"cancel-{index}")
                        break
                time.sleep(4)
                continue
            prompt = next((n for n in state.iter("node") if n.get("text") == "Got it"), None) if state is not None else None
            if prompt is not None:
                tap(prompt)
                time.sleep(2)
                continue
            counters = [t for t in texts(state) if re.fullmatch(r"\d+\s*/\s*\d+", t)]
            if counters or rows(state):
                break
            time.sleep(4)
        logs = adb("logcat", "-d", "-v", "brief", timeout=30)
        errors = [line[:220] for line in logs.splitlines() if ("ReaderActivity" in line and "Scan-Manga" in line)
                  or ("chromium" in line and ("CORS" in line or "Uncaught" in line))]
        print("CHAPTER", label, counters, errors[:4], flush=True)
        if counters and not {"Retry", "No pages found"}.intersection(texts(state)):
            time.sleep(3)
            first = frame(adb)
            for x in ("950", "130"):
                adb("shell", "input", "tap", x, "960")
                time.sleep(4)
                after = ui(f"next-{index}-{x}")
                updated = [t for t in texts(after) if re.fullmatch(r"\d+\s*/\s*\d+", t)]
                if not updated or updated == counters:
                    continue
                second = frame(adb)
                contrast = [round(ImageStat.Stat(img).stddev[0], 1) for img in (first, second)]
                change = round(ImageStat.Stat(ImageChops.difference(first, second)).mean[0], 1)
                print("PAGE_TURN", label, counters, updated, contrast, change, flush=True)
                if min(contrast) > 12 and change > 9 and not {"Retry", "No pages found"}.intersection(texts(after)):
                    passed.append(label)
                break
        if not rows(state) and any("ReaderActivity" in line for line in adb("shell", "dumpsys", "activity", "activities").splitlines() if "mResumedActivity" in line or "topResumedActivity" in line):
            adb("shell", "input", "keyevent", "4")
            time.sleep(3)
        detail = ui(f"return-{index}")
    result["checks"]["chapters_with_page_turn"] = passed
    return "page_list_available_requires_visual_review" if len(passed) == 3 else "reader_check_failed"
