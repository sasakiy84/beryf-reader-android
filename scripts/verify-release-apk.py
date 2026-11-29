#!/usr/bin/env python3
"""Check the OCR assets and native libraries that will ship in a signed APK."""

import hashlib
import struct
import sys
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile


def verify_native_alignment(name, image):
    if image[:6] != b"\x7fELF\x02\x01":
        raise ValueError(f"{name} is not a little-endian 64-bit ELF library")
    offset = struct.unpack_from("<Q", image, 32)[0]
    entry_size, count = struct.unpack_from("<HH", image, 54)
    for index in range(count):
        header = offset + index * entry_size
        if struct.unpack_from("<I", image, header)[0] == 1:
            alignment = struct.unpack_from("<Q", image, header + 48)[0]
            if alignment < 16384:
                raise ValueError(f"{name} does not support 16 KB pages")


def verify_apk(apk):
    expected = Path("app/src/main/assets/ocr-models.sha256").read_text().splitlines()
    with ZipFile(apk) as archive:
        for line in expected:
            checksum, path = line.split()
            name = "assets/" + path
            with archive.open(name) as asset:
                if hashlib.file_digest(asset, "sha256").hexdigest() != checksum:
                    raise ValueError(f"Invalid OCR asset {name}")
            if name.endswith(".onnx") and archive.getinfo(name).compress_type != ZIP_STORED:
                raise ValueError(f"{name} must be directly mappable")

        libraries = {
            name for name in archive.namelist()
            if name.startswith("lib/") and name.endswith(".so")
        }
        onnx = {"lib/arm64-v8a/libonnxruntime.so", "lib/arm64-v8a/libonnxruntime4j_jni.so"}
        if not onnx <= libraries or any(not name.startswith("lib/arm64-v8a/") for name in libraries):
            raise ValueError("Release must include the arm64 ONNX Runtime libraries")
        for name in sorted(libraries):
            verify_native_alignment(name, archive.read(name))


if __name__ == "__main__":
    verify_apk(sys.argv[1])
    print("Verified embedded OCR models, arm64 ONNX Runtime, and 16 KB library alignment.")
