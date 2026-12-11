#!/usr/bin/env python3
"""
Minimal, zero-dependency Android boot.img (v0/v1/v2) header inspector & ramdisk extractor.
"""

import gzip
import io
import os
import struct
import subprocess
import sys
from pathlib import Path

BOOT_MAGIC = b"ANDROID!"


def parse_header(data: bytes) -> dict:
    if len(data) < 1024 or data[:8] != BOOT_MAGIC:
        raise ValueError("Not a valid Android boot image (missing ANDROID! magic)")
    (
        kernel_size,
        kernel_addr,
        ramdisk_size,
        ramdisk_addr,
        second_size,
        second_addr,
        tags_addr,
        page_size,
        header_version,
        os_version,
    ) = struct.unpack_from("<10I", data, 8)
    name = data[48:64].split(b"\x00", 1)[0].decode("ascii", errors="replace")
    cmdline = data[64:576].split(b"\x00", 1)[0].decode("ascii", errors="replace")
    extra_cmdline = data[608:1632].split(b"\x00", 1)[0].decode("ascii", errors="replace")
    return {
        "kernel_size": kernel_size,
        "kernel_addr": kernel_addr,
        "ramdisk_size": ramdisk_size,
        "ramdisk_addr": ramdisk_addr,
        "second_size": second_size,
        "second_addr": second_addr,
        "tags_addr": tags_addr,
        "page_size": page_size,
        "header_version": header_version,
        "os_version": os_version,
        "name": name,
        "cmdline": (cmdline + " " + extra_cmdline).strip(),
    }


def align_up(n: int, page: int) -> int:
    return ((n + page - 1) // page) * page


def main() -> int:
    if len(sys.argv) < 2:
        print(f"Usage: {sys.argv[0]} <boot.img> [extract_dir]")
        return 1
    img_path = Path(sys.argv[1])
    data = img_path.read_bytes()
    hdr = parse_header(data)
    print(f"File: {img_path} ({len(data)} bytes)")
    for k, v in hdr.items():
        if k.endswith("_addr"):
            print(f"  {k}: 0x{v:08x}")
        else:
            print(f"  {k}: {v}")

    page = hdr["page_size"]
    k_off = page
    r_off = k_off + align_up(hdr["kernel_size"], page)
    ramdisk_bytes = data[r_off : r_off + hdr["ramdisk_size"]]
    print(f"  ramdisk_offset: 0x{r_off:x}, magic={ramdisk_bytes[:4].hex()}")

    if len(sys.argv) >= 3:
        out_dir = Path(sys.argv[2])
        out_dir.mkdir(parents=True, exist_ok=True)
        (out_dir / "kernel").write_bytes(data[k_off : k_off + hdr["kernel_size"]])
        (out_dir / "ramdisk.cpio.gz").write_bytes(ramdisk_bytes)
        ramdisk_dir = out_dir / "ramdisk"
        ramdisk_dir.mkdir(exist_ok=True)
        raw_cpio = gzip.decompress(ramdisk_bytes)
        subprocess.run(
            ["cpio", "-idm", "--no-absolute-filenames"],
            input=raw_cpio,
            cwd=str(ramdisk_dir),
            check=True,
            stderr=subprocess.DEVNULL,
        )
        print(f"Extracted kernel and ramdisk to {out_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

