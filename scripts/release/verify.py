#!/usr/bin/env python3
"""Verify Gradle release outputs and stage a checksummed distribution."""

import argparse
import hashlib
import json
import re
import shutil
import struct
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZIP_DEFLATED, ZipFile, ZipInfo

if not __package__:
    sys.path.insert(0, str(Path(__file__).resolve().parents[2]))

from scripts import dev
from scripts.test import check_apk


DEFAULT_OUTPUT = dev.ROOT / "artifacts" / "release"
MAPPING = "mapping.txt"
SYMBOLS = "native-debug-symbols.zip"
CHECKSUMS = "SHA256SUMS"
BUNDLE_MAPPING = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"
BUNDLE_SYMBOLS = "BUNDLE-METADATA/com.android.tools.build.debugsymbols/"
JAR_SIGNATURE = re.compile(r"META-INF/(?:[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)", re.I)
PEM_CERTIFICATE = re.compile(r"-----BEGIN CERTIFICATE-----\n[A-Za-z0-9+/=\n]+-----END CERTIFICATE-----")


def apk_filename(output):
    metadata = output / "apk" / "release" / "output-metadata.json"
    try:
        data = json.loads(metadata.read_text(encoding="utf-8"))
        element, = data["elements"]
        name = element["outputFile"]
        if (data["variantName"] == "release" and data["artifactType"]["type"] == "APK"
                and element["type"] == "SINGLE" and re.fullmatch(r"[A-Za-z0-9_-]+\.apk", name)):
            return name
    except FileNotFoundError:
        raise dev.DevError(f"Missing Gradle release APK metadata: {metadata}. Build the release first.") from None
    except (KeyError, TypeError, ValueError):
        pass
    raise dev.DevError(f"Expected one release APK in {metadata}.")


def file_sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def zip_sha256(archive, name):
    with archive.open(name) as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def zip_files(archive):
    names = archive.namelist()
    if len(names) != len(set(names)):
        raise dev.DevError(f"Duplicate entry in {archive.filename}.")
    return {name for name in names if not name.endswith("/")}


def verify_bundle(apk, bundle, mapping):
    apk_names = zip_files(apk)
    bundle_names = zip_files(bundle)
    required = {"BundleConfig.pb", "base/manifest/AndroidManifest.xml", BUNDLE_MAPPING}
    for name in sorted(required):
        if name not in bundle_names or not bundle.getinfo(name).file_size:
            raise dev.DevError(f"App Bundle is missing {name}.")
    if zip_sha256(bundle, BUNDLE_MAPPING) != file_sha256(mapping):
        raise dev.DevError("Release mapping.txt differs from the App Bundle's R8 mapping.")

    # AGP packages the same R8 DEX and JNI payloads in the APK and the base module.
    for pattern, prefix, label in (
        (r"lib/[^/]+/[^/]+\.so", "base/", "native libraries"),
        (r"classes(?:[0-9]+)?\.dex", "base/dex/", "DEX files"),
    ):
        expected = {name for name in apk_names if re.fullmatch(pattern, name)}
        actual = {name.removeprefix(prefix) for name in bundle_names
                  if name.startswith(prefix) and re.fullmatch(pattern, name.removeprefix(prefix))}
        if not expected or actual != expected:
            raise dev.DevError(f"App Bundle {label} differ from the release APK.")
        for name in sorted(expected):
            if zip_sha256(apk, name) != zip_sha256(bundle, prefix + name):
                raise dev.DevError(f"App Bundle entry {prefix + name} differs from the release APK.")


