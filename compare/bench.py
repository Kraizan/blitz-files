"""The run loop and the summary. Called by run.sh, which installs and removes the APK."""
import csv
import os
import re
import statistics
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # -I leaves it out
import fixtures
import screen as screen_clock

PKG = "app.blitzfiles.compare"
SCREEN_TESTS = ("searchFile", "searchFolder")  # timed from a screen recording; the rest are not
ROUNDS, SCREEN_ROUNDS = 5, 12  # without -r
# Phone time for one sample, for the estimate at the start.
SECONDS = {"coldStart": 3, "openFolder10k": 7, "openFolder50": 7, "searchFile": 9, "searchFolder": 9,
           "scroll": 9}
PACKAGES = {"blitz": "app.blitzfiles", "samsung": "com.sec.android.app.myfiles",
            "google": "com.google.android.apps.nbu.files"}
COLUMNS = ["round", "order", "app", "sample", "ok", "ms", "gap_ms", "check_ms", "total_time_ms", "blitzperf_ms",
           "frames", "janky_pct", "p50_ms", "p90_ms", "p95_ms", "p99_ms", "battery_c",
           "started", "reason", "clock", "query", "rows_shown", "video_frames", "region", "hit", "miss"]


def adb(*args, timeout=60):
    return subprocess.run([os.environ["ADB"], *args], capture_output=True, text=True,
                          timeout=timeout, check=True).stdout


def battery():
    return int(re.search(r"^\s*temperature: (\d+)", adb("shell", "dumpsys battery"), re.M)[1]) / 10


