#!/usr/bin/env python3
"""Verify the resolved ocs2 Android runtime pair and its pack in final APKs."""

import argparse
from hashlib import sha256
from io import BytesIO
import lzma
from pathlib import Path
import re
import struct
import sys
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_RUNTIME_DIR = ROOT / "build/ocs2-runtime"
ENGINE = "libcs2_player_android.so"
CXX = "libc++_shared.so"
LIBRARIES = (ENGINE, CXX)
RUNTIME_PROPERTIES = "runtime.properties"
BUILD_INFO = "BUILD_INFO.txt"
PACK_PATH = "assets/engine-runtime/ocs2.zip.xz"
ALLOWED_KEYS = {"release", ENGINE, CXX, "ocs2_commit"}
RELEASE_PATTERN = re.compile(r"(?:native-arm64-([0-9a-f]{7})-([0-9]+)|v(?:0|[1-9][0-9]*)(?:[.](?:0|[1-9][0-9]*)){2})")
MIN_PAGE_ALIGN = 16384
MAX_SECTION_BYTES = 64 * 1024 * 1024
MAX_SECTIONS = 1_000_000
REQUIRED_EXPORTS = (b"ANativeActivity_onCreate", b"android_main")


def _require_range(total: int, offset: int, size: int, what: str) -> None:
    if offset < 0 or size < 0 or offset > total or size > total - offset:
        raise ValueError(f"{what} is outside the file")


def _section_bytes(data: bytes, section: dict, what: str) -> bytes:
    _require_range(len(data), section["offset"], section["size"], what)
    if section["size"] > MAX_SECTION_BYTES:
        raise ValueError(f"{what} is too large")
    return data[section["offset"]:section["offset"] + section["size"]]


def _read_cstring(table: bytes, offset: int, what: str) -> bytes:
    if offset < 0 or offset >= len(table):
        raise ValueError(f"{what} offset is out of range")
    end = table.find(b"\x00", offset)
    if end < 0:
        raise ValueError(f"unterminated {what}")
    return table[offset:end]


