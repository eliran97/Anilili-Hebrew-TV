#!/usr/bin/env python3
"""Exercise the public catalog and record the signed TV app playing authorized Morevna footage."""

import re
import subprocess
import sys
import time
from contextlib import contextmanager

from smoke_hebrew_tv import ACTIVITY, EVIDENCE, adb, assert_foreground, captures, focus, has, key, screen, wait_for


def tap(label):
    root = screen()
    assert_foreground(root)
    node = next((node for node in root.iter("node") if node.get("content-desc") == label), None)
    if node is None:
        node = next((node for node in root.iter("node") if node.get("text") == label), None)
    if node is None:
        raise RuntimeError(f"Could not find {label!r} on screen")
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds", "")))
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))
    time.sleep(.4)


@contextmanager
def record(name, limit):
    target = f"/sdcard/{name}.mp4"
    process = subprocess.Popen(["adb", "shell", "screenrecord", "--size", "1920x1080",
                                "--bit-rate", "5500000", "--time-limit", str(limit), target])
    started = time.monotonic()
    try:
        yield
    finally:
        elapsed = min(limit, time.monotonic() - started)
        # Stop screenrecord with SIGINT so Android rewrites the MP4 index before pulling.
        if process.poll() is None:
            subprocess.run(["adb", "shell", "pkill", "-INT", "screenrecord"], check=False, timeout=10)
        process.wait(timeout=limit + 10)
        adb("pull", target, str(EVIDENCE / f"{name}.mp4"))
        (EVIDENCE / f"{name}-seconds.txt").write_text(f"{elapsed:.3f}", encoding="ascii")


def check_catalog():
    wait_for("Trending anime")
    until = time.monotonic() + 45
    while time.monotonic() < until:
        root = screen()
        if has(root, "Retry catalog"):
            raise RuntimeError("AniList was unavailable on the emulator")
        if not has(root, "Loading anime…") and not has(root, "No titles found."):
            break
    else:
        raise RuntimeError("AniList did not populate the trending catalog")
    captures("05-anime-catalog")
    tap("Search")
    wait_for("Search anime")
    tap("Anime title")
    adb("shell", "input", "text", "SPY%sx%sFAMILY")
    wait_for("SPY x FAMILY")
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
        key("KEYCODE_BACK")
    tap("Show results")
    wait_for("Results for “SPY x FAMILY”")
    wait_for("SPY x FAMILY")
    tap("SPY x FAMILY")
    wait_for("Episode 1", 60)
    wait_for("Season 2", 55)
    captures("06-series-and-seasons")
    tap("Season 2")
    wait_for("Season 2 • Selected")
    wait_for("Episode 1")
    tap("Episode 1")
    wait_for("Add authorized video")
    tap("Add authorized video")
    wait_for("AniList ID")
    wait_for("158927")
    captures("07-episode-source-preselected")


def morevna():
    adb("shell", "am", "force-stop", "com.anilili.hebrewtv")
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    wait_for("Watch Morevna")
    with record("morevna-catalog", 70):
        time.sleep(2)
        tap("Watch Morevna")
        wait_for("Play Episode 3")
        captures("08-morevna-episodes")
        focus("Play Episode 3", "KEYCODE_DPAD_DOWN")
        key("KEYCODE_DPAD_CENTER")
        wait_for("Pause", 40)
        key("KEYCODE_MEDIA_PAUSE")
        key("KEYCODE_DPAD_RIGHT")
        focus("Captions", "KEYCODE_DPAD_RIGHT")
        key("KEYCODE_DPAD_CENTER")
        wait_for("Hebrew · library")
        wait_for("English (original)")
        captures("09-morevna-english-and-hebrew")
        time.sleep(3)

    key("KEYCODE_BACK")
    # Seek once toward the first dialogue, then use the same Play control the viewer sees.
    wait_for("Forward 10 seconds")
    with record("morevna-dialogue", 24):
        tap("Forward 10 seconds")
        tap("Play")
        wait_for("Pause")
        key("KEYCODE_BACK")
        time.sleep(11)
        captures("10-morevna-playback")
    print("Verified normal Morevna playback and the automatic Hebrew library track.", flush=True)


if __name__ == "__main__":
    EVIDENCE.mkdir(exist_ok=True)
    adb("install", "-r", sys.argv[1])
    try:
        adb("shell", "am", "force-stop", "com.anilili.hebrewtv")
        adb("shell", "am", "start", "-W", "-n", ACTIVITY)
        check_catalog()
    finally:
        captures("catalog-final")
        # Playback evidence is still collected when the metadata service fails.
        try:
            morevna()
        finally:
            captures("morevna-final")
            (EVIDENCE / "catalog-player.log").write_text(
                adb("logcat", "-d", "-s", "ExoPlayerImpl", "ExoPlayerImplInternal"), encoding="utf-8"
            )
