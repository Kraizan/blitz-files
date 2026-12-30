"""When did a row reach the screen? Reads one screen recording, only inside that row's rectangle.

The rule, the same for every app: the reference is the row's look in the last frame. A frame
matches if its mean grey difference from the reference, over the rectangle, is at most
MATCH_FRACTION of the reference's own contrast (mean difference from its median grey), and never
less than NOISE_FLOOR. The row is on screen from the first frame after the last one that does not
match. A fade therefore counts when it is nearly complete, in every app alike.

Frame times come from the metadata screenrecord writes into the file: one elapsedRealtime
timestamp per frame. The frame rate is not assumed to be constant.
"""
import json
import struct
import subprocess

MAGIC = b"#VV1NSC0PET1ME2#"  # screenrecord's metadata, version 2
SCALE = 4                    # the rectangle is averaged down by this before comparing
MATCH_FRACTION = 0.15
NOISE_FLOOR = 1.5            # grey levels of 255: what the video encoder alone can differ by
MIN_CONTRAST = 2 * NOISE_FLOOR


class Unusable(Exception):
    """The recording cannot give a time. The message never holds anything from the screen."""


def frame_times(data):
    """elapsedRealtime nanoseconds of each frame, from the bytes of the recording."""
    at = data.find(MAGIC)
    if at < 0:
        raise Unusable("the recording has no frame times (screenrecord metadata)")
    at += len(MAGIC)
    version, _, count = struct.unpack_from("<IqI", data, at)
    if version != 2:
        raise Unusable(f"unknown frame time format {version}")
    at += struct.calcsize("<IqI")
    return list(struct.unpack_from(f"<{count}Q", data, at))


def _run(command):
    done = subprocess.run(command, capture_output=True, timeout=120)
    if done.returncode != 0:  # ffmpeg's messages name the file, so they are not passed on
        raise Unusable(f"{command[0]} could not read the recording")
    return done.stdout


def video_size(path):
    out = json.loads(_run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                           "stream=width,height", "-of", "json", path]))
    return out["streams"][0]["width"], out["streams"][0]["height"]


def region_frames(path, rect):
    """Every frame's rectangle as grey bytes. Nothing outside the rectangle leaves ffmpeg."""
    x, y, w, h = rect
    small_w, small_h = max(1, w // SCALE), max(1, h // SCALE)
    raw = _run(["ffmpeg", "-v", "error", "-nostdin", "-i", path, "-map", "0:v:0",
                "-vf", f"format=gray,crop={w}:{h}:{x}:{y},scale={small_w}:{small_h}:flags=area",
                "-fps_mode", "passthrough", "-pix_fmt", "gray", "-f", "rawvideo", "-"])
    size = small_w * small_h
    return [raw[i:i + size] for i in range(0, len(raw), size)]


def difference(a, b):
    return sum(map(abs, map(int.__sub__, a, b))) / len(a)


def contrast(frame):
    median = sorted(frame)[len(frame) // 2]
    return sum(abs(p - median) for p in frame) / len(frame)


def shown_at(frames, times, t0, looked, settle_ns):
    """The index of the frame the row is shown from, with how far that frame and the one before
    it are from the reference (as a part of its contrast)."""
    if len(frames) != len(times):
        raise Unusable(f"{len(frames)} frames but {len(times)} frame times")
    if not frames or times[0] >= t0:
        raise Unusable("the recording started after the input")
    reference = frames[-1]
    strength = contrast(reference)
    if strength < MIN_CONTRAST:
        raise Unusable("too little contrast in the row's rectangle")
    limit = max(MATCH_FRACTION * strength, NOISE_FLOOR)
    index = len(frames) - 1
    while index > 0 and difference(frames[index - 1], reference) <= limit:
        index -= 1
    if times[index] <= t0:
        raise Unusable("the rectangle already looked like that before the input")
    if times[index] > looked - settle_ns:
        raise Unusable("the row was still changing at the end of the recording window")
    return (index, difference(frames[index], reference) / strength,
            difference(frames[index - 1], reference) / strength)


def measure(path, rect, screen, t0, looked, settle_ns):
    """rect is (x, y, width, height) on a screen of size screen; t0 and looked are the device's
    elapsedRealtime nanoseconds of the input and of the look-up of the row."""
    if video_size(path) != screen:
        raise Unusable("the recording is not the screen's size")
    with open(path, "rb") as file:
        times = frame_times(file.read())
    frames = region_frames(path, rect)
    index, hit, miss = shown_at(frames, times, t0, looked, settle_ns)
    return {"ms": (times[index] - t0) / 1e6, "hit": hit, "miss": miss, "frames": len(frames)}
