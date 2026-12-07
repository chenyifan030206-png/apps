"""Download and SHA-256 verify camera RAW fixtures from raw.pixls.us."""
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

VENDOR_SAMPLES = {
    "131.CR2": (
        "Canon/EOS%207D/RAW_CANON_EOS_7D-raw.CR2",
        "b5e47c5fcf7332ac03e0134926f17a338a42e68c1fd7f83e16f45f4b767544e8",
    ),
    "4659.CR3": (
        "Canon/EOS%20R6/Canon_EOS_R6_CRAW_ISO_100_crop_nodual.CR3",
        "74abb0a113d075ad9887a058082f40dd2a938c4813a08474d82356f11a027778",
    ),
    "5227.NEF": (
        "Nikon/D2H/D2H_3957.NEF",
        "155edb938f884ea7372ce98d4ff5f965c3e413b43b95bc9923da6e92082cf914",
    ),
    "2726.RAF": (
        "Fujifilm/FinePix%20S5000/2007_0912Image0022.RAF",
        "dabd5e74521a6980156be9fd4b88d0c37b0fe4d0e0e6f5c12db8cffff1b76297",
    ),
    "5424.ORF": (
        "Olympus/E-10/P7198607.ORF",
        "2bfdade72439017a60a47aad1e5bbcb1aca36f2be7a21e94a4257a678fb6f4da",
    ),
    "7008.RW2": (
        "Panasonic/DMC-LX7/P1020372.RW2",
        "d142a23aca836053ed53e9ce3cb3ed2d434541d734d71a94a6eefadcd08bd31b",
    ),
    "2239.PEF": (
        "Pentax/K10D/_IGP7284.PEF",
        "e35ae4154a468be3154f5f462e884ba5941f010d3e8f23d347fbec14809f44d3",
    ),
    "3668.SRW": (
        "Samsung/NX500/SAM_2927.SRW",
        "156e43118811bcecb6fcc600b5f41ee1773c4f00b6a5b2dd72e177e35f6596ab",
    ),
    "7317.DNG": (
        "Blackmagic/Micro%20Cinema%20Camera/CAM1_2000-01-01_1707_C0003_000100.dng",
        "4c65b8cda205087cfb94d8931811e53e15eb4df538ad67c1b4a3e76c1185b277",
    ),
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
    if sample in SAMPLES:
        filename, expected = SAMPLES[sample]
        url = PREFIX + filename + ".ARW"
        target = directory / f"{sample}.ARW"
    else:
        path, expected = VENDOR_SAMPLES[sample]
        url = "https://raw.pixls.us/download/data/" + path
        target = directory / sample
    if target.is_file() and sha256(target) == expected:
        print(f"{sample} {target.stat().st_size} {expected}", flush=True)
        return
    _, size = get(url, 0, 0)
    span = 1024 * 1024
    part = target.with_suffix(target.suffix + ".part")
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
    parser.add_argument("samples", nargs="*")
    parser.add_argument("--vendors", action="store_true", help="Also download the multi-brand test set")
    args = parser.parse_args()
    args.directory.mkdir(parents=True, exist_ok=True)
    samples = args.samples or sorted(SAMPLES)
    if args.vendors:
        samples += sorted(VENDOR_SAMPLES)
    for sample_id in samples:
        download(args.directory, sample_id)
