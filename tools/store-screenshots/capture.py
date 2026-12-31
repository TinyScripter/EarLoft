#!/usr/bin/env python3
"""Captures the Play Store screenshots of the phone or the watch app in every listed language.

Usage: capture.py <phone|wear> <outdir> [fastlane-locale ...]
Run prepare.sh first (phone display size, status bar) and see README.md for the required emulator state.

Phone (1080x1920, demo-mode status bar):  1_music_home, 2_playback, 3_podcast_library, 4_audiobook
Watch (454x454):                          1_watch_home, 2_book_player, 3_chapters, 4_phone_playback, 5_phone_albums, 6_tile
Files land in <outdir>/<fastlane-locale>/<kind>/<name>.png as RGB PNG (Play rejects alpha).
The screens show the made-up demo library (tools/demo-library), never real artists, shows or books.
"""
import io
import os
import re
import sys
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ui  # noqa: E402
from PIL import Image  # noqa: E402

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
PHONE = os.environ.get("PHONE_SERIAL", "emulator-5554")
WATCH = os.environ.get("WATCH_SERIAL", "emulator-5556")
PKG = "de.kleinabersmart.earloft.debug"
# From the demo library (tools/demo-library/catalog.py): the paused track and the book with progress.
TRACK = "Gapless (Finally)"
BOOK = "Ashes of the Ninth Moon"
# The book the watch plays itself (loaded onto the watch, paused in the chapter "The watch learns to wait").
WATCH_BOOK = "How to build the EarLoft app"
TILE = f"{PKG}/de.kleinabersmart.earloft.wear.tile.PlaybackTileService"
WATCH_APK = os.environ.get("WATCH_APK", f"{REPO}/wear/build/outputs/apk/debug/wear-debug.apk")

# (fastlane locale, locale tag for the app, values-qualifier; None = default English)
LANGS = [
    ("en-US", "en-US", None),
    ("de-DE", "de-DE", "de"),
    ("fr-FR", "fr-FR", "fr"),
    ("es-ES", "es-ES", "es"),
    ("it-IT", "it-IT", "it"),
    ("pt-BR", "pt-BR", "pt"),
    ("pt-PT", "pt-PT", "pt-rPT"),
    ("nl-NL", "nl-NL", "nl"),
    ("pl-PL", "pl-PL", "pl"),
    ("sv-SE", "sv-SE", "sv"),
    ("da-DK", "da-DK", "da"),
    ("no-NO", "nb", "nb"),
    ("fi-FI", "fi-FI", "fi"),
    ("cs-CZ", "cs-CZ", "cs"),
]


def strings(module, qualifier):
    folder = "values" if qualifier is None else f"values-{qualifier}"
    root = ET.parse(f"{REPO}/{module}/src/main/res/{folder}/strings.xml").getroot()
    out = {}
    for el in root.findall("string"):
        out[el.get("name")] = "".join(el.itertext()).replace("\\'", "'").replace('\\"', '"').replace("\\n", "\n")
    return out


def lookup(module, qualifier, key):
    s = strings(module, qualifier)
    if key in s:
        return s[key]
    return strings(module, None)[key]  # untranslated names fall back to English


def log(msg):
    print(msg, flush=True)


def save(serial, path):
    raw = ui.adb(serial, "exec-out", "screencap", "-p", binary=True)
    img = Image.open(io.BytesIO(raw)).convert("RGB")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, "PNG")
    return img.size


def set_locale(serial, tag):
    ui.adb(serial, "shell", "cmd", "locale", "set-app-locales", PKG, "--locales", tag)


def has_text(nodes, text, contains=False):
    return bool(ui.find(nodes, text, contains))


# ----------------------------------------------------------------------------------------------- phone

