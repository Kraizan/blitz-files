"""The screen clock: fetches the recording the APK made, times it, and deletes it."""
import os
import subprocess

import frames

REMOTE = "/data/local/tmp/blitz-compare-rec.mp4"  # as in Recording.java; not shared storage
SETTLE_NS = 500_000_000  # the row must have held still this long before it was looked up


def delete(adb, local):
    """Both copies, whatever happened."""
    try:
        if os.path.exists(local):
            os.remove(local)
    finally:
        # A recording still running (hung or interrupted run) would write the file again.
        adb("shell", "p=$(pidof screenrecord) && kill -2 $p; sleep 0.2;"
                     f" rm -f {REMOTE}")


def time_sample(adb, work, sample):
    """Turns what the APK reported into a time, in place. The recording is gone afterwards."""
    local = os.path.join(work, "recording.mp4")
    try:
        if sample["ok"] != "1":
            return
        rect = tuple(int(v) for v in sample.pop("rect").split(","))
        screen = tuple(int(v) for v in sample.pop("screen").split("x"))
        adb("pull", REMOTE, local)
        result = frames.measure(local, rect, screen, int(sample.pop("t0_ns")),
                                int(sample.pop("looked_ns")), SETTLE_NS)
        sample.update(ms=f"{result['ms']:.1f}", gap_ms=f"{1000 / float(sample.pop('hz')):.1f}",
                      video_frames=result["frames"], hit=f"{result['hit']:.2f}",
                      miss=f"{result['miss']:.2f}", region=f"{rect[2]}x{rect[3]}")
    except frames.Unusable as problem:
        sample.update(ok="0", reason=str(problem))
    except (subprocess.SubprocessError, OSError):
        sample.update(ok="0", reason="could not fetch or read the recording")
    finally:
        delete(adb, local)
