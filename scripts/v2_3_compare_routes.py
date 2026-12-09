"""Repeat identical editor input across three GLES presentation routes."""
import argparse
import csv
from pathlib import Path
import random

from v2_1_editor_trace import Device, capture


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--device", required=True)
    parser.add_argument("--photo", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--repeats", type=int, default=5)
    opts = parser.parse_args()
    opts.out.mkdir(parents=True, exist_ok=True)
    dev = Device(opts.adb, opts.device)
    rng = random.Random(23)
    with (opts.out / "runs.csv").open("w", newline="", encoding="utf-8") as results:
        writer = csv.writer(results)
        writer.writerow(["round", "route", "frames", "jank_percent", "p50_ms", "p95_ms", "p99_ms"])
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
