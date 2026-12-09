"""Quantify a standalone luminance LUT candidate for developBase, without enabling it."""
import argparse
import csv
import itertools
import sys

import numpy as np


def mapped_luma(y, contrast, shadow, highlight, scene):
    values = np.maximum(y, 0.0)
    adjusted = values * np.exp2(shadow / (1 + 8 * values) + highlight * values / (values + .45))
    shaped = .18 * np.power(adjusted / .18, np.exp2(.55 * contrast))
    excess = np.maximum(shaped - .65, 0.0)
    mapped = np.where(shaped > .65, .65 + .35 * excess / (.35 + excess), shaped) if scene else np.minimum(shaped, 1)
    return np.where(y > 1e-7, mapped, 0)


def srgb(values):
    return np.where(values <= .0031308, 12.92 * values, 1.055 * values ** (1 / 2.4) - .055)


def candidate(y, grid, knots, values, reference):
    valid = (y >= knots[0]) & (y <= knots[-1])
    coordinates = np.log2(y[valid]) if grid == "log2" else y[valid]
    sample = reference.copy()
    sample[valid] = np.interp(coordinates, np.log2(knots) if grid == "log2" else knots, values)
    return sample, valid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=argparse.FileType("w", encoding="utf-8"), default=sys.stdout)
    args = parser.parse_args()
    writer = csv.writer(args.out, lineterminator="\n")
    writer.writerow(("grid", "knots", "contrast", "shadow", "highlight", "scene_referred", "region", "count",
                     "fallback_count", "linear_p99", "linear_max", "srgb_code_p99", "srgb_code_max"))
    regions = {
        "negative_and_hdr_outside": np.concatenate((np.linspace(-1, 1e-7, 128), np.geomspace(64.1, 4096, 2048))),
        "shadows": np.geomspace(1.0001e-7, .03, 16384),
        "midtones": np.linspace(.03, 1, 16384),
        "hdr": np.geomspace(1, 64, 16384)
    }
    for scene, contrast, shadow, highlight in itertools.product((False, True), (-1., 0., 1.), (-1., 0., 1.), (-1., 0., 1.)):
        settings = contrast, shadow, highlight, scene
        for grid, count in itertools.product(("linear", "log2"), (1024, 4096, 8192)):
            knots = np.geomspace(1.0000001e-7, 64, count) if grid == "log2" else np.linspace(1.0000001e-7, 64, count)
            table = mapped_luma(knots, *settings).astype(np.float32)
            for region, y in regions.items():
                reference = mapped_luma(y, *settings)
                actual, valid = candidate(y, grid, knots, table, reference)
                linear = np.abs(actual - reference)
                codes = np.abs(srgb(actual) - srgb(reference)) * 255
                writer.writerow((grid, count, *settings, region, y.size, np.count_nonzero(~valid),
                                 np.percentile(linear, 99), np.max(linear), np.percentile(codes, 99), np.max(codes)))


if __name__ == "__main__":
    main()
