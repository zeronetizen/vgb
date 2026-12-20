#!/usr/bin/env python3
"""Fill catalog.json asset urls, sizes and sha256 from release asset files."""
import hashlib
import json
import os
import sys

BASE = "https://github.com/zeronetizen/vgb/releases/download/ci-latest/"


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main():
    asset_dir = sys.argv[1] if len(sys.argv) > 1 else "."
    with open("catalog.json", encoding="utf-8") as fh:
        catalog = json.load(fh)
    sha = os.environ.get("GITHUB_SHA", "")[:7]
    for entry in catalog["entries"]:
        asset = entry.pop("asset")
        path = os.path.join(asset_dir, asset)
        entry["url"] = BASE + asset
        entry["size"] = os.path.getsize(path)
        entry["sha256"] = sha256(path)
        if "asset11" in entry:
            asset11 = entry.pop("asset11")
            path11 = os.path.join(asset_dir, asset11)
            entry["url11"] = BASE + asset11
            entry["size11"] = os.path.getsize(path11)
            entry["sha256_11"] = sha256(path11)
        if entry["id"] == "vgb" and sha:
            entry["versionName"] = entry["versionName"] + "+" + sha
    with open(os.path.join(asset_dir, "catalog.json"), "w", encoding="utf-8") as fh:
        json.dump(catalog, fh, indent=2)
    print("catalog entries", len(catalog["entries"]))


if __name__ == "__main__":
    main()
