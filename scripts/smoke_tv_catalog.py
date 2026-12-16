#!/usr/bin/env python3
"""Exercise the public catalog and record the signed TV app playing authorized Morevna footage."""

import re
import subprocess
import sys
import time
from contextlib import contextmanager

from smoke_hebrew_tv import ACTIVITY, EVIDENCE, adb, assert_foreground, captures, focus, key, screen, wait_for


def tap(label):
    root = screen()
    assert_foreground(root)
    node = next(
        (node for node in root.iter("node") if label in (node.get("text"), node.get("content-desc"))),
        None,
    )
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
        adb("shell", "pkill", "-INT", "screenrecord")
        process.wait(timeout=limit + 10)
        adb("pull", target, str(EVIDENCE / f"{name}.mp4"))
        (EVIDENCE / f"{name}-seconds.txt").write_text(f"{elapsed:.3f}", encoding="ascii")


def check_catalog():
    wait_for("Trending anime")
    wait_for("Next page", 45)
    captures("05-anime-catalog")
    focus("Search", "KEYCODE_DPAD_LEFT")
    key("KEYCODE_DPAD_CENTER")
    wait_for("Search anime")
    key("KEYCODE_DPAD_DOWN")
    key("KEYCODE_DPAD_CENTER")
    adb("shell", "input", "text", "SPY%sx%sFAMILY")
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
    # Seek while paused to the first dialogue. A 10 second jump is exposed beside Play.
    wait_for("Forward 10 seconds")
    with record("morevna-dialogue", 24):
        for _ in range(2):
            tap("Forward 10 seconds")
        key("KEYCODE_MEDIA_PLAY")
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
