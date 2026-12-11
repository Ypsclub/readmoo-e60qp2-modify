#!/usr/bin/env python3
"""
Builds a patched Android boot.img from Readmoo E60QP2's backed-up stock boot.img.
Patches the newc (070701) cpio stream in-memory so all original uid/gid/mode/symlinks
are preserved bit-for-bit identically, modifying ONLY default.prop and init.E60QP0.usb.rc.
"""

import argparse
import gzip
import hashlib
import struct
import sys
from pathlib import Path

BOOT_MAGIC = b"ANDROID!"
CPIO_MAGIC = b"070701"
ROOT_DIR = Path(__file__).resolve().parent


def align_up(n: int, align: int) -> int:
    return ((n + align - 1) // align) * align


def parse_cpio_newc(data: bytes) -> list[tuple[bytes, str, bytes]]:
    entries: list[tuple[bytes, str, bytes]] = []
    pos = 0
    while pos < len(data):
        if data[pos : pos + 6] != CPIO_MAGIC:
            raise ValueError(f"Unexpected cpio magic at offset {pos}: {data[pos:pos+6]!r}")
        hdr = data[pos : pos + 110]
        namesize = int(hdr[94:102], 16)
        filesize = int(hdr[54:62], 16)
        name_start = pos + 110
        name_bytes = data[name_start : name_start + namesize]
        name = name_bytes.rstrip(b"\x00").decode("utf-8", errors="surrogateescape")
        file_start = align_up(name_start + namesize, 4)
        file_data = data[file_start : file_start + filesize]
        entries.append((hdr, name, file_data))
        pos = align_up(file_start + filesize, 4)
        if name == "TRAILER!!!":
            break
    return entries


def build_cpio_newc(entries: list[tuple[bytes, str, bytes]]) -> bytes:
    chunks: list[bytes] = []
    for hdr, name, file_data in entries:
        name_bytes = name.encode("utf-8", errors="surrogateescape") + b"\x00"
        new_hdr = (
            hdr[:54]
            + f"{len(file_data):08x}".encode("ascii")
            + hdr[62:94]
            + f"{len(name_bytes):08x}".encode("ascii")
            + hdr[102:110]
        )
        assert len(new_hdr) == 110
        chunks.append(new_hdr)
        chunks.append(name_bytes)
        pad1 = align_up(110 + len(name_bytes), 4) - (110 + len(name_bytes))
        if pad1:
            chunks.append(b"\x00" * pad1)
        chunks.append(file_data)
        pad2 = align_up(len(file_data), 4) - len(file_data)
        if pad2:
            chunks.append(b"\x00" * pad2)
    return b"".join(chunks)


NEW_DEFAULT_PROP = b"""#
# ADDITIONAL_DEFAULT_PROPERTIES
#
persist.sys.strictmode.visual=0
persist.sys.strictmode.disable=1
ro.secure=0
ro.adb.secure=0
ro.allow.mock.location=0
ro.debuggable=1
persist.service.adb.enable=1
persist.sys.usb.config=mass_storage,adb
"""


def patch_usb_rc(raw: bytes) -> bytes:
    text = raw.decode("utf-8")
    old_block = """on property:sys.usb.config=mass_storage
    write /sys/class/android_usb/android0/enable 0
    write /sys/class/android_usb/android0/idVendor 1f85
    write /sys/class/android_usb/android0/idProduct 6a92
    write /sys/class/android_usb/android0/functions ${sys.usb.config}
    write /sys/class/android_usb/android0/enable 1
    setprop sys.usb.state ${sys.usb.config}"""
    new_block = """on property:sys.usb.config=mass_storage
    write /sys/class/android_usb/android0/enable 0
    write /sys/class/android_usb/android0/idVendor 1f85
    write /sys/class/android_usb/android0/idProduct 6a91
    write /sys/class/android_usb/android0/functions mass_storage,adb
    write /sys/class/android_usb/android0/enable 1
    start adbd
    setprop sys.usb.state ${sys.usb.config}"""
    if old_block not in text:
        raise ValueError("Expected mass_storage block not found in init.E60QP0.usb.rc")
    return text.replace(old_block, new_block, 1).encode("utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Build an ADB-enabled Readmoo E60QP2 boot.img from a backed-up stock boot.img."
    )
    parser.add_argument(
        "--input",
        "-i",
        type=Path,
        default=ROOT_DIR / "backups" / "mmcblk0p1_boot.img",
        help="Path to the backed-up stock boot.img (default: backups/mmcblk0p1_boot.img)",
    )
    parser.add_argument(
        "--output",
        "-o",
        type=Path,
        default=ROOT_DIR / "images" / "readmoo_e60qp2_adb_boot.img",
        help="Output path for the patched boot.img (default: images/readmoo_e60qp2_adb_boot.img)",
    )
    args = parser.parse_args()

    src: Path = args.input
    dst: Path = args.output
    if not src.is_file():
        raise FileNotFoundError(f"Stock boot image not found: {src}")
    dst.parent.mkdir(parents=True, exist_ok=True)

    data = src.read_bytes()
    if data[:8] != BOOT_MAGIC:
        raise ValueError("Invalid boot.img magic")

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
    assert second_size == 0 and header_version == 0

    k_off = page_size
    r_off = k_off + align_up(kernel_size, page_size)
    kernel_bytes = data[k_off : k_off + kernel_size]
    orig_ramdisk_gz = data[r_off : r_off + ramdisk_size]

    orig_cpio = gzip.decompress(orig_ramdisk_gz)
    entries = parse_cpio_newc(orig_cpio)

    patched_files: list[str] = []
    new_entries: list[tuple[bytes, str, bytes]] = []
    for hdr, name, fdata in entries:
        if name == "default.prop":
            new_entries.append((hdr, name, NEW_DEFAULT_PROP))
            patched_files.append(name)
        elif name == "init.E60QP0.usb.rc":
            new_entries.append((hdr, name, patch_usb_rc(fdata)))
            patched_files.append(name)
        else:
            new_entries.append((hdr, name, fdata))

    if sorted(patched_files) != ["default.prop", "init.E60QP0.usb.rc"]:
        raise RuntimeError(f"Unexpected patched files: {patched_files}")

    new_cpio = build_cpio_newc(new_entries)
    new_ramdisk_gz = gzip.compress(new_cpio, compresslevel=9, mtime=0)

    # Compute standard mkbootimg SHA1 id (stored at header offset 576..608)
    sha = hashlib.sha1()
    sha.update(kernel_bytes)
    sha.update(struct.pack("<I", kernel_size))
    sha.update(new_ramdisk_gz)
    sha.update(struct.pack("<I", len(new_ramdisk_gz)))
    sha.update(b"")
    sha.update(struct.pack("<I", 0))
    boot_id = sha.digest() + b"\x00" * 12

    new_header = bytearray(data[:page_size])
    struct.pack_into("<I", new_header, 16, len(new_ramdisk_gz))
    new_header[576:608] = boot_id

    out = bytearray()
    out.extend(new_header)
    out.extend(kernel_bytes)
    out.extend(b"\x00" * (align_up(len(kernel_bytes), page_size) - len(kernel_bytes)))
    out.extend(new_ramdisk_gz)
    out.extend(b"\x00" * (align_up(len(new_ramdisk_gz), page_size) - len(new_ramdisk_gz)))

    dst.write_bytes(bytes(out))
    print(f"Built {dst}: {len(out)} bytes (stock partition limit: 6258688 bytes)")
    print(f"Patched files: {patched_files}")
    print(f"Original ramdisk: {ramdisk_size} bytes -> Patched ramdisk: {len(new_ramdisk_gz)} bytes")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

