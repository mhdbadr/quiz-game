#!/usr/bin/env python3
"""Create an upload zip for the MICRO remote lab."""

from __future__ import annotations

import argparse
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


DEFAULT_EXCLUDES = {
    ".pio/",
    ".vscode/",
    ".idea/",
    "__pycache__/",
    "firmware.zip",
}

ALLOWED_ROOT_FILES = {
    "platformio.ini",
}

ALLOWED_ROOT_DIRS = {
    "src",
    "include",
    "lib",
    "test",
}


def should_exclude(path: Path, project_root: Path) -> bool:
    rel = path.relative_to(project_root).as_posix()
    for item in DEFAULT_EXCLUDES:
        if rel == item.rstrip("/") or rel.startswith(item):
            return True
    return False


def is_allowed(path: Path, project_root: Path) -> bool:
    rel = path.relative_to(project_root).as_posix()
    if rel in ALLOWED_ROOT_FILES:
        return True

    root = rel.split("/", 1)[0]
    return root in ALLOWED_ROOT_DIRS


def build_zip(project_root: Path, output_zip: Path) -> None:
    with ZipFile(output_zip, "w", compression=ZIP_DEFLATED) as zf:
        for entry in project_root.rglob("*"):
            if should_exclude(entry, project_root):
                continue
            if entry.is_file() and is_allowed(entry, project_root):
                arcname = entry.relative_to(project_root).as_posix()
                zf.write(entry, arcname=arcname)


def main() -> None:
    parser = argparse.ArgumentParser(description="Zip PlatformIO project for MICRO upload")
    parser.add_argument(
        "--output",
        default="firmware.zip",
        help="Output zip filename (default: firmware.zip)",
    )
    args = parser.parse_args()

    project_root = Path(__file__).resolve().parent
    output_zip = project_root / args.output
    build_zip(project_root, output_zip)
    print(f"Created: {output_zip}")


if __name__ == "__main__":
    main()