def verify_elf(library: str, data: bytes, require_engine_symbols: bool) -> None:
    if len(data) < 64 or data[:4] != b"\x7fELF":
        raise ValueError(f"{library}: expected an ELF64 AArch64 shared library")
    if data[4] != 2 or data[5] != 1:
        raise ValueError(f"{library}: expected a 64-bit little-endian ELF")
    e_type, e_machine = struct.unpack_from("<HH", data, 16)
    if e_type != 3:
        raise ValueError(f"{library}: expected an ET_DYN shared library")
    if e_machine != 183:
        raise ValueError(f"{library}: expected AArch64 (EM_AARCH64)")
    e_phoff, e_shoff = struct.unpack_from("<QQ", data, 32)
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
    e_shentsize, e_shnum, _ = struct.unpack_from("<HHH", data, 58)
    if e_phnum == 0:
        raise ValueError(f"{library}: missing program headers")
    if e_phentsize != 56:
        raise ValueError(f"{library}: unsupported program header size {e_phentsize}")
    _require_range(len(data), e_phoff, e_phnum * 56, f"{library}: program header table")
    load_segments = 0
    for index in range(e_phnum):
        offset = e_phoff + index * 56
        p_type = struct.unpack_from("<I", data, offset)[0]
        if p_type != 1:
            continue
        load_segments += 1
        p_offset, p_vaddr = struct.unpack_from("<QQ", data, offset + 8)
        p_filesz, p_memsz = struct.unpack_from("<QQ", data, offset + 32)
        p_align = struct.unpack_from("<Q", data, offset + 48)[0]
        if p_align < MIN_PAGE_ALIGN:
            raise ValueError(
                f"{library}: PT_LOAD segment {index} p_align {p_align} is smaller than {MIN_PAGE_ALIGN}"
            )
        if p_align & (p_align - 1):
            raise ValueError(f"{library}: PT_LOAD segment {index} p_align is not a power of two")
        if p_filesz > p_memsz:
            raise ValueError(f"{library}: PT_LOAD segment {index} p_filesz exceeds p_memsz")
        if (p_vaddr - p_offset) % p_align:
            raise ValueError(
                f"{library}: PT_LOAD segment {index} p_vaddr is not congruent to p_offset modulo p_align"
            )
    if load_segments == 0:
        raise ValueError(f"{library}: missing PT_LOAD segment")
    if not require_engine_symbols:
        return

    if e_shentsize != 64:
        raise ValueError(f"{library}: unsupported section header size {e_shentsize}")
    if e_shnum == 0:
        if e_shoff == 0:
            raise ValueError(f"{library}: missing section headers")
        _require_range(len(data), e_shoff, 64, f"{library}: section header 0")
        section_count = struct.unpack_from("<Q", data, e_shoff + 32)[0]
    else:
        if e_shoff == 0:
            raise ValueError(f"{library}: missing section headers")
        section_count = e_shnum
    if section_count <= 0 or section_count > MAX_SECTIONS or section_count > len(data) // 64:
        raise ValueError(f"{library}: invalid section count {section_count}")
    _require_range(len(data), e_shoff, section_count * 64, f"{library}: section header table")
    sections = []
    for index in range(section_count):
        offset = e_shoff + index * 64
        sh_type = struct.unpack_from("<I", data, offset + 4)[0]
        sh_offset, sh_size = struct.unpack_from("<QQ", data, offset + 24)
        sh_link = struct.unpack_from("<I", data, offset + 40)[0]
        sh_entsize = struct.unpack_from("<Q", data, offset + 56)[0]
        sections.append({
            "type": sh_type,
            "offset": sh_offset,
            "size": sh_size,
            "link": sh_link,
            "entsize": sh_entsize,
        })

    dynsym = next((section for section in sections if section["type"] == 11), None)
    if dynsym is None:
        raise ValueError(f"{library}: missing SHT_DYNSYM section")
    if dynsym["link"] >= len(sections):
        raise ValueError(f"{library}: SHT_DYNSYM string table link is out of range")
    symbol_table = _section_bytes(data, dynsym, f"{library}: SHT_DYNSYM section")
    symbol_strings = _section_bytes(
        data, sections[dynsym["link"]], f"{library}: dynamic symbol string table"
    )
    if dynsym["entsize"] not in (0, 24):
        raise ValueError(f"{library}: unsupported SHT_DYNSYM entry size {dynsym['entsize']}")
    if len(symbol_table) % 24 != 0:
        raise ValueError(f"{library}: SHT_DYNSYM size is not a multiple of 24")
    found = set()
    for offset in range(0, len(symbol_table), 24):
        st_name = struct.unpack_from("<I", symbol_table, offset)[0]
        st_info = symbol_table[offset + 4]
        st_shndx = struct.unpack_from("<H", symbol_table, offset + 6)[0]
        if st_shndx == 0 or (st_info >> 4) == 0:
            continue
        name = _read_cstring(symbol_strings, st_name, f"{library}: dynamic symbol name")
        if name in REQUIRED_EXPORTS:
            found.add(name)
    missing = [name.decode("ascii") for name in REQUIRED_EXPORTS if name not in found]
    if missing:
        raise ValueError(f"{library}: SHT_DYNSYM is missing {', '.join(missing)}")

    dynamic = next((section for section in sections if section["type"] == 6), None)
    if dynamic is None:
        raise ValueError(f"{library}: missing SHT_DYNAMIC section")
    if dynamic["link"] >= len(sections):
        raise ValueError(f"{library}: SHT_DYNAMIC string table link is out of range")
    dynamic_entries = _section_bytes(data, dynamic, f"{library}: SHT_DYNAMIC section")
    dynamic_strings = _section_bytes(
        data, sections[dynamic["link"]], f"{library}: dynamic string table"
    )
    if dynamic["entsize"] not in (0, 16):
        raise ValueError(f"{library}: unsupported SHT_DYNAMIC entry size {dynamic['entsize']}")
    if len(dynamic_entries) % 16 != 0:
        raise ValueError(f"{library}: SHT_DYNAMIC size is not a multiple of 16")
    needed = set()
    for offset in range(0, len(dynamic_entries), 16):
        tag, value = struct.unpack_from("<QQ", dynamic_entries, offset)
        if tag == 0:
            break
        if tag == 1:
            needed.add(_read_cstring(dynamic_strings, value, f"{library}: DT_NEEDED name"))
    if CXX.encode("ascii") not in needed:
        raise ValueError(f"{library}: DT_NEEDED is missing {CXX}")


