#!/usr/bin/env python3
"""Record the released APK playing a Creative Commons Morevna Project episode."""

import hashlib
import re
import shlex
import subprocess
import sys
import time
from contextlib import contextmanager
from pathlib import Path

from record_hebrew_tv_preview import EXPECTED_APK
from smoke_hebrew_tv import ACTIVITY, adb, assert_foreground, captures, focus, key, screen, wait_for


TITLE = "Morevna - Episode 3"
VIDEO = ("https://upload.wikimedia.org/wikipedia/commons/transcoded/a/a7/"
         "Morevna_Episode_3.0.2_%28English%29.webm/Morevna_Episode_3.0.2_%28English%29.webm.480p.vp9.webm")
SUBTITLES = ("https://raw.githubusercontent.com/morevnaproject-org/subtitles-translation/"
             "master/output/morevna-ep3/morevna-ep3-eng.srt")
OUTPUT = Path("smoke-tv")


def tap_label(text):
    root = screen()
    assert_foreground(root)
    node = next((item for item in root.iter("node") if item.get("text") == text or item.get("content-desc") == text), None)
    if node is None:
        raise RuntimeError(f"Could not find {text!r} in the current app screen")
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds", "")))
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))
    time.sleep(.35)


def fill(text, value):
    tap_label(text)
    encoded = shlex.quote(value.replace(" ", "%s"))
    adb("shell", f"input text {encoded}")
    time.sleep(.3)
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
        key("KEYCODE_BACK")


@contextmanager
def recording(name, seconds):
    target = f"/sdcard/{name}.mp4"
    process = subprocess.Popen(
        ["adb", "shell", "screenrecord", "--size", "1920x1080", "--bit-rate",
         "5500000", "--time-limit", str(seconds), target],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    started = time.monotonic()
    try:
        yield
    finally:
        elapsed = min(seconds, time.monotonic() - started)
        (OUTPUT / f"{name}-seconds.txt").write_text(f"{elapsed:.3f}", encoding="ascii")
        log, _ = process.communicate(timeout=seconds + 18)
        if process.returncode:
            raise RuntimeError(f"Android could not finish the capture: {log}")
        adb("pull", target, str(OUTPUT / f"{name}.mp4"))


def start_episode():
    focus("Add episode", "KEYCODE_DPAD_LEFT")
    key("KEYCODE_DPAD_CENTER")
    wait_for("Episode title")
    fill("Episode title", TITLE)
    fill("Video HTTPS URL", VIDEO)
    fill("English SRT, VTT, ASS or SSA URL", SUBTITLES)
    tap_label("Add to queue")
    wait_for(TITLE)
    time.sleep(1)
    tap_label(TITLE)
    wait_for("Captions", 20)
    time.sleep(2)


def open_captions():
    key("KEYCODE_MEDIA_PAUSE")
    key("KEYCODE_DPAD_RIGHT")
    focus("Captions", "KEYCODE_DPAD_RIGHT")
    key("KEYCODE_DPAD_CENTER")
    wait_for("English (original)")


def main():
    apk = Path(sys.argv[1])
    if hashlib.sha256(apk.read_bytes()).hexdigest() != EXPECTED_APK:
        raise RuntimeError("Recording input is not the published v1.0.0 APK")
    OUTPUT.mkdir(exist_ok=True)
    adb("install", "-r", str(apk))
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    wait_for("Play subtitle demo")

    with recording("morevna-setup", 58):
        time.sleep(2)
        start_episode()
        print("Morevna opened from Episode queue", flush=True)
        open_captions()
        captures("morevna-captions-menu")
        focus("Translate to Hebrew", "KEYCODE_DPAD_DOWN")
        key("KEYCODE_DPAD_CENTER")
        time.sleep(3)

    wait_for("Hebrew · on-device", 310)
    print("On-device Hebrew translation is available on the real episode", flush=True)
    with recording("morevna-hebrew", 32):
        time.sleep(2)
        captures("morevna-hebrew-selected")
        key("KEYCODE_BACK")
        # Jump into a dialogue scene at about 01:39 using the visible TV seek track.
        # On the 1080p TV profile the track spans x=64 to x=1856 near y=805.
        adb("shell", "input", "tap", "348", "802")
        time.sleep(.7)
        key("KEYCODE_BACK")
        key("KEYCODE_MEDIA_PLAY")
        time.sleep(12)
        captures("morevna-playback-hebrew")


if __name__ == "__main__":
    try:
        main()
    finally:
        OUTPUT.mkdir(exist_ok=True)
        (OUTPUT / "morevna-crash.log").write_text(adb("logcat", "-b", "crash", "-d"), encoding="utf-8")
        captures("morevna-final")
