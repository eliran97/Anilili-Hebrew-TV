#!/usr/bin/env python3
"""Install an APK and exercise the supplied test media using TV remote key events."""

import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.anilili.hebrewtv"
ACTIVITY = PACKAGE + "/com.anilili.hebrewtv.HebrewTvActivity"
EVIDENCE = Path("smoke-tv")


def adb(*args, text=True):
    return subprocess.check_output(["adb", *args], text=text, timeout=40)


def key(code):
    adb("shell", "input", "keyevent", code)
    time.sleep(.20)


def screen():
    adb("shell", "uiautomator", "dump", "/sdcard/anilili-smoke.xml")
    return ET.fromstring(adb("exec-out", "cat", "/sdcard/anilili-smoke.xml"))


def assert_foreground(root):
    packages = {node.get("package") for node in root.iter("node")}
    if PACKAGE not in packages:
        crash = adb("logcat", "-b", "crash", "-d")
        raise RuntimeError(f"App left the foreground: {packages}\n{crash[-16000:]}")


def captures(name):
    EVIDENCE.mkdir(exist_ok=True)
    (EVIDENCE / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", text=False))
    (EVIDENCE / f"{name}.xml").write_text(ET.tostring(screen(), encoding="unicode"), encoding="utf-8")


def label(node):
    return " ".join(
        val for child in node.iter() for val in (child.get("text"), child.get("content-desc")) if val
    )


def has(root, target):
    return any(target in (node.get("text", "") + " " + node.get("content-desc", "")) for node in root.iter())


def wait_for(target, seconds=30):
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        if has(screen(), target):
            return
    raise RuntimeError(f"Timed out waiting for {target!r}")


def focus(target, direction, limit=12):
    for _ in range(limit):
        root = screen()
        assert_foreground(root)
        if any(target in label(node) for node in root.iter() if node.get("focused") == "true"):
            return
        key(direction)
    raise RuntimeError(f"The D-pad did not reach {target!r}")


def main(apk):
    print(adb("install", "-r", apk).strip())
    launcher = adb("shell", "cmd", "package", "resolve-activity", "--brief", "-a",
                   "android.intent.action.MAIN", "-c", "android.intent.category.LEANBACK_LAUNCHER", PACKAGE)
    if "HebrewTvActivity" not in launcher:
        raise RuntimeError("The APK is missing its TV launcher activity")
    adb("shell", "am", "force-stop", PACKAGE)
    adb("logcat", "-c")
    print(adb("shell", "am", "start", "-W", "-n", ACTIVITY).strip())
    wait_for("Episode queue")
    focus("Episode queue", "KEYCODE_DPAD_RIGHT")
    key("KEYCODE_DPAD_CENTER")
    wait_for("Play subtitle demo")
    focus("Play subtitle demo", "KEYCODE_DPAD_RIGHT")
    key("KEYCODE_DPAD_CENTER")
    time.sleep(1.5)
    assert_foreground(screen())
    key("KEYCODE_MEDIA_PAUSE")
    key("KEYCODE_DPAD_RIGHT")
    focus("Captions", "KEYCODE_DPAD_RIGHT")
    key("KEYCODE_DPAD_CENTER")
    wait_for("Hebrew · library")
    wait_for("English (original)")
    captures("01-library-and-original-tracks")

    focus("English (original)", "KEYCODE_DPAD_DOWN")
    key("KEYCODE_DPAD_CENTER")
    focus("Hebrew · library", "KEYCODE_DPAD_DOWN")
    key("KEYCODE_DPAD_CENTER")
    captures("02-hebrew-track-reselected")
    key("KEYCODE_BACK")
    focus("Next episode", "KEYCODE_DPAD_RIGHT")
    key("KEYCODE_DPAD_CENTER")
    time.sleep(1.2)
    key("KEYCODE_MEDIA_PAUSE")
    key("KEYCODE_DPAD_RIGHT")
    focus("Captions", "KEYCODE_DPAD_RIGHT")
    key("KEYCODE_DPAD_CENTER")
    wait_for("Translate to Hebrew")
    focus("Translate to Hebrew", "KEYCODE_DPAD_DOWN")
    key("KEYCODE_DPAD_CENTER")
    wait_for("Cancel translation", 25)
    key("KEYCODE_DPAD_CENTER")
    wait_for("Translate to Hebrew")
    key("KEYCODE_DPAD_CENTER")
    wait_for("Hebrew · on-device", 400)
    captures("03-on-device-translation")
    key("KEYCODE_BACK")
    focus("Previous episode", "KEYCODE_DPAD_LEFT")
    key("KEYCODE_DPAD_CENTER")
    time.sleep(1.2)
    key("KEYCODE_MEDIA_PAUSE")
    key("KEYCODE_DPAD_RIGHT")
    focus("Next episode", "KEYCODE_DPAD_RIGHT")
    key("KEYCODE_DPAD_CENTER")
    time.sleep(1.2)
    key("KEYCODE_MEDIA_PAUSE")
    key("KEYCODE_DPAD_RIGHT")
    focus("Captions", "KEYCODE_DPAD_RIGHT")
    key("KEYCODE_DPAD_CENTER")
    focus("Translate to Hebrew", "KEYCODE_DPAD_DOWN")
    start = time.monotonic()
    key("KEYCODE_DPAD_CENTER")
    wait_for("Hebrew · on-device", 15)
    print(f"Cached translation visible after {time.monotonic() - start:.1f}s")
    captures("04-cache-after-episode-switch")

    log = adb("logcat", "-d", "-t", "1500")
    if re.search(r"FATAL EXCEPTION[\s\S]{0,160}Process: " + re.escape(PACKAGE), log):
        raise RuntimeError("Anilili Hebrew TV crashed during the smoke test")
    print("Verified TV launcher, D-pad navigation, original and Hebrew tracks, cancellation, episode switching and cache reuse.")


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    finally:
        EVIDENCE.mkdir(exist_ok=True)
        (EVIDENCE / "crashes.txt").write_text(adb("logcat", "-b", "crash", "-d"), encoding="utf-8")
        (EVIDENCE / "activity-exits.txt").write_text(adb("shell", "dumpsys", "activity", "exit-info", PACKAGE), encoding="utf-8")
        (EVIDENCE / "logcat.txt").write_text(adb("logcat", "-d", "-t", "1800"), encoding="utf-8")
        captures("final")