def verify_bundle_metadata(bundle, report, aapt2, inspect_apk):
    # aapt2 reads the bundle's protobuf manifest and resources when given APK paths.
    with ZipFile(inspect_apk, "w") as archive:
        for name, entry in (("AndroidManifest.xml", "base/manifest/AndroidManifest.xml"),
                            ("resources.pb", "base/resources.pb")):
            if entry not in bundle.namelist() or not bundle.getinfo(entry).file_size:
                raise dev.DevError(f"App Bundle is missing {entry}.")
            with bundle.open(entry) as source, archive.open(name, "w") as target:
                shutil.copyfileobj(source, target)
    result = dev.invoke([aapt2, "dump", "badging", inspect_apk], capture=True, timeout=30)
    metadata, permissions = check_apk.read_badging(result.stdout)
    for field, value in {**metadata, "platform_permissions": permissions}.items():
        if value != report[field]:
            raise dev.DevError(f"App Bundle {field} is {value!r}, expected {report[field]!r} from the release APK.")


def readelf_path(sdk, ndk):
    root = sdk / "ndk" / ndk / "toolchains" / "llvm" / "prebuilt"
    paths = sorted(root.glob(f"*/bin/{dev.executable('llvm-readelf')}"))
    if len(paths) != 1 or not paths[0].is_file():
        raise dev.DevError(f"Expected llvm-readelf from the pinned NDK in {root}. {dev.SETUP_HINT}")
    return paths[0]


def elf_details(archive, entry, abi, readelf, scratch):
    # Debug-only ELF uses NOBITS for loadable sections. Validate its header and use NDK
    # tooling for section and note tables instead of treating it as an executable library.
    elf_class, machine = check_apk.ELF_ABIS[abi]
    with archive.open(entry) as source, scratch.open("wb") as target:
        header = source.read(20)
        if (len(header) != 20 or header[:7] != b"\x7fELF" + bytes((elf_class, 1, 1))
                or struct.unpack_from("<HH", header, 16) != (3, machine)):
            raise dev.DevError(f"{entry} is not a shared ELF for {abi}.")
        target.write(header)
        shutil.copyfileobj(source, target)
    result = dev.invoke([readelf, "-SWn", scratch], capture=True, timeout=30)
    build_id = re.search(r"\bBuild ID: ([0-9a-f]+)\b", result.stdout, re.I)
    line_table = re.search(r"\s+\.z?debug_line\s+PROGBITS\s+(?:[0-9a-f]+\s+){2}([0-9a-f]+)\s",
                           result.stdout, re.I)
    return build_id[1].lower() if build_id else None, bool(line_table and int(line_table[1], 16))


def symbol_entries(archive, prefix, abis):
    paths = {name.removeprefix(prefix): name for name in zip_files(archive) if name.startswith(prefix)}
    for name in sorted(paths):
        abi, separator, library = name.partition("/")
        if not separator or abi not in abis or not re.fullmatch(r"lib[\w.+-]+\.so\.dbg", library):
            raise dev.DevError(f"Unexpected release native symbol entry: {paths[name]}.")
    return paths


def verify_symbols(bundle, symbols, abis, readelf, scratch):
    embedded = symbol_entries(bundle, BUNDLE_SYMBOLS, abis)
    if symbols.is_file():
        with ZipFile(symbols) as external:
            separate = symbol_entries(external, "", abis)
            if embedded and (
                embedded.keys() != separate.keys() or any(
                    zip_sha256(bundle, entry) != zip_sha256(external, name)
                    for name, entry in sorted(embedded.items())
                )
            ):
                raise dev.DevError("Native symbols ZIP differs from the App Bundle's native symbols.")
            check_symbol_files(bundle, external, separate, bool(embedded), abis, readelf, scratch)
    else:
        check_symbol_files(bundle, bundle, embedded, True, abis, readelf, scratch)
        with ZipFile(symbols, "w") as external:
            for name, entry in sorted(embedded.items()):
                info = ZipInfo(name)
                info.compress_type = ZIP_DEFLATED
                with bundle.open(entry) as source, external.open(info, "w") as target:
                    shutil.copyfileobj(source, target)