def phone(out, only):
    for fl, tag, q in LANGS:
        if only and fl not in only:
            continue
        d = f"{out}/{fl}/phone"
        set_locale(PHONE, tag)
        time.sleep(4)

        ui.tap(PHONE, 180, 1750)  # Home (also closes the player or any sub page)
        time.sleep(1.5)
        ui.tap(PHONE, 209, 380)   # Music
        time.sleep(2.5)
        log(f"{fl} music_home {save(PHONE, f'{d}/1_music_home.png')}")

        ui.tap(PHONE, 480, 1560)  # mini player -> full player (opened from Home so the Home tab stays selected)
        time.sleep(3)
        if not [n for n in ui.find(ui.dump(PHONE), TRACK) if n["bounds"][1] > 700]:
            log(f"WARN {fl}: full player not open")
        log(f"{fl} playback {save(PHONE, f'{d}/2_playback.png')}")
        ui.tap(PHONE, 180, 1750)  # Home closes the player
        time.sleep(1.5)

        ui.tap(PHONE, 540, 1750)  # Library
        time.sleep(1.5)
        ui.tap(PHONE, 540, 380)   # Podcasts
        time.sleep(1.5)
        ui.tap(PHONE, 135, 538)   # first tab: New
        time.sleep(3)
        log(f"{fl} podcast_library {save(PHONE, f'{d}/3_podcast_library.png')}")
        ui.tap(PHONE, 209, 380)   # back to Music so every later Home starts the same way
        time.sleep(1)

        ui.tap(PHONE, 180, 1750)  # Home
        time.sleep(1.5)
        ui.tap(PHONE, 871, 380)   # Books
        time.sleep(2.5)
        if not ui.tap_text(PHONE, BOOK):  # the cover in "Continue listening" opens the book page
            log(f"WARN {fl}: {BOOK} not on the books home")
        time.sleep(3.5)
        if len(ui.find(ui.dump(PHONE), BOOK)) == 0:
            log(f"WARN {fl}: book page not open")
        # A short, slow scroll: the mini player slides away and progress and Resume come into view below the cover.
        ui.adb(PHONE, "shell", "input", "swipe", "540", "1400", "540", "1130", "1000")
        time.sleep(2.5)
        log(f"{fl} audiobook {save(PHONE, f'{d}/4_audiobook.png')}")
        ui.tap(PHONE, 180, 1750)  # Home closes the book page
        time.sleep(1.5)
        ui.tap(PHONE, 209, 380)   # Music
        time.sleep(1)

    ui.tap(PHONE, 180, 1750)


# ------------------------------------------------------------------------------------------------ wear

def wear_swipe(dy):
    """Scrolls the list by about dy pixels (positive = content moves up)."""
    start = 330 if dy > 0 else 150
    ui.adb(WATCH, "shell", "input", "swipe", "227", str(start), "227", str(start - dy), "900")


def wear_find(text, tries=4):
    for _ in range(tries):
        hit = ui.find(ui.dump(WATCH), text)
        if hit:
            return hit
        time.sleep(1.5)
    return []


