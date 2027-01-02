# SPDX-License-Identifier: GPL-3.0-or-later
"""Run the dedicated probe, exposing only a bounded verdict to Actions."""
import os
from pathlib import Path
import re
import subprocess
import sys

TEST = "org.schabi.newpipe.player.resolver.YouTubeSabrLiveTest"


def adb(*args, timeout=60):
    return subprocess.run(
        ["adb", *args], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        timeout=timeout, text=True, errors="replace", check=False,
    )


def install(folder):
    apks = list(Path("app/build/outputs/apk", folder).glob("*.apk"))
    if len(apks) != 1:
        sys.exit("PROBE_APK_MISSING")
    result = adb("install", "-r", "-t", str(apks[0]))
    if result.returncode or "Success" not in result.stdout:
        sys.exit("PROBE_INSTALL_FAILED")


def verdict(mode, output, exit_code):
    # Accept a single bounded instrumentation line. A timed playback pass alone
    # (including the old report format) cannot demonstrate stream confirmation.
    prefix = "INSTRUMENTATION_STATUS: sabrProbe="
    lines = [line for line in output.splitlines() if line.startswith(prefix)]
    if len(lines) != 1:
        return "PROBE_MISSING_VERDICT"
    state = r"(UNSEEN|PENDING|CONFIRMED|REQUIRED|INVALID)"
    match = re.fullmatch(
        r"(offline|live) ([A-Z0-9_]{1,64}) positionMs=([0-9]{1,9}) targetMs=([0-9]{1,9}) "
        rf"audio={state} video={state}",
        lines[0][len(prefix):].rstrip(),
    )
    if not match or match[1] != mode:
        return "PROBE_MISSING_VERDICT"
    _, status, pos, target, audio, video = match.groups()
    if target not in (("90000", "121000") if mode == "live" else ("4000",)):
        return "PROBE_INVALID_TARGET"
    if status == "PASS":
        if "REQUIRED" in (audio, video):
            status = "ATTESTATION_REQUIRED"
        elif audio != "CONFIRMED" or video != "CONFIRMED":
            status = "PROTECTION_UNCONFIRMED"
        elif (exit_code or int(pos) < int(target)
              or not re.search(r"^INSTRUMENTATION_CODE: -1\s*$", output, re.MULTILINE)
              or not re.search(r"^OK \(1 test\)\s*$", output, re.MULTILINE)):
            return "PROBE_INCOMPLETE"
    return f"{mode} {status} positionMs={pos} targetMs={target} audio={audio} video={video}"


def main():
    mode = os.environ.get("PROBE_MODE")
    video = os.environ.get("PROBE_VIDEO_ID", "")
    if mode == "live":
        if (os.environ.get("GITHUB_EVENT_NAME") != "workflow_dispatch"
                or os.environ.get("GITHUB_REPOSITORY") != "MrDuRadis/NewPipe"
                or os.environ.get("GITHUB_REF") != "refs/heads/experiment/sabr-android"
                or not re.fullmatch(r"[A-Za-z0-9_-]{11}", video)):
            sys.exit("INVALID_LIVE_REQUEST")
    elif mode != "offline" or video:
        sys.exit("INVALID_OFFLINE_REQUEST")
    install("debug")
    install("androidTest/debug")
    runners = re.findall(
        r"^instrumentation:(org\.schabi\.newpipe\.debug[.\w]*\.test/androidx\.test\.runner\.AndroidJUnitRunner) ",
        adb("shell", "pm", "list", "instrumentation").stdout, re.MULTILINE,
    )
    if len(runners) != 1:
        sys.exit("PROBE_RUNNER_MISSING")
    args = ["shell", "am", "instrument", "-w", "-r", "-e", "class", TEST,
            "-e", "sabrProbeMode", mode]
    if mode == "live":
        args += ["-e", "sabrVideoId", video]
    try:
        # Never echo the raw runner output, logcat or a server response.
        result = adb(*args, runners[0], timeout=240)
    except subprocess.TimeoutExpired:
        sys.exit("PROBE_TIMEOUT")
    summary = verdict(mode, result.stdout, result.returncode)
    print(summary)
    if not summary.startswith(mode + " PASS "):
        sys.exit(1)


if __name__ == "__main__":
    main()
