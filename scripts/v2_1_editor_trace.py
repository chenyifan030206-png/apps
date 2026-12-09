"""Exercise the editor on a connected Android device and collect Perfetto evidence."""
import argparse
import csv
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "studio.qingying.raw"
REMOTE_TRACE = "/data/misc/perfetto-traces/qingying-v2.1.pftrace"
REMOTE_XML = "/sdcard/qingying-v2.1-ui.xml"


class Device:
    def __init__(self, adb, serial):
        self.adb = [adb, "-s", serial]

    def run(self, *args):
        return subprocess.check_output([*self.adb, *map(str, args)])

    def shell(self, *args):
        return self.run("shell", *args).decode("utf-8", errors="replace").strip()

    def nodes(self):
        for attempt in range(4):
            self.shell("uiautomator", "dump", REMOTE_XML)
            try:
                return list(ET.fromstring(self.run("shell", "cat", REMOTE_XML)).iter("node"))
            except (ET.ParseError, subprocess.CalledProcessError):
                if attempt == 3:
                    raise
                time.sleep(.6)

    def click(self, label, required=True):
        for _ in range(4 if required else 1):
            for node in self.nodes():
                if label in (node.get("text"), node.get("content-desc")):
                    left, top, right, bottom = bounds(node)
                    self.shell("input", "tap", (left + right) // 2, (top + bottom) // 2)
                    return True
            time.sleep(.35)
        if required:
            raise RuntimeError(f"Control unavailable: {label}")
        return False


def bounds(node):
    return [int(n) for n in re.findall(r"\d+", node.attrib["bounds"])]


def trace_config(duration):
    return f'''
buffers {{ size_kb: 131072 fill_policy: RING_BUFFER }}
duration_ms: {duration * 1000}
data_sources {{
  config {{
    name: "linux.ftrace"
    ftrace_config {{
      ftrace_events: "sched/sched_switch"
      ftrace_events: "sched/sched_wakeup"
      atrace_categories: "gfx"
      atrace_categories: "view"
      atrace_categories: "input"
      atrace_categories: "dalvik"
      atrace_apps: "{PACKAGE}"
    }}
  }}
}}
data_sources {{ config {{ name: "android.surfaceflinger.frametimeline" }} }}
data_sources {{ config {{ name: "linux.process_stats" process_stats_config {{ proc_stats_poll_ms: 1000 }} }} }}
'''


def open_editor(dev, photo, route=None):
    dev.shell("input", "keyevent", "KEYCODE_WAKEUP")
    dev.shell("wm", "dismiss-keyguard")
    dev.shell("am", "force-stop", PACKAGE)
    launch = ["am", "start", "-n", PACKAGE + "/.MainActivity"]
    if route:
        launch += ["--es", "qingyingPreviewRoute", route]
    dev.shell(*launch)
    time.sleep(1.2)
    dev.click(photo)
    if route:
        if not dev.click("历史", required=False):
            dev.click("⋯")
            dev.click("历史")
        dev.click("重置编辑")
    dev.click("自动")
    dev.click("编辑", required=False)
    dev.click("光线", required=False)


def exercise(dev, seconds, focused):
    nodes = dev.nodes()
    sliders = [bounds(n) for n in nodes if n.attrib.get("class") == "android.widget.SeekBar"]
    targets = []
    for label in ("曝光", "阴影", "高光"):
        row = next((bounds(n) for n in nodes if n.get("text") == label), None)
        if row is None or not sliders:
            raise RuntimeError(f"Slider {label} is unavailable")
        midpoint = (row[1] + row[3]) // 2
        targets.append(min(sliders, key=lambda item: abs((item[1] + item[3]) // 2 - midpoint)))
    handle = next(bounds(node) for node in nodes if node.get("content-desc") in
                  ("收起或拖动工具", "拖动工具面板"))
    width = max(bounds(n)[2] for n in nodes)
    for left, top, right, bottom in targets:
        y = (top + bottom) // 2
        endpoints = [int(left + .34 * (right - left)), int(left + .64 * (right - left))]
        for n in range(5):
            dev.shell("input", "swipe", endpoints[n % 2], y, endpoints[1 - n % 2], y, seconds * 200)
    x, y = (handle[0] + handle[2]) // 2, (handle[1] + handle[3]) // 2
    for n in range(2 if focused else 10):
        # Query each anchor because the previous gesture may snap the panel.
        current = next(bounds(node) for node in dev.nodes() if node.get("content-desc") in
                       ("收起或拖动工具", "拖动工具面板"))
        y = (current[1] + current[3]) // 2
        delta = int(current[1] * (.27 if n % 2 == 0 else -.32))
        dev.shell("input", "swipe", x, y, x, y - delta, 325)
    held_y = max(320, min(650, y // 2))
    for _ in range(2 if focused else 10):
        dev.shell("input", "swipe", width // 2, held_y, width // 2, held_y, 650)
    dev.shell(f"input tap {width // 2} {held_y}; input tap {width // 2} {held_y}")


def capture(dev, photo, stem, seconds, focused, route=None):
    dev.shell("rm", "-f", REMOTE_TRACE)
    config = trace_config(110).encode("utf-8")
    stem.with_suffix(".pbtxt").write_bytes(config)
    status = subprocess.check_output([*dev.adb, "shell", "-T", "perfetto", "--background-wait",
        "--txt", "-c", "-", "-o", REMOTE_TRACE], input=config).decode("utf-8", errors="replace")
    pid = next((line for line in status.splitlines() if line.strip().isdigit()), None)
    if pid is None:
        raise RuntimeError(status)
    stem.with_suffix(".capture.log").write_text(status, encoding="utf-8")
    try:
        open_editor(dev, photo, route)
        time.sleep(5)
        dev.shell("dumpsys", "gfxinfo", PACKAGE, "reset")
        exercise(dev, seconds, focused)
    finally:
        dev.shell("kill", "-TERM", pid)
        time.sleep(1)
        dev.run("pull", REMOTE_TRACE, stem.with_suffix(".pftrace"))
    gfx = dev.shell("dumpsys", "gfxinfo", PACKAGE, "framestats")
    stem.with_suffix(".gfxinfo.txt").write_text(gfx, encoding="utf-8")
    return [re.search(pattern, gfx).group(1) if re.search(pattern, gfx) else "" for pattern in (
        r"Total frames rendered: (\d+)", r"Janky frames: \d+ \(([0-9.]+)%\)",
        r"50th percentile: (\d+)ms", r"95th percentile: (\d+)ms", r"99th percentile: (\d+)ms")]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", default="emulator-5562")
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--repeats", type=int, default=5)
    parser.add_argument("--seconds", type=int, default=5)
    parser.add_argument("--focused", action="store_true")
    parser.add_argument("--photo", action="append", required=True)
    opts = parser.parse_args()
    opts.out.mkdir(parents=True, exist_ok=True)
    dev = Device(opts.adb, opts.serial)
    with (opts.out / "runs.csv").open("w", newline="", encoding="utf-8") as csv_file:
        writer = csv.writer(csv_file)
        writer.writerow(("photo", "run", "frames", "jank_percent", "p50_ms", "p95_ms", "p99_ms"))
        for index, photo in enumerate(opts.photo):
            for repetition in range(opts.repeats):
                stem = opts.out / f"photo-{index + 1}-run-{repetition + 1}"
                row = capture(dev, photo, stem, opts.seconds, opts.focused)
                writer.writerow([photo, repetition + 1, *row])
                csv_file.flush()
                print(stem, row, flush=True)


if __name__ == "__main__":
    main()