def check_symbol_files(bundle, archive, entries, embedded, abis, readelf, scratch):
    for abi in abis:
        name = f"{abi}/{check_apk.BRIDGE}.dbg"
        if name not in entries:
            raise dev.DevError(f"Missing FULL native debug symbols for {abi}.")
    bundle_names = set(bundle.namelist())
    for name, entry in sorted(entries.items()):
        abi = name.split("/", 1)[0]
        library = "base/lib/" + name.removesuffix(".dbg")
        if library not in bundle_names:
            raise dev.DevError(f"Native symbols have no packaged library: {name}.")
        symbol_id, line_table = elf_details(archive, entry, abi, readelf, scratch)
        library_id, _ = elf_details(bundle, library, abi, readelf, scratch)
        if not line_table:
            raise dev.DevError(f"Missing DWARF line table in {name}.")
        if symbol_id != library_id or (not library_id and not embedded):
            raise dev.DevError(f"Native symbols have no matching GNU build ID for {name}.")


def verify_signatures(apk, bundle, signed, build_tools, java_bin, scratch):
    java = java_bin / dev.executable("java")
    jarsigner = [java_bin / dev.executable("jarsigner"), "-J-Duser.language=en", "-J-Duser.country=US",
                 "-verify", "-strict"]
    apksigner = build_tools / "lib" / "apksigner.jar"
    if not apksigner.is_file():
        raise dev.DevError(f"Missing pinned Android SDK tool: {apksigner}. {dev.SETUP_HINT}")
    result = dev.invoke([java, "-jar", apksigner, "verify", "--print-certs-pem", apk],
                        capture=True, timeout=60, check=signed)
    if not signed:
        for path in (apk, bundle):
            with ZipFile(path) as archive:
                if any(JAR_SIGNATURE.fullmatch(name) for name in archive.namelist()):
                    raise dev.DevError(f"Expected unsigned release artifacts. Found signing metadata in {path.name}.")
        errors = [line for line in result.stderr.splitlines() if line.startswith("ERROR:")]
        if result.returncode != 1 or errors != ["ERROR: Missing META-INF/MANIFEST.MF"]:
            raise dev.DevError("Expected an unsigned APK. Confirm the signing settings or pass --signed."
                               f"\n{result.stderr.strip() or result.stdout.strip()}")
        result = dev.invoke([*jarsigner, bundle], capture=True, timeout=60)
        if "jar is unsigned." not in result.stdout.splitlines():
            raise dev.DevError(f"Expected an unsigned App Bundle.\n{result.stdout.strip()}")
        return

    certificate, *other = PEM_CERTIFICATE.findall(result.stdout) or [None]
    if certificate is None or other:
        raise dev.DevError("Expected exactly one APK release signing certificate.")
    cert = scratch / "apk-signer.pem"
    cert.write_text(certificate + "\n", encoding="ascii")
    truststore = scratch / "app-bundle-verification.p12"
    # The temporary trust store holds only an APK public certificate. Its password is public.
    options = ["-keystore", truststore, "-storetype", "PKCS12", "-storepass", "changeit"]
    keytool = java_bin / dev.executable("keytool")
    dev.invoke([keytool, "-importcert", "-noprompt", "-alias", "release", "-file", cert, *options],
               capture=True, timeout=30)
    result = dev.invoke([*jarsigner, *options, bundle, "release"], capture=True, timeout=60)
    if "jar verified." not in result.stdout.splitlines():
        raise dev.DevError(f"App Bundle signature verification was incomplete.\n{result.stdout.strip()}")


