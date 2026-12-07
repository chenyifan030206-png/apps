"""Download and SHA-256 verify Sony ILCE-7CM2 test images from raw.pixls.us."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import pathlib
import urllib.request

PREFIX = "https://raw.pixls.us/download/data/Sony/ILCE-7CM2/"
SAMPLES = {
    "6865": ("DSC02429", "55de0ff9abbd11c2d166fdd8cfa99129ef8478f2895a65105253e6fcdfdba430"),
    "6866": ("DSC02430", "b808fb96df421cfd152d00d3897cdde5a1670f83ada1a7620aab8b80b70804c6"),
    "6867": ("DSC02431", "342d893bd71fd050c273df181e3039d3f12d88947b0662de5de5325c84cc449b"),
    "6868": ("DSC02435", "3c1214b447b29fafd32b3a4c0a873362bcd516978037c77c31009bb598938fbc"),
    "6869": ("DSC02436", "002c86d38a16b08a2438780728b4fda8efcc745fa6c26231dad6af67b383b11e"),
}


def get(url, start, end):
    request = urllib.request.Request(url, headers={"Range": f"bytes={start}-{end}"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                content_range = response.headers["Content-Range"]
                if response.status != 206 or not content_range.startswith(f"bytes {start}-{end}/"):
                    raise ValueError(f"Unexpected server response: {content_range}")
                data = response.read()
                if len(data) != end - start + 1:
                    raise ValueError("Short range response")
                return data, int(content_range.rsplit("/", 1)[-1])
        except (OSError, ValueError):
            if attempt == 2:
                raise
    raise AssertionError("Unreachable")


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def download(directory, sample):
    filename, expected = SAMPLES[sample]
    target = directory / f"{sample}.ARW"
    if target.is_file() and sha256(target) == expected:
        print(f"{sample} {target.stat().st_size} {expected}", flush=True)
        return
    url = PREFIX + filename + ".ARW"
    _, size = get(url, 0, 0)
    span = 1024 * 1024
    part = target.with_suffix(".part")
    with part.open("wb") as stream, ThreadPoolExecutor(max_workers=8) as executor:
        for data, _ in executor.map(
            lambda start: get(url, start, min(start + span, size) - 1),
            range(0, size, span),
        ):
            stream.write(data)
    if sha256(part) != expected:
        raise ValueError(f"SHA-256 mismatch for {sample}")
    part.replace(target)
    print(f"{sample} {size} {expected}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=pathlib.Path)
    parser.add_argument("samples", nargs="*", default=sorted(SAMPLES))
    args = parser.parse_args()
    args.directory.mkdir(parents=True, exist_ok=True)
    for sample_id in args.samples:
        download(args.directory, sample_id)
