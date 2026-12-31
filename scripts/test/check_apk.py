#!/usr/bin/env python3
"""Verify a template APK's metadata, native libraries, and packaging."""

import argparse
import json
import os
import re
import struct
import sys
from collections import Counter
from pathlib import Path
from zipfile import BadZipFile, ZIP_STORED, ZipFile

if not __package__:
    sys.path.insert(0, str(Path(__file__).resolve().parents[2]))

from scripts import dev


VARIANTS = {
    "debug": (".debug", "-debug"),
    "benchmark": (".benchmark", "-benchmark"),
    "release": ("", ""),
}
MODULES = {"storage", "images", "network", "links", "notifications"}
MODULE_PERMISSIONS = {
    "network": {"android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"},
    "notifications": {"android.permission.POST_NOTIFICATIONS"},
}
BRIDGE = "libnative_bridge.so"
ELF_ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86_64": (2, 62)}
ELF_HEADERS = {1: struct.Struct("<16sHHIIIIIHHHHHH"), 2: struct.Struct("<16sHHIQQQIHHHHHH")}
ELF_PROGRAM_HEADERS = {1: struct.Struct("<IIIIIIII"), 2: struct.Struct("<IIQQQQQQ")}
PAGE_SIZE = 16 * 1024


def expected_metadata(preset, variant, pins):
    template = dev.read_toml(dev.ROOT / "config" / "template.toml")
    defaults = dev.read_toml(dev.ROOT / "config" / "defaults.toml")
    preset = preset or template.get("preset")
    profiles = defaults.get("profiles")
    profile = profiles.get(preset) if isinstance(profiles, dict) and preset in dev.PRESETS else None
    if not isinstance(profile, list) or any(
        not isinstance(name, str) or name not in MODULES for name in profile
    ):
        raise dev.DevError(f"Invalid profile {preset!r} in the template configuration.")
    overrides = template.get("modules", {})
    if not isinstance(overrides, dict) or any(
        name not in MODULES or not isinstance(enabled, bool) for name, enabled in overrides.items()
    ):
        raise dev.DevError("Expected known module names and booleans in template.toml [modules].")
    modules = sorted(name for name in MODULES if overrides.get(name, name in profile))
    permissions = sorted({
        permission for name in modules for permission in MODULE_PERMISSIONS.get(name, ())
    })

    package, version, code = (template.get(key) for key in ("package", "version", "version_code"))
    if (
        not isinstance(package, str)
        or not re.fullmatch(r"[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+", package)
        or not isinstance(version, str) or not version.strip()
        or type(code) is not int or not 1 <= code <= 2_100_000_000
    ):
        raise dev.DevError("Invalid package, version, or version_code in config/template.toml.")
    package_suffix, version_suffix = VARIANTS[variant]
    metadata = {
        "application_id": package + package_suffix,
        "version_name": version + version_suffix,
        "version_code": code,
    }
    for key, pin in (("min_sdk", "minSdk"), ("target_sdk", "targetSdk"), ("compile_sdk", "compileSdk")):
        if not isinstance(value := pins.get(pin), str) or not re.fullmatch(r"[1-9][0-9]*", value):
            raise dev.DevError(f"Invalid {pin} in android/gradle/libs.versions.toml.")
        metadata[key] = int(value)
    return preset, modules, permissions, metadata


def build_tool(directory, name):
    tool = directory / dev.executable(name)
    if not tool.is_file():
        raise dev.DevError(f"Missing pinned Android SDK tool: {tool}. {dev.SETUP_HINT}")
    return tool


def read_badging(output):
    def field(text, pattern, name):
        matches = re.findall(pattern, text, re.MULTILINE)
        if len(matches) != 1:
            raise dev.DevError(f"Missing or malformed {name} in aapt2 badging.")
        return matches[0]

    package_line = field(output, r"^(package: .+)$", "package")

    def package_field(name, value_format):
        return field(package_line, rf"(?:^|\s){name}='({value_format})'(?=\s|$)", name)

    def sdk_field(name):
        return int(field(output, rf"^{name}:'([0-9]+)'$", name))

    metadata = {
        "application_id": package_field("name", "[^']+"),
        "version_name": package_field("versionName", "[^']+"),
        "version_code": int(package_field("versionCode", "[0-9]+")),
        "min_sdk": sdk_field("(?:minSdkVersion|sdkVersion)"),
        "target_sdk": sdk_field("targetSdkVersion"),
        "compile_sdk": int(package_field("compileSdkVersion", "[0-9]+")),
    }
    permissions = set()
    for line in output.splitlines():
        if not line.startswith("uses-permission"):
            continue
        match = re.match(r"uses-permission(?:-sdk-[0-9]+)?: name='([^']+)'(?: |$)", line)
        if match is None:
            raise dev.DevError(f"Malformed permission in aapt2 badging: {line}")
        if match[1].startswith("android.permission."):
            permissions.add(match[1])
    return metadata, sorted(permissions)


