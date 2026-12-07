"""Download the licensed raster fixtures and verify their pinned SHA-256 hashes."""
import argparse
import csv
import hashlib
from pathlib import Path
import urllib.request


def fetch(destination: Path) -> None:
    destination.mkdir(parents=True, exist_ok=True)
    manifest = Path(__file__).with_name("professional-scene-fixtures.csv")
    with manifest.open(encoding="utf-8", newline="") as source:
        for row in csv.DictReader(source):
            target = destination / row["name"]
            if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest() == row["sha256"]:
                continue
            with urllib.request.urlopen(row["url"], timeout=45) as response:
                data = response.read()
            if hashlib.sha256(data).hexdigest() != row["sha256"]:
                raise RuntimeError(f"Unexpected payload from {row['url']}")
            target.write_bytes(data)
            print(target.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path)
    fetch(parser.parse_args().destination)
