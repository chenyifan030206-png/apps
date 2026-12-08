"""Extract Qingying trace spans and Android FrameTimeline rows from raw Perfetto files."""
import argparse
import csv
import math
from collections import defaultdict
from pathlib import Path
from types import SimpleNamespace
from perfetto.trace_processor import TraceProcessor, TraceProcessorConfig


def percentile(values, fraction):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered) * fraction) - 1)] if ordered else None


def panel_windows(spans):
    groups = []
    for row in sorted((s for s in spans if s.name == "qy.panel_drag"), key=lambda s: s.ts):
        if groups and row.ts - groups[-1][1] < 100_000_000:
            groups[-1][1] = row.ts + row.dur
        else:
            groups.append([row.ts, row.ts + row.dur])
    return groups


def raw_atrace(path):
    from perfetto.protos.perfetto.trace.perfetto_trace_pb2 import Trace
    trace = Trace()
    trace.ParseFromString(path.read_bytes())
    relevant = []
    for packet in trace.packet:
        for event in packet.ftrace_events.event:
            if event.HasField("print"):
                relevant.append((event.timestamp, event.pid, event.print.buf.strip()))
    stacks = defaultdict(list)
    for stamp, thread, marker in sorted(relevant):
        if marker.startswith("B|"):
            stacks[thread].append((stamp, marker.split("|", 2)[-1]))
        elif (marker == "E" or marker.startswith("E|")) and stacks[thread]:
            start, name = stacks[thread].pop()
            if name.startswith("qy."):
                yield SimpleNamespace(name=name, ts=start, dur=stamp-start)


def write_spans(path, spans, writer):
    windows = panel_windows(spans)
    for name in sorted(set(s.name for s in spans)):
        rows = [s for s in spans if s.name == name]
        times = [s.dur / 1e6 for s in rows]
        during_panel = sum(any(lo <= s.ts <= hi + 30_000_000 for lo, hi in windows) for s in rows)
        writer.writerow((path.name, name, len(times), percentile(times, .5), percentile(times, .95),
                         percentile(times, .99), during_panel))


def summarize(path, writer, frames_writer, bin_path, atrace_only):
    if atrace_only:
        write_spans(path, list(raw_atrace(path)), writer)
        return
    with TraceProcessor(trace=str(path), config=TraceProcessorConfig(bin_path=bin_path)) as trace:
        spans = list(trace.query("SELECT name, ts, dur FROM slice WHERE name GLOB 'qy.*' AND dur >= 0 ORDER BY ts"))
        write_spans(path, spans, writer)
        rows = trace.query("""
          SELECT a.ts, a.dur, a.layer_name, a.jank_type, a.present_type
          FROM actual_frame_timeline_slice a JOIN process p USING (upid)
          WHERE p.name = 'studio.qingying.raw' AND a.dur > 0
          ORDER BY a.ts
        """)
        for row in rows:
            frames_writer.writerow((path.name, row.ts, row.dur / 1e6, row.layer_name,
                                    row.jank_type, row.present_type))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace_dir", type=Path)
    parser.add_argument("--trace-processor")
    parser.add_argument("--atrace-only", action="store_true")
    args = parser.parse_args()
    traces = sorted(args.trace_dir.glob("*.pftrace"))
    if not traces:
        parser.error("No .pftrace file found")
    with (args.trace_dir / "spans.csv").open("w", newline="", encoding="utf-8") as spans, (
        args.trace_dir / "frametimeline.csv"
    ).open("w", newline="", encoding="utf-8") as frames:
        writer, frames_writer = csv.writer(spans), csv.writer(frames)
        writer.writerow(("trace", "span", "count", "p50_ms", "p95_ms", "p99_ms", "during_panel"))
        frames_writer.writerow(("trace", "ts_ns", "dur_ms", "layer", "jank", "present"))
        for path in traces:
            summarize(path, writer, frames_writer, args.trace_processor, args.atrace_only)


if __name__ == "__main__":
    main()
