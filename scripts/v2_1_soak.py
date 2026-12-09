"""Collect Android memory samples while repeatedly switching and editing two photos."""
import argparse
import csv
from pathlib import Path
import re
import time

from v2_1_editor_trace import Device, PACKAGE, bounds


def required_button(dev, name):
    return next((node for node in dev.nodes() if name in (node.get("text"), node.get("content-desc"))), None)


def memory(dev, path):
    raw = dev.shell("dumpsys", "meminfo", PACKAGE)
    path.write_text(raw, encoding="utf-8")
    pss = re.search(r"TOTAL PSS:\s*(\d+)", raw)
    rss = re.search(r"TOTAL RSS:\s*(\d+)", raw)
    native = re.search(r"^\s*Native Heap\s+(\d+)", raw, re.MULTILINE)
    pid = dev.shell("pidof", PACKAGE)
    if not (pss and rss and native and pid):
        raise RuntimeError("Missing Android app memory counters")
    return [pid, pss.group(1), rss.group(1), native.group(1)]


def edit_sample(dev, photo, pass_index, export_to_album):
    dev.click(photo)
    if required_button(dev, "光线") is None:
        dev.click("编辑")
    dev.click("光线")
    node = next(n for n in dev.nodes()
                if n.get("class") == "android.widget.SeekBar" and n.get("content-desc") == "曝光")
    left, top, right, bottom = bounds(node)
    y = (top + bottom) // 2
    starts = ((left * 2 + right) // 3, (left + right * 2) // 3)
    if export_to_album:
        def export_count():
            return dev.run("logcat", "-d", "-s", "QyExport:I").count(b"task_released")
        initial = export_count()
        dev.click("导出")
        dev.click("保存到相册")
        timeout = time.monotonic() + 55
        while export_count() <= initial:
            if time.monotonic() >= timeout:
                raise RuntimeError("Export task did not release")
            time.sleep(.2)
    dev.shell("input", "swipe", starts[pass_index % 2], y, starts[(pass_index + 1) % 2], y, 400)
    dev.shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(1)
    dev.shell("am", "start", "-n", PACKAGE + "/.MainActivity")
    if required_button(dev, "‹ 图库") is None:
        raise RuntimeError("Editor did not survive background/foreground")
    dev.click("‹ 图库")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--photo", action="append", required=True)
    parser.add_argument("--export-to-album", action="store_true")
    options = parser.parse_args()
    if len(options.photo) < 2:
        parser.error("Select two or more imported photos")
    options.out.mkdir(parents=True, exist_ok=True)
    dev = Device(options.adb, options.serial)
    dev.shell("am", "force-stop", PACKAGE)
    dev.shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    time.sleep(1)
    if required_button(dev, options.photo[0]) is None:
        raise RuntimeError("The selected photo is unavailable in the library")
    started = time.monotonic()
    with (options.out / "memory.csv").open("w", newline="", encoding="utf-8") as csv_file:
        out = csv.writer(csv_file)
        out.writerow(["operation", "elapsed_seconds", "pid", "total_pss_kib", "total_rss_kib", "native_pss_kib"])
        for i in range(11):
            time.sleep(max(0, started + i * 60 - time.monotonic()))
            label = "start" if i == 0 else options.photo[(i - 1) % len(options.photo)]
            if i:
                edit_sample(dev, label, i, options.export_to_album)
            counters = memory(dev, options.out / f"meminfo-{i:02d}.txt")
            out.writerow([label, round(time.monotonic() - started, 1), *counters])
            csv_file.flush()
            print(label, counters, flush=True)
    if options.export_to_album:
        (options.out / "export-log.txt").write_bytes(dev.run("logcat", "-d", "-s", "QyExport:I"))


if __name__ == "__main__":
    main()
