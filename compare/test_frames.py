"""Frame analysis on synthetic recordings of known timing. Needs ffmpeg; no phone.

    python3 -I test_frames.py
"""
import os
import struct
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fixtures
import frames
import screen as screen_clock

WIDTH, HEIGHT = 320, 640
ROW = (0, 200, 320, 80)
MS = 1_000_000
START = 5_000_000 * MS  # an elapsedRealtime, far from zero
INPUT = START + 500 * MS
LOOKED = INPUT + 3000 * MS


def picture(ink=1.0, offset=0, elsewhere=False, grain=0):
    """A white screen; a "row" of dark bars in ROW, at this strength and horizontal offset."""
    image = bytearray([250]) * (WIDTH * HEIGHT)
    x, y, w, h = ROW
    level = round(250 - 220 * ink)
    for line in range(y + 20, y + 60):
        for left in range(20 + offset, 220 + offset, 24):
            image[line * WIDTH + left:line * WIDTH + left + 12] = bytes([level]) * 12
    if elsewhere:  # a change outside the rectangle
        image[500 * WIDTH:560 * WIDTH] = bytes([0]) * (60 * WIDTH)
    if grain:
        for i in range(y * WIDTH, (y + h) * WIDTH, 7):
            image[i] = max(0, image[i] - grain)
    return bytes(image)


BLANK = picture(ink=0)


class Recording(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.dir.name, "r.mp4")

    def tearDown(self):
        self.dir.cleanup()

    def record(self, shots, metadata=True, extra_time=False):
        """shots: (milliseconds after START, picture). The video's own timing is as uneven."""
        times = [ms for ms, _ in shots]
        pts = "+".join(f"eq(N,{i})*{ms}" for i, ms in enumerate(times))
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "rawvideo",
                        "-pix_fmt", "gray", "-s", f"{WIDTH}x{HEIGHT}", "-r", "1000", "-i", "-",
                        "-vf", f"setpts='({pts})/1000/TB'", "-fps_mode", "passthrough",
                        "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "18", self.path],
                       input=b"".join(p for _, p in shots), check=True)
        if metadata:
            if extra_time:
                times = times + [times[-1] + 1]
            stamps = [START + ms * MS for ms in times]
            with open(self.path, "ab") as file:
                file.write(frames.MAGIC + struct.pack(f"<IqI{len(stamps)}Q", 2, 0, len(stamps), *stamps))

    def measure(self, size=(WIDTH, HEIGHT)):
        return frames.measure(self.path, ROW, size, INPUT, LOOKED, screen_clock.SETTLE_NS)

    def fails(self, text):
        with self.assertRaisesRegex(frames.Unusable, text):
            self.measure()

    def test_appears_at_a_known_time(self):
        self.record([(0, BLANK), (508, BLANK), (516, BLANK), (524, picture()), (532, picture()),
                     (1500, picture())])
        self.assertAlmostEqual(self.measure()["ms"], 24.0)

    def test_variable_frame_rate_uses_the_recorded_times(self):
        self.record([(0, BLANK), (900 - 750, BLANK), (503, BLANK), (861, picture()), (862, picture()),
                     (2900, picture())])
        result = self.measure()
        self.assertAlmostEqual(result["ms"], 361.0)
        self.assertEqual(result["frames"], 6)  # none dropped or repeated by decoding

    def test_fade_counts_when_nearly_complete(self):
        shots = [(0, BLANK), (500, BLANK)]
        shots += [(600 + 10 * i, picture(ink=i / 10)) for i in range(1, 11)]
        shots += [(1500, picture())]
        self.record(shots)
        ms = self.measure()["ms"]  # ink i/10 is at 600 + 10i; input at 500
        self.assertTrue(180 <= ms <= 200, ms)  # 80 % to 100 %

    def test_other_rows_before_and_changes_elsewhere(self):
        other = picture(offset=12)  # something else in the same place
        self.record([(0, other), (510, other), (530, BLANK), (700, picture()),
                     (900, picture(elsewhere=True))])
        self.assertAlmostEqual(self.measure()["ms"], 200.0)

    def test_noise_after_it_appears_is_not_a_change(self):
        self.record([(0, BLANK), (600, picture(grain=6)), (1100, picture()), (1600, picture(grain=4))])
        self.assertAlmostEqual(self.measure()["ms"], 100.0)

    def test_a_row_that_moves_counts_from_where_it_settles(self):
        self.record([(0, BLANK), (600, picture(offset=12)), (800, picture())])
        self.assertAlmostEqual(self.measure()["ms"], 300.0)

    def test_never_appears(self):
        self.record([(0, BLANK), (600, BLANK), (900, BLANK)])
        self.fails("contrast")

    def test_there_before_the_input(self):
        self.record([(0, picture()), (600, picture(elsewhere=True)), (900, picture())])
        self.fails("before the input")

    def test_still_changing_at_the_end(self):
        self.record([(0, BLANK), (600, picture(offset=12)), (3300, picture())])
        self.fails("still changing")

    def test_recording_started_late(self):
        self.record([(520, BLANK), (600, picture())])
        self.fails("started after")

    def test_no_frame_times(self):
        self.record([(0, BLANK), (600, picture())], metadata=False)
        self.fails("no frame times")

    def test_frame_count_must_match(self):
        self.record([(0, BLANK), (600, picture())], extra_time=True)
        self.fails("frame times")

    def test_size_must_match(self):
        self.record([(0, BLANK), (600, picture())])
        with self.assertRaisesRegex(frames.Unusable, "size"):
            self.measure(size=(1080, 2340))


class Deletion(unittest.TestCase):
    def test_both_copies_go_also_when_it_fails(self):
        for sample, fail_pull in (({"ok": "1", "rect": "0,0,8,8", "screen": "8x8", "t0_ns": "1",
                                    "looked_ns": "2", "hz": "120"}, False),
                                  ({"ok": "0", "reason": "row not found"}, False),
                                  ({"ok": "1", "rect": "0,0,8,8", "screen": "8x8"}, True)):
            with tempfile.TemporaryDirectory() as work:
                calls = []

                def adb(*args):
                    calls.append(args)
                    if args[0] == "pull":
                        with open(args[2], "wb") as file:
                            file.write(b"not a video")
                        if fail_pull:
                            raise subprocess.CalledProcessError(1, "adb")

                try:
                    screen_clock.time_sample(adb, work, sample)
                except KeyError:
                    pass
                self.assertEqual(os.listdir(work), [])
                self.assertIn(f"rm -f {screen_clock.REMOTE}", calls[-1][1])


class SearchSet(unittest.TestCase):
    def test_no_name_repeats_or_contains_another(self):
        words = fixtures.words()
        self.assertEqual(len(set(words)), len(words))
        self.assertEqual({len(w) for w in words}, {fixtures.LETTERS})
        queries = [fixtures.query(t, a, r) for t in ("searchFile", "searchFolder")
                   for a in fixtures.APPS for r in range(1, fixtures.COUNT // 3 + 1)]
        self.assertEqual(len(set(queries)), len(queries))
        with self.assertRaises(ValueError):
            fixtures.query("searchFile", "google", fixtures.COUNT // 3 + 1)

    def test_indexed_by_query(self):
        rows = "".join(f"Row: {i} _data={p}\n" for i, p in enumerate(fixtures.paths()))
        self.assertEqual(fixtures.not_indexed(lambda *a: rows), [])
        self.assertEqual(len(fixtures.not_indexed(lambda *a: "No result found.\n")), len(fixtures.paths()))


if __name__ == "__main__":
    unittest.main()
