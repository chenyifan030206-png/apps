"""Repeat identical editor input across three GLES presentation routes."""
import argparse
import csv
from pathlib import Path
import random
import re
import time

from v2_1_editor_trace import Device, PACKAGE, bounds, capture, open_editor


def repeat_exposure(dev, photo, route, count, directory, writer, output):
    open_editor(dev, photo, route)
    time.sleep(3)
    slider = next(node for node in dev.nodes() if node.get("class") == "android.widget.SeekBar"
                  and node.get("content-desc") == "曝光")
    left, top, right, bottom = bounds(slider)
    x0 = int(left + (right-left)*.35)
    x1 = int(left + (right-left)*.65)
    y = (top+bottom)//2
    gesture = f"input swipe {x0} {y} {x1} {y} 850; input swipe {x1} {y} {x0} {y} 850"
    dev.shell(gesture)
    time.sleep(.35)
    for trial in range(1, count+1):
        dev.shell("dumpsys", "gfxinfo", PACKAGE, "reset")
        dev.shell(gesture)
        time.sleep(.25)
        gfx = dev.shell("dumpsys", "gfxinfo", PACKAGE, "framestats")
        (directory / f"{trial}-{route}.gfxinfo.txt").write_text(gfx,encoding="utf-8")
        metrics=[]
        for pattern in (r"Total frames rendered: (\d+)", r"Janky frames: \d+ \(([0-9.]+)%",
                        r"50th percentile: (\d+)ms", r"95th percentile: (\d+)ms", r"99th percentile: (\d+)ms"):
            match=re.search(pattern,gfx)
            metrics.append(match.group(1) if match else "")
        writer.writerow([trial,route,*metrics])
        output.flush()
        print(trial,route,metrics,flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--device", required=True)
    parser.add_argument("--photo", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--repeats", type=int, default=5)
    parser.add_argument("--exposure-only", action="store_true")
    opts = parser.parse_args()
    opts.out.mkdir(parents=True, exist_ok=True)
    dev = Device(opts.adb, opts.device)
    rng = random.Random(23)
    with (opts.out / "runs.csv").open("w", newline="", encoding="utf-8") as results:
        writer = csv.writer(results)
        writer.writerow(["round", "route", "frames", "jank_percent", "p50_ms", "p95_ms", "p99_ms"])
        if opts.exposure_only:
            routes = ["DIRECT", "BLIT", "QUAD"]
            rng.shuffle(routes)
            for route in routes:
                repeat_exposure(dev,opts.photo,route,opts.repeats,opts.out,writer,results)
            return
        for round_number in range(1,opts.repeats+1):
            routes = ["DIRECT", "BLIT", "QUAD"]
            rng.shuffle(routes)
            for route in routes:
                stats = capture(dev, opts.photo, opts.out / f"{round_number}-{route}", 2, True, route)
                writer.writerow([round_number, route, *stats])
                results.flush()
                print(round_number, route, stats, flush=True)


if __name__ == "__main__":
    main()