def instrument(app, test, run, timeout, expect, name):
    """Returns one dict per sample the APK reported."""
    command = (f"am instrument -w -r --user 0 -e app {app} -e test {test} -e run {run}"
               f" -e timeout {timeout}" + (f" -e expect {expect}" if expect else "")
               + (f" -e name {name}" if name else "")
               + f" {PKG}/.Bench")
    try:
        out = adb("shell", command, timeout=2 * timeout + 120)
    except subprocess.TimeoutExpired:
        adb("shell", f"am force-stop --user 0 {PKG}")
        return [{"sample": test, "ok": "0", "reason": "instrumentation hung"}]
    samples, current = [], {}
    for line in out.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            current[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE"):
            samples.append(current)
            current = {}
    return samples or [{"sample": test, "ok": "0", "reason": "no result (instrumentation died)"}]


def version(app):
    found = re.search(r"versionName=(\S+)", adb("shell", f"dumpsys package {PACKAGES[app]}"))
    return f"{app} {found[1] if found else 'version unknown'}"


def check_search_set():
    missing = fixtures.not_indexed(adb)
    if missing:
        sys.exit(f"Stopped: MediaStore lacks {len(missing)} of the search test set."
                 " Run ./make_fixtures.sh --search")


def add_blitzperf(samples, test, since):
    """Pairs each timing with the line Blitz Files logged for the same input."""
    if test.startswith("openFolder"):
        entries = r"(?:9999|10000)" if test == "openFolder10k" else r"50"
        pattern = rf"folder ms=([\d.]+) .*entries={entries}\b"
    elif test.startswith("search"):
        pattern = r"keystroke ms=([\d.]+) "
    else:
        return
    time.sleep(1)  # the app logs when its frame is committed, which can trail what we saw
    log = adb("logcat", "-d", "-s", "BlitzPerf:I", "-T", since)
    values = re.findall(pattern, log)
    good = [s for s in samples if s["ok"] == "1"]
    # A missing or extra line would pair the wrong runs, so then pair nothing.
    if len(values) == len(good):
        for sample, value in zip(good, values):
            sample["blitzperf_ms"] = value


def spread(values):
    return f"median {statistics.median(values):g}, min {min(values):g}, max {max(values):g}"


def cool(limit, seconds=300):
    """Waits for the battery to come down to limit, keeping the screen on but dimmed."""
    start = time.time()
    temperature = first = battery()
    while temperature > limit and time.time() - start < seconds:
        adb("shell", f"am instrument -w --user 0 -e app blitz -e test hold {PKG}/.Bench", timeout=90)
        temperature = battery()
    waited = time.time() - start
    return (f"Battery before the run: {first} C, then {temperature} C after waiting {waited:.0f} s"
            f" (target {limit} C {'reached' if temperature <= limit else 'NOT reached'})")


def summarise(rows):
    lines = ["PRELIMINARY: these runs show the tool works; they are not the final comparison.", ""]
    keys = list(dict.fromkeys((r["sample"], r["app"]) for r in rows))
    order = list(dict.fromkeys(k[0] for k in keys))
    for sample, app in sorted(keys, key=lambda k: (order.index(k[0]), k[1])):
        mine = [r for r in rows if (r["sample"], r["app"]) == (sample, app)]
        good = [r for r in mine if r["ok"] == "1"]
        head = (f"{sample:22} {app:8} runs={len(mine)} failures={len(mine) - len(good)}"
                f" clock={mine[0].get('clock') or '-'}")
        lines.append(head)
        for column in ["ms", "total_time_ms", "gap_ms", "check_ms", "frames", "janky_pct", "p50_ms", "p90_ms",
                       "p95_ms", "p99_ms"]:
            values = [float(r[column]) for r in good if r.get(column)]
            if values:
                lines.append(f"    {column:14} {spread(values)}")
        pairs = [(float(r["ms"]), float(r["blitzperf_ms"])) for r in good if r.get("blitzperf_ms")]
        if pairs:
            lines.append(f"    ours - BlitzPerf ({len(pairs)} paired runs): "
                         + spread([round(a - b, 1) for a, b in pairs]))
        shown = [r["rows_shown"] for r in mine if r.get("rows_shown")]
        if shown:
            lines.append(f"    rows in the list when not found: {', '.join(shown)}")
        reasons = [r["reason"] for r in mine if r["ok"] != "1"]
        for reason in dict.fromkeys(reasons):
            lines.append(f"    failed {reasons.count(reason)}x: {reason}")
    for clock in ("screen", "accessibility"):
        gaps = [float(r["gap_ms"]) for r in rows if r.get("gap_ms") and r.get("clock") == clock]
        if gaps:
            lines += ["", f"{clock} clock: measurement error (gap_ms) over {len(gaps)} timings:"
                          f" {spread(gaps)}"]
    if len({r.get("clock") for r in rows if r.get("ms")}) > 1:
        lines.append("Times from the two clocks cannot be compared with each other.")
    temps = [r["battery_c"] for r in rows if r.get("battery_c")]
    if temps:
        lines.append(f"Battery {min(temps)} to {max(temps)} C")
    return "\n".join(lines) + "\n"


def main():
    results, apps, tests, runs, timeout, expect, limit, work = sys.argv[1:9]
    apps, tests = apps.split(","), tests.split(",")
    timeout = int(timeout)
    rounds = {t: int(runs or (SCREEN_ROUNDS if t in SCREEN_TESTS else ROUNDS)) for t in tests}
    stamp = time.strftime("%Y%m%d-%H%M%S") + ("-negative" if expect else "")
    path = os.path.join(results, f"raw-{stamp}.csv")
    rows, blocked = [], {}
    screen = [t for t in tests if t in SCREEN_TESTS]
    if screen:
        for test in screen:  # fails early if there are too few names
            fixtures.query(test, fixtures.APPS[-1], rounds[test])
        check_search_set()
    seconds = sum(SECONDS[t] * rounds[t] * len(apps) for t in tests)
    print(f"Estimated phone time: about {seconds / 60:.0f} min"
          + (" plus up to 5 min of cooling" if limit else ""), flush=True)
    notes = ["Versions: " + ", ".join(version(app) for app in apps)]
    if limit:
        notes.append(cool(float(limit)))
        print(notes[-1], flush=True)
    began = time.time()
    with open(path, "w", newline="") as file:
        writer = csv.DictWriter(file, COLUMNS, restval="", extrasaction="ignore")
        writer.writeheader()
        try:
            for run in range(1, max(rounds.values()) + 1):
                for test in tests:
                    if run > rounds[test]:
                        continue
                    shift = (run - 1) % len(apps)
                    for order, app in enumerate(apps[shift:] + apps[:shift], 1):
                        clock = "screen" if test in SCREEN_TESTS else "accessibility"
                        common = {"round": run, "order": order, "app": app,
                                  "clock": "" if test == "scroll" else clock}
                        name = ""
                        if test in SCREEN_TESTS:
                            name = common["query"] = expect or fixtures.query(test, app, run)
                        if app in blocked:
                            # Still recorded: a run that did not happen is a failure.
                            samples = [{"sample": test, "ok": "0", "reason": blocked[app]}]
                            common.update(battery_c=battery(), started="not started")
                        else:
                            common["battery_c"] = battery()
                            since = adb("shell", "date '+%m-%d %H:%M:%S.000'").strip()
                            common["started"] = since
                            try:
                                samples = instrument(app, test, run, timeout, expect, name)
                                if test in SCREEN_TESTS:
                                    for sample in samples:
                                        screen_clock.time_sample(adb, work, sample)
                            finally:
                                if test in SCREEN_TESTS:  # also after a failure or Ctrl-C
                                    screen_clock.delete(adb, os.path.join(work, "recording.mp4"))
                            if app == "blitz":
                                add_blitzperf(samples, test, since)
                        for sample in samples:
                            row = {**common, **sample}
                            rows.append(row)
                            writer.writerow(row)
                            file.flush()
                            what = row.get("ms") or row.get("p90_ms")
                            print(f"round {run} {app:8} {row['sample']:22} "
                                  + (f"{what}" if row["ok"] == "1" else "FAILED: " + row["reason"]),
                                  flush=True)
                            reason = row.get("reason", "")
                            if reason.startswith("BLOCKED"):
                                if "screen is" in reason:
                                    sys.exit("Stopped: " + reason)
                                blocked[app] = reason
        finally:
            if rows:
                notes.append(f"Battery at the end: {battery()} C. "
                             + ", ".join(f"{t} {n}" for t, n in rounds.items())
                             + f" round(s) took {time.time() - began:.0f} s.")
                summary = summarise(rows) + "\n".join(notes) + "\n"
                with open(os.path.join(results, f"summary-{stamp}.txt"), "w") as out:
                    out.write(summary)
                print("\n" + summary + "\nRaw samples: " + path)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(130)