def read_runtime_properties(path: Path) -> dict:
    try:
        text = path.read_text(encoding="utf-8")
    except (OSError, UnicodeDecodeError) as error:
        raise ValueError(f"cannot read {path}: {error}") from error
    values = {}
    for number, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        key, separator, value = line.partition("=")
        if not separator:
            raise ValueError(f"line {number}: expected key=value")
        if key not in ALLOWED_KEYS:
            raise ValueError(f"line {number}: unexpected key {key!r}")
        if key in values:
            raise ValueError(f"line {number}: duplicate key {key!r}")
        values[key] = value
    if set(values) != ALLOWED_KEYS:
        missing = sorted(ALLOWED_KEYS - set(values))
        raise ValueError(f"expected exactly {sorted(ALLOWED_KEYS)}, missing {missing}")
    release_match = RELEASE_PATTERN.fullmatch(values["release"])
    if release_match is None:
        raise ValueError(f"invalid release {values['release']!r}")
    for library in LIBRARIES:
        if not re.fullmatch(r"[0-9a-f]{64}", values[library]):
            raise ValueError(f"invalid {library} SHA-256 {values[library]!r}")
    commit = values["ocs2_commit"]
    if not re.fullmatch(r"[0-9a-f]{7,40}", commit):
        raise ValueError(f"invalid ocs2_commit {commit!r}")
    prefix = release_match[1]
    if prefix is None and len(commit) != 40:
        raise ValueError("semantic releases require a full ocs2_commit")
    if prefix and not commit.startswith(prefix):
        raise ValueError(f"ocs2_commit {commit!r} does not match release {values['release']!r}")
    return values


def verify_build_info(runtime_dir: Path, release: str, commit: str) -> None:
    path = runtime_dir / BUILD_INFO
    if not path.exists() and release.startswith("native-arm64-"):
        return
    if not path.is_file():
        raise ValueError(f"{path} is not a file")
    try:
        text = path.read_text(encoding="utf-8")
    except (OSError, UnicodeDecodeError) as error:
        raise ValueError(f"cannot read {path}: {error}") from error
    commits = []
    for raw in text.splitlines():
        line = raw.strip()
        if not line.startswith("ocs2_commit:"):
            continue
        commits.append(line[len("ocs2_commit:"):].strip())
    if len(commits) != 1:
        raise ValueError("expected exactly one ocs2_commit line")
    value = commits[0]
    if not re.fullmatch(r"[0-9a-f]{40}", value):
        raise ValueError(f"invalid ocs2_commit {value!r}")
    release_match = RELEASE_PATTERN.fullmatch(release)
    if release_match is None or (release_match[1] and not value.startswith(release_match[1])):
        raise ValueError(f"ocs2_commit {value!r} does not match release {release!r}")
    if not value.startswith(commit):
        raise ValueError(f"ocs2_commit {value!r} does not match runtime metadata {commit!r}")


def load_library(path: Path, library: str, expected: str, engine: bool) -> bytes:
    try:
        data = path.read_bytes()
    except OSError as error:
        raise ValueError(
            f"cannot read {path}: {error}. Run ./gradlew fetchOcs2Runtime online first."
        ) from error
    actual = sha256(data).hexdigest()
    if actual != expected:
        raise ValueError(
            f"{library} SHA-256 mismatch: expected {expected}, got {actual}. "
            "Run ./gradlew fetchOcs2Runtime online first."
        )
    verify_elf(library, data, engine)
    return data


