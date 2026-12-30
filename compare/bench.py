"""The run loop and the summary. Called by run.sh, which installs and removes the APK."""
import csv
import os
import re
import statistics
import subprocess
import sys
import time

PKG = "app.blitzfiles.compare"
# Tests an app cannot do, found on the phone. They are not run, and are not failures.
NOT_POSSIBLE = {
    ("samsung", "search"): "returned no file from BlitzBench (it does return the BlitzSearchTest files)",
    ("google", "search"): "returned no file from BlitzBench (it does return the BlitzSearchTest files)",
    ("google", "searchFolder"): "returned no folder from BlitzBench",
}
COLUMNS = ["round", "order", "app", "sample", "ok", "ms", "gap_ms", "check_ms", "total_time_ms", "blitzperf_ms",
           "frames", "janky_pct", "p50_ms", "p90_ms", "p95_ms", "p99_ms", "battery_c",
           "started", "reason"]


def adb(*args, timeout=60):
    return subprocess.run([os.environ["ADB"], *args], capture_output=True, text=True,
                          timeout=timeout, check=True).stdout


def battery():
    return int(re.search(r"^\s*temperature: (\d+)", adb("shell", "dumpsys battery"), re.M)[1]) / 10


def instrument(app, test, run, timeout, expect):
    """Returns one dict per sample the APK reported."""
    command = (f"am instrument -w -r --user 0 -e app {app} -e test {test} -e run {run}"
               f" -e timeout {timeout}" + (f" -e expect {expect}" if expect else "")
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
        if all(r["ok"] == "-" for r in mine):
            lines.append(f"{sample:22} {app:8} not possible: {mine[0]['reason']}")
            continue
        good = [r for r in mine if r["ok"] == "1"]
        head = f"{sample:22} {app:8} runs={len(mine)} failures={len(mine) - len(good)}"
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
        reasons = [r["reason"] for r in mine if r["ok"] != "1"]
        for reason in dict.fromkeys(reasons):
            lines.append(f"    failed {reasons.count(reason)}x: {reason}")
    gaps = [float(r["gap_ms"]) for r in rows if r.get("gap_ms")]
    if gaps:
        lines += ["", f"Measurement error (gap_ms) over {len(gaps)} timings: {spread(gaps)}"]
    temps = [r["battery_c"] for r in rows if r.get("battery_c")]
    if temps:
        lines.append(f"Battery {min(temps)} to {max(temps)} C")
    return "\n".join(lines) + "\n"


def main():
    results, apps, tests, runs, timeout, expect, try_anyway, limit = sys.argv[1:9]
    apps, tests = apps.split(","), tests.split(",")
    runs, timeout = int(runs), int(timeout)
    stamp = time.strftime("%Y%m%d-%H%M%S") + ("-negative" if expect else "")
    path = os.path.join(results, f"raw-{stamp}.csv")
    rows, blocked = [], {}
    notes = []
    if limit:
        notes.append(cool(float(limit)))
        print(notes[0], flush=True)
    began = time.time()
    with open(path, "w", newline="") as file:
        writer = csv.DictWriter(file, COLUMNS, restval="", extrasaction="ignore")
        writer.writeheader()
        try:
            for run in range(1, runs + 1):
                for test in tests:
                    shift = (run - 1) % len(apps)
                    for order, app in enumerate(apps[shift:] + apps[:shift], 1):
                        common = {"round": run, "order": order, "app": app}
                        if (app, test) in NOT_POSSIBLE and not try_anyway:
                            if run == 1:
                                row = {**common, "sample": test, "ok": "-",
                                       "reason": NOT_POSSIBLE[app, test]}
                                rows.append(row)
                                writer.writerow(row)
                                print(f"{app:8} {test}: not possible, skipped", flush=True)
                            continue
                        if app in blocked:
                            # Still recorded: a run that did not happen is a failure.
                            samples = [{"sample": test, "ok": "0", "reason": blocked[app]}]
                            common.update(battery_c=battery(), started="not started")
                        else:
                            common["battery_c"] = battery()
                            since = adb("shell", "date '+%m-%d %H:%M:%S.000'").strip()
                            common["started"] = since
                            samples = instrument(app, test, run, timeout, expect)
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
                notes.append(f"Battery at the end: {battery()} C. {runs} round(s) took"
                             f" {time.time() - began:.0f} s.")
                summary = summarise(rows) + "\n".join(notes) + "\n"
                with open(os.path.join(results, f"summary-{stamp}.txt"), "w") as out:
                    out.write(summary)
                print("\n" + summary + "\nRaw samples: " + path)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(130)
