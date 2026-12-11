#!/usr/bin/env python3
"""
Read-only USB hotplug & bootloader window monitor for Readmoo E60QP2 (Netronix EVK_MX6SL).
Polls /sys/bus/usb/devices at 100ms intervals so brief U-Boot Fastboot / SDP / ADB windows
are captured accurately without writing anything to the device.
"""

import argparse
import glob
import os
import subprocess
import sys
import time
from pathlib import Path

USB_SYSFS = Path("/sys/bus/usb/devices")


def read_text(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8", errors="replace").strip()
    except OSError:
        return ""


def snapshot_usb() -> dict[str, dict]:
    devices: dict[str, dict] = {}
    for entry in sorted(USB_SYSFS.iterdir()):
        vid = read_text(entry / "idVendor")
        pid = read_text(entry / "idProduct")
        if not vid or not pid:
            continue
        dev_name = entry.name
        ifaces = []
        for iface_dir in sorted(USB_SYSFS.glob(f"{dev_name}:*")):
            cls = read_text(iface_dir / "bInterfaceClass")
            sub = read_text(iface_dir / "bInterfaceSubClass")
            proto = read_text(iface_dir / "bInterfaceProtocol")
            iname = read_text(iface_dir / "interface")
            ifaces.append(f"{cls}/{sub}/{proto}" + (f" ({iname})" if iname else ""))
        devices[dev_name] = {
            "vid": vid.lower(),
            "pid": pid.lower(),
            "manufacturer": read_text(entry / "manufacturer"),
            "product": read_text(entry / "product"),
            "serial": read_text(entry / "serial"),
            "interfaces": ifaces,
        }
    return devices


def classify_device(info: dict) -> list[str]:
    tags: list[str] = []
    vid_pid = f"{info['vid']}:{info['pid']}"
    if info["vid"] == "1f85":
        tags.append("NETRONIX")
    elif info["vid"] == "18d1":
        tags.append("GOOGLE_ANDROID")
    elif info["vid"] == "15a2":
        tags.append("NXP_FREESCALE_SDP")

    for iface in info["interfaces"]:
        if iface.startswith("ff/42/03"):
            tags.append("FASTBOOT_INTERFACE")
        elif iface.startswith("ff/42/01"):
            tags.append("ADB_INTERFACE")
        elif iface.startswith("08/06/50"):
            tags.append("MASS_STORAGE")
        elif iface.startswith("03/"):
            tags.append("HID_OR_SDP")
    if vid_pid in ("18d1:0d02", "18d1:d00d", "1f85:6a91"):
        tags.append("KNOWN_FASTBOOT_ID")
    return tags


def format_device(dev_name: str, info: dict) -> str:
    tags = classify_device(info)
    tag_str = f" [{' | '.join(tags)}]" if tags else ""
    ifaces = ", ".join(info["interfaces"]) if info["interfaces"] else "none"
    return (
        f"{dev_name} {info['vid']}:{info['pid']}{tag_str} "
        f"mfg={info['manufacturer']!r} prod={info['product']!r} "
        f"serial={info['serial']!r} ifaces=[{ifaces}]"
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Read-only USB boot window watcher")
    parser.add_argument("--duration", type=float, default=60.0, help="Watch duration in seconds")
    parser.add_argument("--interval", type=float, default=0.1, help="Polling interval in seconds")
    parser.add_argument("--log", type=str, default="usb_probe.log", help="Log output path")
    args = parser.parse_args()

    start = time.monotonic()
    prev = snapshot_usb()
    lines: list[str] = []

    def emit(msg: str) -> None:
        ts = time.monotonic() - start
        line = f"[{ts:6.2f}s] {msg}"
        print(line, flush=True)
        lines.append(line)

    emit(f"Starting read-only USB watch for {args.duration:.1f}s (baseline: {len(prev)} devices)")
    for dev_name, info in prev.items():
        emit(f"BASELINE: {format_device(dev_name, info)}")

    try:
        while time.monotonic() - start < args.duration:
            cur = snapshot_usb()
            for dev_name, info in cur.items():
                if dev_name not in prev or prev[dev_name] != info:
                    action = "APPEARED" if dev_name not in prev else "CHANGED"
                    emit(f"{action}: {format_device(dev_name, info)}")
                    tags = classify_device(info)
                    if "FASTBOOT_INTERFACE" in tags or "KNOWN_FASTBOOT_ID" in tags:
                        try:
                            out = subprocess.run(
                                ["fastboot", "devices", "-l"],
                                capture_output=True,
                                text=True,
                                timeout=2,
                            )
                            emit(f"FASTBOOT CHECK: rc={out.returncode} out={out.stdout.strip()!r} err={out.stderr.strip()!r}")
                        except Exception as exc:
                            emit(f"FASTBOOT CHECK ERROR: {exc}")
            for dev_name, info in prev.items():
                if dev_name not in cur:
                    emit(f"REMOVED: {dev_name} {info['vid']}:{info['pid']}")
            prev = cur
            time.sleep(args.interval)
    except KeyboardInterrupt:
        emit("Stopped by user")

    emit("Watch complete.")
    Path(args.log).write_text("\n".join(lines) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