def publish(stage, output):
    files = sorted(path for path in stage.iterdir() if path.name != CHECKSUMS)
    sums = {path.name: file_sha256(path) for path in files}
    checksum = stage / CHECKSUMS
    checksum.write_text("".join(f"{value}  {name}\n" for name, value in sums.items()),
                        encoding="ascii", newline="\n")
    sums[CHECKSUMS] = file_sha256(checksum)
    try:
        output.mkdir()
    except FileExistsError:
        if (not output.is_symlink() and output.is_dir()
                and {path.name for path in output.iterdir()} == sums.keys()
                and all(not (path := output / name).is_symlink() and path.is_file()
                        and file_sha256(path) == value for name, value in sums.items())):
            return
        raise dev.DevError(f"Release output already exists: {output}. Choose a new --output directory.") from None

    # Publish the checksum file last. A failed publication cannot be mistaken for a complete release.
    published = []
    try:
        for source in files:
            destination = output / source.name
            with source.open("rb") as data, destination.open("xb") as target:
                published.append(destination)
                shutil.copyfileobj(data, target)
        checksum.rename(output / CHECKSUMS)
    except BaseException:
        for path in published:
            path.unlink(missing_ok=True)
        try:
            output.rmdir()
        except OSError:
            pass
        raise


def verify_release(abis, preset, signed, output):
    outputs = dev.ANDROID / "app" / "build" / "outputs"
    apk_name = apk_filename(outputs)
    bundle_name = "app-release.aab"
    sources = {
        apk_name: outputs / "apk" / "release" / apk_name,
        bundle_name: outputs / "bundle" / "release" / bundle_name,
        MAPPING: outputs / "mapping" / "release" / MAPPING,
        SYMBOLS: outputs / "native-debug-symbols" / "release" / SYMBOLS,
        "LICENSE": dev.ROOT / "LICENSE",
        "NOTICE": dev.ROOT / "NOTICE",
        "THIRD-PARTY-NOTICES.txt": dev.ROOT / "docs" / "licenses" / "THIRD-PARTY-NOTICES.txt",
    }
    pins = dev.android_pins()
    sdk = dev.sdk_root()
    tools = sdk / "build-tools" / pins["buildTools"]
    aapt2 = check_apk.build_tool(tools, "aapt2")
    readelf = readelf_path(sdk, pins["ndk"])
    output = output.absolute()
    output.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix=".verify-release-", dir=output.parent) as temporary:
        scratch = Path(temporary)
        stage = scratch / "artifacts"
        stage.mkdir()
        for name, source in sources.items():
            if not source.is_file():
                if name == SYMBOLS and not source.exists():
                    continue
                raise dev.DevError(f"Missing release artifact: {source}. Build the release first.")
            before = source.stat()
            shutil.copyfile(source, stage / name)
            after = source.stat()
            if (before.st_ino, before.st_size, before.st_mtime_ns) != (after.st_ino, after.st_size, after.st_mtime_ns):
                raise dev.DevError(f"Release artifact changed during verification: {source}.")
        apk, bundle = stage / apk_name, stage / bundle_name
        report = check_apk.verify(apk, abis, preset, "release")
        with ZipFile(apk) as apk_zip, ZipFile(bundle) as bundle_zip:
            verify_bundle(apk_zip, bundle_zip, stage / MAPPING)
            verify_bundle_metadata(bundle_zip, report, aapt2, scratch / "bundle-base.apk")
            verify_symbols(bundle_zip, stage / SYMBOLS, abis, readelf, scratch / "native.elf")
        verify_signatures(apk, bundle, signed, tools, dev.java_home() / "bin", scratch)
        publish(stage, output)
    return output


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--signed", action="store_true", help="require APK and App Bundle signatures from the same key")
    parser.add_argument("--abis", type=dev.abi_option, default=",".join(dev.ABIS), metavar="ABI[,ABI...]",
                        help=f"match the selected ABIs (default {', '.join(dev.ABIS)})")
    parser.add_argument("--preset", choices=dev.PRESETS, help="defaults to config/template.toml")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT, help="defaults to artifacts/release")
    args = parser.parse_args(argv)
    try:
        output = verify_release(args.abis.split(","), args.preset, args.signed, args.output)
    except (dev.DevError, OSError, BadZipFile, ValueError, struct.error, RuntimeError) as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    print(f"Verified {'signed' if args.signed else 'unsigned'} release artifacts at {output}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
