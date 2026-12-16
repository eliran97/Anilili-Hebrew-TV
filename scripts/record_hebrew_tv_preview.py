#!/usr/bin/env python3
"""Capture the published Android TV app using only the bundled demonstration clip."""

import hashlib
import signal
import subprocess
import sys
import time
from pathlib import Path

from smoke_hebrew_tv import ACTIVITY, adb, captures, focus, key, wait_for


EXPECTED_APK = "dc57e148121a1abc850bb68d674c7f61a770015a6eea54fced500bc0fe026204"
REMOTE_RECORDING = "/sdcard/anilili-tv-preview.mp4"
OUTPUT = Path("smoke-tv/Anilili-Hebrew-TV-Demo.mp4")


def record():
    return subprocess.Popen(
        ["adb", "shell", f"echo $$; exec screenrecord --size 1920x1080 "
         f"--bit-rate 4500000 --time-limit 100 {REMOTE_RECORDING}"],
        stdout=subprocess.PIPE,
        text=True,
    )


def main():
    apk = Path(sys.argv[1])
    if hashlib.sha256(apk.read_bytes()).hexdigest() != EXPECTED_APK:
        raise RuntimeError("The recording input differs from the published APK")
    print(adb("install", "-r", str(apk)).strip(), flush=True)
    print(adb("shell", "am", "start", "-W", "-n", ACTIVITY).strip(), flush=True)
    wait_for("Play subtitle demo")

    OUTPUT.parent.mkdir(exist_ok=True)
    recorder = record()
    pid = recorder.stdout.readline().strip()
    if not pid.isdigit():
        raise RuntimeError(f"Android screen recording failed to start: {pid}")
    try:
        time.sleep(2)
        focus("Play subtitle demo", "KEYCODE_DPAD_RIGHT")
        key("KEYCODE_DPAD_CENTER")
        time.sleep(1.5)
        key("KEYCODE_MEDIA_PAUSE")
        key("KEYCODE_DPAD_RIGHT")
        focus("Captions", "KEYCODE_DPAD_RIGHT")
        key("KEYCODE_DPAD_CENTER")
        wait_for("Hebrew · library")
        wait_for("English (original)")
        time.sleep(1)

        focus("English (original)", "KEYCODE_DPAD_DOWN")
        key("KEYCODE_DPAD_CENTER")
        time.sleep(2)
        focus("Hebrew · library", "KEYCODE_DPAD_DOWN")
        key("KEYCODE_DPAD_CENTER")
        captures("hebrew-captions-menu")
        time.sleep(1)

        key("KEYCODE_BACK")
        key("KEYCODE_BACK")
        key("KEYCODE_MEDIA_PLAY")
        time.sleep(7)
        captures("hebrew-full-screen")
    finally:
        if recorder.poll() is None:
            adb("shell", "kill", f"-{signal.SIGINT.value}", pid)
            recorder.wait(timeout=20)
        adb("pull", REMOTE_RECORDING, str(OUTPUT))

    if OUTPUT.stat().st_size < 100_000:
        raise RuntimeError("The screen recording is incomplete")
    print(f"Recorded published APK to {OUTPUT} ({OUTPUT.stat().st_size} bytes)", flush=True)


if __name__ == "__main__":
    main()