def verify_apk(apk: Path, properties: dict, libraries: dict) -> None:
    try:
        package = ZipFile(apk)
    except (OSError, BadZipFile) as error:
        raise ValueError(f"cannot open APK: {error}") from error
    with package:
        names = package.namelist()
        leaked = sorted({
            name for name in names
            if name.startswith("lib/") and Path(name).name in LIBRARIES
        })
        if leaked:
            raise ValueError(
                f"{', '.join(LIBRARIES)} must only ship in the runtime pack, found {leaked}"
            )
        if names.count(PACK_PATH) != 1:
            raise ValueError(f"expected one {PACK_PATH} in the APK, found {names.count(PACK_PATH)}")
        try:
            packed = package.read(PACK_PATH)
        except (KeyError, OSError, BadZipFile) as error:
            raise ValueError(f"cannot read {PACK_PATH}: {error}") from error
    try:
        container = lzma.decompress(packed)
    except (lzma.LZMAError, EOFError) as error:
        raise ValueError(f"invalid LZMA2 runtime pack: {error}") from error
    try:
        runtime = ZipFile(BytesIO(container))
    except BadZipFile as error:
        raise ValueError(f"invalid zip runtime pack: {error}") from error
    with runtime:
        entries = runtime.namelist()
        if len(entries) != len(LIBRARIES) or set(entries) != set(LIBRARIES):
            raise ValueError(
                f"expected exactly {sorted(LIBRARIES)} in the runtime pack, found {entries}"
            )
        for library in LIBRARIES:
            try:
                content = runtime.read(library)
            except (KeyError, OSError, BadZipFile) as error:
                raise ValueError(f"cannot read {library} from runtime pack: {error}") from error
            actual = sha256(content).hexdigest()
            if actual != properties[library]:
                raise ValueError(
                    f"{library} SHA-256 mismatch in runtime pack: expected "
                    f"{properties[library]}, got {actual}"
                )
            verify_elf(library, content, library == ENGINE)
            if content != libraries[library]:
                raise ValueError(
                    f"{library} in runtime pack does not match the verified runtime library"
                )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apks", nargs="*", type=Path, help="APK(s) to verify")
    parser.add_argument(
        "--apk",
        dest="apk_options",
        action="append",
        default=[],
        type=Path,
        help="also verify the APK's ocs2 runtime pack (repeatable)",
    )
    parser.add_argument(
        "--runtime-dir",
        type=Path,
        default=DEFAULT_RUNTIME_DIR,
        help=f"resolved runtime directory (default: {DEFAULT_RUNTIME_DIR})",
    )
    args = parser.parse_args()
    runtime_dir = args.runtime_dir
    properties_path = runtime_dir / RUNTIME_PROPERTIES
    try:
        properties = read_runtime_properties(properties_path)
    except ValueError as error:
        print(
            f"Invalid OCS2 runtime metadata {properties_path}: {error}. "
            "Run ./gradlew fetchOcs2Runtime online first.",
            file=sys.stderr,
        )
        return 1
    release = properties["release"]
    commit = properties["ocs2_commit"]
    try:
        libraries = {}
        libraries[ENGINE] = load_library(
            runtime_dir / "arm64-v8a" / ENGINE, ENGINE, properties[ENGINE], True
        )
        libraries[CXX] = load_library(
            runtime_dir / "arm64-v8a" / CXX, CXX, properties[CXX], False
        )
        verify_build_info(runtime_dir, release, commit)
    except ValueError as error:
        print(f"Invalid OCS2 runtime in {runtime_dir}: {error}", file=sys.stderr)
        return 1
    engine_sha256 = properties[ENGINE]
    cxx_sha256 = properties[CXX]
    apks = list(args.apks) + list(args.apk_options)
    for apk in apks:
        try:
            verify_apk(apk, properties, libraries)
        except (OSError, ValueError, BadZipFile, lzma.LZMAError, EOFError) as error:
            print(f"Invalid OCS2 APK runtime pack in {apk}: {error}", file=sys.stderr)
            return 1
        print(
            f"{apk}: verified OCS2 runtime pack ({release}, "
            f"engine SHA-256 {engine_sha256}, libc++ SHA-256 {cxx_sha256})"
        )
    suffix = f", verified {len(apks)} APK pack(s)" if apks else ""
    print(
        f"Verified OCS2 ARM64 runtime for {release} (ocs2_commit {commit}, "
        f"engine SHA-256 {engine_sha256}, libc++ SHA-256 {cxx_sha256}{suffix})."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
