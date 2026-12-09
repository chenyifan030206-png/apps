"""Summarize swap and actual present independently from an anonymous RenderLab CSV."""
import argparse
import csv
import math
from collections import Counter, defaultdict
from pathlib import Path


def percentile(values, fraction):
    return sorted(values)[math.ceil(fraction * len(values)) - 1] if values else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    args = parser.parse_args()
    groups = defaultdict(list)
    with args.log.open(encoding="utf-8-sig") as source:
        for row in csv.DictReader(line for line in source if not line.startswith("#")):
            groups[row["trial"], row["experiment"]].append(row)
    for key, rows in groups.items():
        events = Counter(row["event"] for row in rows)
        fresh = {int(row["revision"]): row for row in rows
                 if row["event"] == "display_present" and int(row["detail"]) >= 0 and int(row["frame_id"]) >= 0}
        latencies = [int(row["detail"]) / 1e6 for row in fresh.values()]
        times = sorted(int(row["time_ns"]) for row in fresh.values())
        gaps = [(b - a) / 1e6 for a, b in zip(times, times[1:])]
        print(key, dict(events))
        if latencies:
            print("input_to_present_ms", [percentile(latencies, q) for q in (.5, .95, .99, 1)])
            print("inter_update_ms", [percentile(gaps, q) for q in (.5, .95, .99, 1)])
            if gaps and times[-1] > times[0]:
                print("observed_updates_per_second", len(gaps) * 1e9 / (times[-1] - times[0]))
        else:
            print("NO_DISPLAY_PRESENT_SAMPLES")


if __name__ == "__main__":
    main()