def check_elf(archive, entry, abi, page_check):
    elf_class, machine = ELF_ABIS[abi]
    header = ELF_HEADERS[elf_class]
    program_header = ELF_PROGRAM_HEADERS[elf_class]
    with archive.open(entry) as library:
        raw = library.read(header.size)
        if len(raw) != header.size or raw[:7] != b"\x7fELF" + bytes((elf_class, 1, 1)):
            raise dev.DevError(f"{entry.filename} is not a little-endian ELF for {abi}.")
        (_, kind, actual_machine, version, _, phoff, _, _, ehsize, phsize, phnum,
         _, _, _) = header.unpack(raw)
        if kind != 3 or actual_machine != machine or version != 1:
            raise dev.DevError(f"{entry.filename} is not a shared ELF library for {abi}.")
        # Program headers precede the segments in the libraries produced by the NDK linker.
        if (
            ehsize != header.size or phsize != program_header.size or not 0 < phnum < 0xFFFF
            or phoff < ehsize or phoff + phsize * phnum > min(entry.file_size, 1024 * 1024)
        ):
            raise dev.DevError(f"Invalid ELF program header table in {entry.filename}.")
        library.seek(phoff)
        has_load = False
        for _ in range(phnum):
            fields = program_header.unpack(library.read(phsize))
            if fields[0] != 1:  # PT_LOAD
                continue
            has_load = True
            if elf_class == 2:
                _, _, offset, address, _, file_size, memory_size, alignment = fields
            else:
                _, offset, address, _, file_size, memory_size, _, alignment = fields
            if file_size > memory_size or offset + file_size > entry.file_size:
                raise dev.DevError(f"Invalid ELF load segment bounds in {entry.filename}.")
            if page_check and elf_class == 2 and (
                alignment < PAGE_SIZE or alignment & (alignment - 1)
                or (address - offset) % alignment
            ):
                raise dev.DevError(f"{entry.filename} has a load segment without 16 KiB ELF alignment.")
        if not has_load:
            raise dev.DevError(f"No ELF load segments in {entry.filename}.")


def check_native(apk, abis, page_check):
    results = []
    bridges = set()
    with ZipFile(apk) as archive:
        entries = archive.infolist()
        duplicates = sorted(name for name, count in Counter(item.filename for item in entries).items()
                            if count > 1)
        if duplicates:
            raise dev.DevError(f"Duplicate APK entry: {duplicates[0]}")
        for entry in entries:
            if entry.is_dir():
                continue
            name = entry.filename
            parts = name.split("/")
            if parts[0] != "lib":
                if parts[-1] == BRIDGE:
                    raise dev.DevError(f"Unexpected native bridge path: {name}")
                continue
            if len(parts) != 3 or parts[1] not in abis:
                raise dev.DevError(f"Unexpected APK native entry: {name}")
            _, abi, library = parts
            if not library.endswith(".so"):
                continue
            if page_check and entry.compress_type != ZIP_STORED:
                raise dev.DevError(f"{name} must be uncompressed for native ZIP alignment.")
            check_elf(archive, entry, abi, page_check)
            if library == BRIDGE:
                bridges.add(abi)
            results.append({
                "path": name,
                "abi": abi,
                "uncompressed_bytes": entry.file_size,
                "compressed_bytes": entry.compress_size,
            })
    missing = sorted(set(abis) - bridges)
    if missing:
        raise dev.DevError(f"Missing {BRIDGE} for {', '.join(missing)}.")
    return sorted(results, key=lambda library: library["path"])


def verify(apk, abis, preset, variant):
    if not apk.is_file():
        raise dev.DevError(f"APK file does not exist: {apk}")
    apk = apk.resolve()
    original = apk.stat()
    pins = dev.android_pins()
    preset, modules, expected_permissions, expected = expected_metadata(preset, variant, pins)
    tool_dir = dev.sdk_root() / "build-tools" / pins["buildTools"]
    aapt2 = build_tool(tool_dir, "aapt2")
    output = dev.invoke([aapt2, "dump", "badging", apk], capture=True, timeout=30)
    actual, permissions = read_badging(output.stdout)
    for field, value in expected.items():
        if actual[field] != value:
            raise dev.DevError(f"APK {field} is {actual[field]!r}, expected {value!r}.")
    if permissions != expected_permissions:
        raise dev.DevError(f"APK platform permissions are {permissions}, expected {expected_permissions}.")

    page_check = variant in ("benchmark", "release")
    native = check_native(apk, abis, page_check)
    if page_check:
        zipalign = build_tool(tool_dir, "zipalign")
        output = dev.invoke([zipalign, "-c", "-P", "16", "-v", "4", apk], capture=True, timeout=30)
        if output.stdout.splitlines()[-1:] != ["Verification successful"]:
            raise dev.DevError("Missing verification result from zipalign.")
    final = apk.stat()
    if not os.path.samestat(original, final) or (original.st_size, original.st_mtime_ns) != (
        final.st_size, final.st_mtime_ns
    ):
        raise dev.DevError(f"APK changed during verification: {apk}")
    return {
        "apk_path": str(apk),
        "apk_bytes": final.st_size,
        "preset": preset,
        "variant": variant,
        "configured_modules": modules,
        "platform_permissions": permissions,
        "native_libraries": native,
        **actual,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--abis", type=dev.abi_option, metavar="ABI[,ABI...]", required=True,
                        help=f"match the selected ABIs ({', '.join(dev.ABIS)})")
    parser.add_argument("--preset", choices=dev.PRESETS, help="defaults to config/template.toml")
    parser.add_argument("--variant", choices=VARIANTS, default="debug", help="defaults to debug")
    parser.add_argument("--json", action="store_true", help="print verified metadata and sizes as JSON")
    args = parser.parse_args(argv)
    try:
        report = verify(args.apk, args.abis.split(","), args.preset, args.variant)
    except (dev.DevError, OSError, BadZipFile, ValueError, struct.error, RuntimeError) as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    if args.json:
        print(json.dumps(report, indent=2))
    else:
        print(f"{report['application_id']} ({report['preset']} {report['variant']}): "
              f"{report['apk_bytes']} APK bytes")
        for library in report["native_libraries"]:
            print(f"  {library['path']}: {library['uncompressed_bytes']} bytes "
                  f"({library['compressed_bytes']} ZIP bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