def wear_back(times=1):
    for _ in range(times):
        ui.adb(WATCH, "shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(1.5)


def wear_section_entry(header, entry):
    """Scrolls the start list until the [header] row sits near the top, then returns the first [entry] node below it."""
    for _ in range(12):
        hit = ui.find(ui.dump(WATCH), header)
        if hit:
            cy = ui.center(hit[0])[1]
            if 60 <= cy <= 125:
                break
            wear_swipe(max(-150, min(150, cy - 90)))
        else:
            wear_swipe(150)
        time.sleep(1.2)
    nodes = ui.dump(WATCH)
    hdr = ui.find(nodes, header)
    hy = ui.center(hdr[0])[1] if hdr else 0
    below = [n for n in ui.find(nodes, entry) if ui.center(n)[1] > hy]
    return below[0] if below else None


def wear_tile(path):
    """Saves the playback tile. The system only draws it anew after a reinstall, e.g. in another language."""
    ui.adb(WATCH, "install", "-r", WATCH_APK)
    time.sleep(4)
    # Adding a tile that is already there just answers with its position.
    added = ui.adb(WATCH, "shell", "am", "broadcast", "-a", "com.google.android.wearable.app.DEBUG_SURFACE",
                   "--es", "operation", "add-tile", "--ecn", "component", TILE)
    index = re.search(r"Index=\[(\d+)\]", added)
    if not index:
        log("WARN tile could not be added")
        return None
    ui.adb(WATCH, "shell", "am", "broadcast", "-a", "com.google.android.wearable.app.DEBUG_SYSUI",
           "--es", "operation", "show-tile", "--ei", "index", index.group(1))
    time.sleep(5)
    if not has_text(ui.dump(WATCH), WATCH_BOOK[:16], contains=True):
        log(f"WARN tile: '{WATCH_BOOK}' is not on it")
    size = save(WATCH, path)
    ui.adb(WATCH, "shell", "input", "keyevent", "KEYCODE_HOME")
    return size


def wear(out, only):
    keys = ("start_section_watch", "start_section_phone", "start_current_playback", "player_chapters", "player_pause",
            "list_music", "list_albums")
    for fl, tag, q in LANGS:
        if only and fl not in only:
            continue
        d = f"{out}/{fl}/wear"
        s = {k: lookup("wear", q, k) for k in keys}
        set_locale(WATCH, tag)
        ui.adb(WATCH, "shell", "am", "force-stop", PKG)
        time.sleep(1)
        ui.adb(WATCH, "shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1")
        time.sleep(8)

        if not wear_find(s["start_section_watch"], tries=5):
            log(f"WARN {fl}: watch home header not found")
        if not wear_find(WATCH_BOOK, tries=3):
            log(f"WARN {fl}: the watch's own playback is not '{WATCH_BOOK}'")
        time.sleep(1)
        log(f"{fl} watch_home {save(WATCH, f'{d}/1_watch_home.png')}")

        # The watch's own player with the book; it must stay paused, a tap on Pause would start the countdown otherwise.
        if ui.tap_text(WATCH, s["start_current_playback"]):
            time.sleep(4)
            if has_text(ui.dump(WATCH), s["player_pause"]):
                log(f"WARN {fl}: the book is playing, pause it before capturing")
            log(f"{fl} book_player {save(WATCH, f'{d}/2_book_player.png')}")
            if ui.tap_text(WATCH, s["player_chapters"]):
                time.sleep(3.5)
                log(f"{fl} chapters {save(WATCH, f'{d}/3_chapters.png')}")
                wear_back()
            else:
                log(f"WARN {fl}: chapters button not found")
            wear_back()
        else:
            log(f"WARN {fl}: watch 'now playing' entry not found")

        entry = wear_section_entry(s["start_section_phone"], s["start_current_playback"])
        if entry:
            ui.tap(WATCH, *ui.center(entry))
            time.sleep(4)
            if not has_text(ui.dump(WATCH), TRACK):
                log(f"WARN {fl}: phone player not open")
            log(f"{fl} phone_playback {save(WATCH, f'{d}/4_phone_playback.png')}")
            wear_back()
        else:
            log(f"WARN {fl}: phone 'now playing' entry not found")

        entry = wear_section_entry(s["start_section_phone"], s["list_music"])
        if entry:
            ui.tap(WATCH, *ui.center(entry))
            time.sleep(2.5)
            if ui.tap_text(WATCH, s["list_albums"]):
                time.sleep(6)  # the thumbnails come from the phone
                log(f"{fl} phone_albums {save(WATCH, f'{d}/5_phone_albums.png')}")
                wear_back()
            else:
                log(f"WARN {fl}: albums entry not found")
            wear_back()
        else:
            log(f"WARN {fl}: phone music entry not found")

        log(f"{fl} tile {wear_tile(f'{d}/6_tile.png')}")


if __name__ == "__main__":
    kind, outdir, only = sys.argv[1], sys.argv[2], set(sys.argv[3:])
    (phone if kind == "phone" else wear)(outdir, only)
    log("DONE " + kind)
