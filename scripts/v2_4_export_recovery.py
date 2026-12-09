"""Capture editor responsiveness before and immediately after saving to the album."""

import argparse
from pathlib import Path
import subprocess
import time

from v2_1_editor_trace import Device, PACKAGE, bounds, trace_config


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--photo", required=True)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    dev = Device(args.adb, args.serial)
    dev.shell("am", "force-stop", PACKAGE)
    dev.shell("am", "start", "-n", PACKAGE + "/.MainActivity")
    dev.click(args.photo)
    dev.click("编辑", required=False)
    dev.click("光线", required=False)
    slider = next(node for node in dev.nodes() if node.get("class") == "android.widget.SeekBar"
                  and node.get("content-desc") == "曝光")
    x0, y0, x1, y1 = bounds(slider)
    left = round(x0 + (x1 - x0) * .46)
    right = round(x0 + (x1 - x0) * .54)
    y = (y0 + y1) // 2
    gesture = f"input swipe {left} {y} {right} {y} 1000; input swipe {right} {y} {left} {y} 1000"
    remote = "/data/misc/perfetto-traces/qingying-v24-export.pftrace"
    config = trace_config(155).replace(
        'ftrace_events: "sched/sched_switch"',
        'ftrace_events: "sched/sched_switch"\nftrace_events: "power/cpu_frequency"'
    )
    (args.out / "export.pbtxt").write_text(config, encoding="utf-8")
    status = subprocess.check_output([*dev.adb, "shell", "-T", "perfetto", "--background-wait",
        "--txt", "-c", "-", "-o", remote], input=config.encode("utf-8")).decode()
    pid = next(line for line in status.splitlines() if line.strip().isdigit())

    def measure(phase):
        dev.shell("dumpsys", "gfxinfo", PACKAGE, "reset")
        dev.shell("; ".join([gesture] * 5))
        for suffix, command in [
            ("frames", ("dumpsys", "gfxinfo", PACKAGE, "framestats")),
            ("memory", ("dumpsys", "meminfo", PACKAGE)),
            ("thermal", ("dumpsys", "thermalservice")),
        ]:
            (args.out / f"{phase}-{suffix}.txt").write_text(dev.shell(*command), encoding="utf-8")

    try:
        dev.run("logcat", "-c")
        measure("before")
        dev.click("导出")
        dev.click("保存到相册")
        deadline = time.monotonic() + 70
        confirmed = time.monotonic()
        while time.monotonic() < deadline:
            log = dev.run("logcat", "-d", "-v", "threadtime", "-s", "QyExport:I").decode("utf-8", errors="replace")
            if "task_released" in log:
                break
            time.sleep(.12)
        else:
            raise RuntimeError("Export did not finish before the diagnostic timeout")
        (args.out / "completion.txt").write_text(
            f"elapsed from tap completion to observed release: {time.monotonic() - confirmed:.3f} s\n" + log,
            encoding="utf-8")
        measure("after")
        (args.out / "after.png").write_bytes(dev.run("exec-out", "screencap", "-p"))
    finally:
        dev.shell("kill", "-TERM", pid)
        time.sleep(1)
        dev.run("pull", remote, args.out / "export.pftrace")


if __name__ == "__main__":
    main()
