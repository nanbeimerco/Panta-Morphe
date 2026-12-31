#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Build and check the optional RomanNet kernel with Android NDK r30."""
import argparse
import hashlib
import platform
import re
import subprocess
import tempfile
from pathlib import Path


def build(ndk, destination):
    host = platform.system().lower()
    suffix = ".exe" if host == "windows" else ""
    tools = ndk / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin"
    source = Path(__file__).with_name("roman_arm64.c")
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as folder:
        result = Path(folder) / "libpanta_roman.so"
        subprocess.run([
            tools / ("clang" + suffix), "--target=aarch64-linux-android26",
            "-std=c11", "-O3", "-fPIC", "-shared", "-ffp-contract=off", "-fno-fast-math",
            "-Werror", "-Wall", "-Wextra", "-Wconversion", "-fvisibility=hidden",
            "-fstack-protector-strong", "-D_FORTIFY_SOURCE=2",
            "-Wl,-z,relro,-z,now,-z,noexecstack,-z,max-page-size=16384,-z,common-page-size=16384,"
            "-z,defs,-soname,libpanta_roman.so,--build-id=sha1,-s", "-o", result, source,
        ], check=True)
        headers = subprocess.check_output([
            tools / ("llvm-readelf" + suffix), "-h", "-l", "-W", "-d", "-s", result
        ], text=True)
        required = ["AArch64", "Java_dev_mozkey_bridge_RomanNet_inferArm64", "GNU_RELRO", "BIND_NOW"]
        loads = [line for line in headers.splitlines() if line.strip().startswith("LOAD ")]
        if (not all(tag in headers for tag in required) or re.search("TEXTREL|RWE", headers)
                or not loads or any(line.split()[-1] != "0x4000" for line in loads)):
            raise RuntimeError("Unexpected ELF headers or page alignment")
        assembly = subprocess.check_output([tools / ("llvm-objdump" + suffix), "-d", result], text=True)
        if re.search(r"\bf(madd|mla|mls|msub)\b", assembly):
            raise RuntimeError("Fused operations change the model's rounding")
        result.replace(destination)
    print(hashlib.sha256(destination.read_bytes()).hexdigest(), destination.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ndk", type=Path)
    parser.add_argument("--output", type=Path, help="Alternate library path for isolated benchmarks")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    build(args.ndk, args.output or root / "patches/src/main/resources/panta/libs/arm64-v8a/libpanta_roman.so")
