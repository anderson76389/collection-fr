"""One free chapter, on a fresh CI emulator only. Never export the book."""
import io
import re
import shlex
import time
import zipfile
from PIL import Image, ImageChops, ImageStat


def verify(adb, ui, tap, cards, texts, catalogue_state, result):
    def shell(*args):
        return adb("shell", *args, check=False)

    def download_buttons(tree):
        return [n for n in tree.iter("node") if n.get("content-desc") == "Download"
                and int(re.findall(r"\d+", n.get("bounds"))[0]) > 750
                and 340 < int(re.findall(r"\d+", n.get("bounds"))[1]) < 1710] if tree is not None else []

    def frame():
        pic = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True)))
        return pic.crop((110, 340, 970, 1550)).convert("L").resize((96, 128))

    state = catalogue_state("popular")
    if not cards(state):
        return "missing_catalogue"
    item = cards(state)[0]
    print("SERIES", texts(item), flush=True)
    tap(item)
    time.sleep(10)
    for step in range(5):
        detail = ui("title-" + str(step))
        buttons = download_buttons(detail)
        if buttons:
            break
        shell("input", "swipe", "540", "1500", "540", "670", "450")
        time.sleep(2)
    if not buttons:
        return "download_button_missing"
    button = buttons[0]
    a, b, c, d = map(int, re.findall(r"\d+", button.get("bounds")))
    y = (b + d) // 2
    print("DOWNLOAD_BUTTON", button.get("bounds"), flush=True)
    adb("logcat", "-c")
    tap(button)
    root = "/data/user/0/app.mihon/files/downloads"
    for attempt in range(30):
        time.sleep(4)
        listing = shell("find", root, "-type", "f").splitlines()
        files = [p for p in listing if p.endswith(".cbz")]
        if files:
            break
        if attempt in (0, 4, 12, 29):
            status = ui("progress-" + str(attempt))
            print("PROGRESS", len(listing), listing[-1:], flush=True)
            allow = next((n for n in status.iter("node") if n.get("text") == "Allow"), None) if status is not None else None
            if allow is not None:
                tap(allow)
    if not files:
        return "missing_cbz"
    time.sleep(3)
    print("CBZ", files, flush=True)
    payload = adb("exec-out", "cat " + shlex.quote(files[0]), binary=True, timeout=90)
    with zipfile.ZipFile(io.BytesIO(payload)) as archive:
        assert archive.testzip() is None
        pages = [p for p in archive.namelist() if p.lower().endswith((".jpg", ".jpeg", ".png", ".webp", ".avif", ".gif"))]
        assert len(pages) >= 2
        for p in pages:
            with Image.open(io.BytesIO(archive.read(p))) as image:
                image.load()
                assert min(image.size) > 40
    result["checks"].update(cbz_bytes=len(payload), decoded_images=len(pages))
    print("DECODED", len(pages), len(payload), flush=True)
    ui("saved")
    shell("cmd", "connectivity", "airplane-mode", "enable")
    shell("svc", "wifi", "disable")
    shell("svc", "data", "disable")
    time.sleep(6)
    network = shell("dumpsys", "connectivity")
    default = [l.strip() for l in network.splitlines() if "Active default network" in l]
    print("NETWORK", default, flush=True)
    assert any("none" in l.lower() or "null" in l.lower() for l in default), "Network still available"
    shell("input", "tap", "350", str(y))
    time.sleep(9)
    state = ui("offline")
    for step in range(3):
        prompt = next((n for n in state.iter("node") if n.get("text") in ("Got it", "OK")), None) if state is not None else None
        if prompt is None:
            break
        tap(prompt)
        time.sleep(3)
        state = ui("offline-start" + str(step))
    def counter(tree):
        return [v for v in texts(tree) if re.fullmatch(r"\d+\s*/\s*\d+", v)]
    before = counter(state)
    first = frame()
    for i, gesture in enumerate([
        ("tap", "135", "960"), ("tap", "135", "960"), ("tap", "945", "960"), ("tap", "945", "960"),
        ("swipe", "910", "960", "140", "960", "360"),
        ("swipe", "140", "960", "910", "960", "360"),
        ("swipe", "540", "1550", "540", "400", "480"),
    ]):
        shell("input", *gesture)
        time.sleep(3)
        after = ui("offline-scroll" + str(i))
        second = frame()
        change = ImageStat.Stat(ImageChops.difference(first, second)).mean[0]
        print("OFFLINE", before, counter(after), change, flush=True)
        if before and counter(after) and before != counter(after) and change > 9 and min(
            ImageStat.Stat(pic).stddev[0] for pic in (first, second)
        ) > 12 and not {"Retry", "No pages found"}.intersection(texts(after)):
            result["checks"]["offline_page_turn"] = True
            return "page_list_available_requires_visual_review"
    return "offline_unconfirmed"
