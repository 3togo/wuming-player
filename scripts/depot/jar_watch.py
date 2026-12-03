#!/usr/bin/env python3
"""Watch a CatVod/TVBox spider JAR for structural changes.

Each run records an immutable snapshot of one artifact and reports what changed
against the previous snapshot: container fingerprint, ABI set, native libraries,
DEX class list and the cloud-drive provider classes that OpenDrive compatibility
depends on.

The tool never executes the JAR, never loads a DEX and never signs in to a
provider. It downloads, hashes and reads structure only. That is a deliberate
limit: a structural change is a reason to look, not proof that playback broke.

Usage:
    python3 scripts/depot/jar_watch.py --config http://www.example.cc/tv --label example
    python3 scripts/depot/jar_watch.py --jar /path/to/spider.jar --label example
    python3 scripts/depot/jar_watch.py --config-file local-config.json --no-save

Exit codes:
    0   snapshot recorded, nothing changed (or first run)
    2   source unreachable or not a configuration document
    3   pinned digest does not match the downloaded artifact
    10  artifact changed since the previous snapshot
"""

from __future__ import annotations

import argparse
import contextlib
import http.client
import io
import math
import tempfile
import datetime as _dt
import hashlib
import json
import lzma
import pathlib
import re
import struct
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile
import zlib

from validate_depot import atomic_write_json, request_url

USER_AGENT = "TVBox-Desktop/0.1"
DEFAULT_REGISTRY = pathlib.Path.home() / ".local" / "state" / "wuming" / "jar-watch"
DEFAULT_OUT = DEFAULT_REGISTRY / "reports"
DEFAULT_CACHE = pathlib.Path.home() / ".cache" / "tvbox-desktop" / "guarded-spiders"

SPIDER_PREFIX = "com/github/catvod/"
MAX_CLASSES = 20000
MAX_STRINGS = 2_000_000
MAX_ARTIFACT_BYTES = 64 * 1024 * 1024
MAX_CONFIG_BYTES = 2 * 1024 * 1024
MAX_EXPANDED_BYTES = 128 * 1024 * 1024
MAX_ZIP_ENTRIES = 100_000

CLOUD_HINTS = (
    "aliyun", "alipan", "aliyundrive", "quark", "ucpan", "ucdrive",
    "baidu", "tianyi", "pikpak", "opendrive", "clouddrive", "sharelink",
    "115pan", "115drive", "115cloud", "cloud115", "panso", "mydrive",
)
# CatVod providers use short class names: Cloud_ali, Cloud_uc, Pan, YpanSo.
CLOUD_NAMES = (
    re.compile(r"^cloud(_|-)?(ali|uc|quark|baidu|pan|drive)?"),
    re.compile(r"^[a-z]?pan(so)?$"),
    re.compile(r"^(ali|uc)(pan|drive)$"),
    re.compile(r"^(baidu|quark|tianyi|pikpak|115|189)(pan|drive)?$"),
)
# Numeric service names only count alongside a drive word: "Pan115" does,
# "Lambda115" does not.
CLOUD_NUMBERED = re.compile(r"(?=.*(?:115|189))(?=.*(?:pan|drive|disk|yun|cloud))")


class FetchError(RuntimeError):
    """The source could not be read as a configuration or artifact."""


class PinMismatch(RuntimeError):
    """The downloaded artifact does not match the digest the configuration declares."""


def iso_now() -> str:
    return _dt.datetime.now(_dt.timezone.utc).replace(microsecond=0).isoformat()


def slugify(value: str) -> str:
    slug = re.sub(r"[^0-9a-zA-Z\u4e00-\u9fff]+", "-", value).strip("-").lower()
    return slug or "artifact"


def safe_origin(value: str | None) -> str | None:
    """Keep signed locators and URL credentials out of reports and errors."""
    if not value:
        return value
    parsed = urllib.parse.urlsplit(value)
    if parsed.scheme in ("http", "https"):
        return f"{parsed.scheme}://{parsed.hostname}/…"
    return pathlib.Path(value).name


def read_file(path: pathlib.Path, limit: int = MAX_ARTIFACT_BYTES) -> bytes:
    with path.open("rb") as stream:
        content = stream.read(limit + 1)
    if len(content) > limit:
        raise FetchError(f"{path.name} exceeds the {limit}-byte input limit")
    return content


def fetch(url: str, timeout: float, limit: int = MAX_ARTIFACT_BYTES) -> tuple[bytes, str]:
    if urllib.parse.urlsplit(url).scheme not in ("http", "https"):
        raise FetchError("network inputs require an HTTP(S) URL")
    request = urllib.request.Request(request_url(url), headers={"User-Agent": USER_AGENT})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            content = response.read(limit + 1)
            if len(content) > limit:
                raise FetchError(f"{safe_origin(url)} exceeds the {limit}-byte input limit")
            return content, response.geturl()
    except urllib.error.HTTPError as error:
        error.close()
        raise FetchError(f"HTTP {error.code} for {safe_origin(url)}; no artifact verdict") from error
    except (urllib.error.URLError, TimeoutError, OSError, http.client.HTTPException) as error:
        raise FetchError(f"cannot read {safe_origin(url)} ({type(error).__name__})") from error


def parse_config(raw: bytes, origin: str) -> dict:
    text = raw.lstrip()
    if not text:
        raise FetchError(f"{safe_origin(origin)} returned an empty body")
    if text[:1] == b"<":
        head = text[:80].decode("utf-8", "replace").replace("\n", " ")
        raise FetchError(f"{safe_origin(origin)} returned HTML, not a configuration: {head}")
    try:
        document = json.loads(text.decode("utf-8-sig"))
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise FetchError(f"{safe_origin(origin)} is not JSON: {error}") from error
    if not isinstance(document, dict):
        raise FetchError(f"{safe_origin(origin)} is not a configuration object")
    return document


def split_pin(value: str) -> tuple[str, str | None, str | None]:
    """Accept an absent pin or one complete, supported digest declaration."""
    parts = [part.strip() for part in value.split(";")]
    if len(parts) == 1:
        return parts[0], None, None
    if len(parts) < 3 or parts[1].lower() not in ("md5", "sha256", "sha-256"):
        raise FetchError("spider pin must declare md5 or sha256 and a complete hexadecimal digest")
    algorithm = "md5" if parts[1].lower() == "md5" else "sha256"
    digest = parts[2].lower()
    if not re.fullmatch(r"[0-9a-f]{%d}" % (32 if algorithm == "md5" else 64), digest):
        raise FetchError(f"invalid {algorithm} spider pin")
    return parts[0], algorithm, digest


def resolve_spider(document: dict, base_url: str) -> tuple[str | None, str | None, str | None]:
    spider = document.get("spider")
    if not isinstance(spider, str) or not spider.strip():
        return None, None, None
    url, algorithm, digest = split_pin(spider)
    if base_url and not urllib.parse.urlparse(url).scheme:
        url = urllib.parse.urljoin(base_url, url)
    return url, algorithm, digest


def _dex_table(blob: bytes, header_offset: int, width: int, maximum: int) -> tuple[int, int]:
    count, offset = struct.unpack_from("<II", blob, header_offset)
    if count > maximum or (count and (offset < 112 or offset % 4)) or offset + count * width > len(blob):
        raise FetchError("invalid or oversized DEX table")
    return count, offset


def dex_classes(blob: bytes) -> set[str]:
    # class_defs -> type_ids -> string_ids; references alone are not definitions.
    # https://source.android.com/docs/core/runtime/dex-format
    if len(blob) < 112 or blob[:8] not in tuple(b"dex\n" + version + b"\0"
                                              for version in (b"035", b"037", b"038", b"039", b"040")):
        raise FetchError("unsupported or truncated DEX (expected version 035–040)")
    if struct.unpack_from("<III", blob, 0x20) != (len(blob), 112, 0x12345678):
        raise FetchError("invalid DEX header")
    strings, string_offset = _dex_table(blob, 0x38, 4, MAX_STRINGS)
    types, type_offset = _dex_table(blob, 0x40, 4, MAX_STRINGS)
    count, offset = _dex_table(blob, 0x60, 32, MAX_CLASSES)
    classes = set()
    for index in range(count):
        type_index = struct.unpack_from("<I", blob, offset + index * 32)[0]
        if type_index >= types:
            raise FetchError("DEX class has an invalid type index")
        string_index = struct.unpack_from("<I", blob, type_offset + type_index * 4)[0]
        if string_index >= strings:
            raise FetchError("DEX type has an invalid string index")
        cursor = struct.unpack_from("<I", blob, string_offset + string_index * 4)[0]
        if cursor < 112 or cursor >= len(blob):
            raise FetchError("DEX class name is outside the file")
        utf16_size = 0
        for shift in range(0, 35, 7):
            if cursor >= len(blob):
                raise FetchError("truncated DEX string length")
            byte = blob[cursor]
            cursor += 1
            utf16_size |= (byte & 127) << shift
            if shift == 28 and byte > 15:
                raise FetchError("invalid DEX string length")
            if byte < 0x80:
                break
        else:
            raise FetchError("invalid DEX string length")
        end = blob.find(b"\0", cursor, min(cursor + 65536, len(blob)))
        if end < 0:
            raise FetchError("unterminated or oversized DEX class name")
        # MUTF-8 encodes supplementary characters as surrogate pairs. Decode
        # those pairs explicitly; ordinary UTF-8 with replacement merges names.
        name = blob[cursor:end].decode("utf-8", "surrogatepass")
        name = name.encode("utf-16", "surrogatepass").decode("utf-16")
        if len(name.encode("utf-16-le")) // 2 != utf16_size:
            raise FetchError("DEX string length does not match its UTF-16 data")
        if len(name) < 3 or not name.startswith("L") or not name.endswith(";"):
            raise FetchError("invalid DEX class descriptor")
        classes.add(name[1:-1])
    if len(classes) != count:
        raise FetchError("duplicate DEX class definitions")
    return classes


def is_cloud_class(descriptor: str) -> bool:
    lowered = descriptor.lower()
    simple = lowered.rsplit("/", 1)[-1].split("$")[0]
    if any(hint in lowered for hint in CLOUD_HINTS):
        return True
    if any(pattern.match(simple) for pattern in CLOUD_NAMES):
        return True
    return bool(CLOUD_NUMBERED.match(lowered))


def describe_jar(payload: bytes, origin: str) -> dict:
    if len(payload) > MAX_ARTIFACT_BYTES:
        raise FetchError("artifact exceeds the 64 MiB limit")
    try:
        with zipfile.ZipFile(io.BytesIO(payload)) as archive:
            entries = archive.infolist()
            names = [entry.filename for entry in entries]
            if len(entries) > MAX_ZIP_ENTRIES or len(names) != len(set(names)):
                raise FetchError("oversized ZIP directory or duplicate entry names")
            if any(entry.file_size > MAX_ARTIFACT_BYTES for entry in entries) or sum(
                    entry.file_size for entry in entries) > MAX_EXPANDED_BYTES:
                raise FetchError("ZIP expanded size exceeds the inspection limit")
            native = {}
            abis = set()
            classes = set()
            dex_names = [name for name in names if re.fullmatch(r"classes(?:[2-9]|[1-9]\d+)?\.dex", name)]
            for name in names:
                match = re.fullmatch(r"lib/([^/]+)/(.+\.so)", name)
                if match:
                    abis.add(match[1])
                    native[name] = hashlib.sha256(archive.read(name)).hexdigest()
                if name in dex_names:
                    classes.update(dex_classes(archive.read(name)))
            class_entries = {name[:-6] for name in names
                             if name.endswith(".class") and not name.startswith("META-INF/")}
            classes.update(class_entries)
            if len(classes) > MAX_CLASSES:
                raise FetchError("artifact has too many defined classes to inspect completely")
            class_source = "dex-and-class-entries" if dex_names and class_entries else (
                "dex" if dex_names else "class-entries" if class_entries else "none")
            structure = hashlib.sha256("\n".join(
                f"{entry.filename}:{entry.file_size}" for entry in sorted(entries, key=lambda e: e.filename)
            ).encode()).hexdigest()
    except (zipfile.BadZipFile, RuntimeError, NotImplementedError, UnicodeError,
            EOFError, zlib.error, lzma.LZMAError) as error:
        raise FetchError(f"{safe_origin(origin)} is not a readable ZIP/JAR ({type(error).__name__})") from error
    return {
        "sha256": hashlib.sha256(payload).hexdigest(), "size": len(payload),
        "zip_entries": len(names), "structure_sha256": structure,
        "abi": sorted(abis), "native": native, "dex_count": len(dex_names),
        "class_source": class_source, "class_count": len(classes),
        "classes_sha256": hashlib.sha256("\n".join(sorted(classes)).encode()).hexdigest(),
        "spider_classes": sorted(name for name in classes if name.startswith(SPIDER_PREFIX)),
        "cloud_classes": sorted(name for name in classes if is_cloud_class(name)),
    }


def load_registry(path: pathlib.Path) -> list[dict]:
    try:
        document = json.loads(read_file(path).decode("utf-8"))
    except FileNotFoundError:
        return []
    except (UnicodeError, json.JSONDecodeError) as error:
        raise FetchError("registry is corrupt; preserve it and choose another label or registry") from error
    if not isinstance(document, dict) or document.get("version") != 1:
        raise FetchError("unsupported registry format; preserve it and choose another label or registry")
    snapshots = document.get("snapshots")
    if not isinstance(snapshots, list):
        raise FetchError("registry snapshots must be a list")
    for row in snapshots:
        if (not isinstance(row, dict) or not isinstance(row.get("sha256"), str)
                or not re.fullmatch(r"[0-9a-f]{64}", row["sha256"])
                or not isinstance(row.get("captured_at"), str)
                or type(row.get("size")) is not int or row["size"] < 0
                or type(row.get("class_count")) is not int or row["class_count"] < 0
                or any(not isinstance(row.get(key), list) or any(not isinstance(x, str) for x in row[key])
                       for key in ("abi", "spider_classes", "cloud_classes"))
                or not isinstance(row.get("native"), dict)):
            raise FetchError("invalid registry snapshot; history was not replaced")
    return snapshots


def save_registry(path: pathlib.Path, label: str, snapshots: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    atomic_write_json(path, {"version": 1, "label": label, "snapshots": snapshots})


@contextlib.contextmanager
def registry_lock(path: pathlib.Path, no_save: bool):
    if no_save:
        yield
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    lock = path.with_suffix(".lock")
    try:
        lock.mkdir()
    except FileExistsError as error:
        raise FetchError("another watcher owns this label's registry lock; retry later") from error
    try:
        yield
    finally:
        lock.rmdir()


def snapshot_identity(snapshot: dict) -> str:
    values = {key: snapshot.get(key) for key in ("sha256", "prepared_abi", "package_sha256",
                                               "guard_sha256", "prepared_native_sha256", "cache_format")}
    return hashlib.sha256(json.dumps(values, sort_keys=True).encode()).hexdigest()


def write_report(arguments, label: str, snapshot: dict, report: str) -> pathlib.Path:
    root = pathlib.Path(arguments.out).expanduser() / slugify(label)
    root.mkdir(parents=True, exist_ok=True)
    directory = pathlib.Path(tempfile.mkdtemp(prefix="snapshot-", dir=root))
    (directory / "report.md").write_text(report, encoding="utf-8")
    atomic_write_json(directory / "snapshot.json", snapshot)
    return directory / "report.md"


def _added_removed(previous, current) -> tuple[list[str], list[str]]:
    old, new = set(previous), set(current)
    added, removed = sorted(new - old), sorted(old - new)
    return added, removed


def diff_snapshots(previous: dict, current: dict) -> list[str]:
    """Return markdown bullets. An empty list means the artifact is identical."""
    if snapshot_identity(previous) == snapshot_identity(current):
        return []

    delta = current["size"] - previous.get("size", 0)
    lines: list[str] = []
    structural: list[str] = []
    notes: list[str] = []

    old_abi, new_abi = set(previous.get("abi") or []), set(current.get("abi") or [])
    if old_abi != new_abi:
        if new_abi - old_abi:
            structural.append(f"- **ABI added**: {', '.join(sorted(new_abi - old_abi))}")
        if old_abi - new_abi:
            structural.append(f"- **ABI removed**: {', '.join(sorted(old_abi - new_abi))}")

    old_native = previous.get("native") or {}
    new_native = current.get("native") or {}
    for name in sorted(set(new_native) - set(old_native)):
        structural.append(f"- Native library added: `{name}`")
    for name in sorted(set(old_native) - set(new_native)):
        structural.append(f"- Native library removed: `{name}`")
    for name in sorted(set(old_native) & set(new_native)):
        if old_native[name] != new_native[name]:
            structural.append(f"- Native library rebuilt: `{name}`")

    for key, description in (("prepared_abi", "Prepared ABI"), ("package_sha256", "Source package digest"),
                             ("guard_sha256", "Guard data digest"),
                             ("prepared_native_sha256", "Prepared native-library digest"),
                             ("cache_format", "Preparation format")):
        if previous.get(key) != current.get(key):
            structural.append(f"- {description} changed")
    for key, description in (("classes_sha256", "Defined class set"),
                             ("structure_sha256", "ZIP entry names or sizes")):
        if previous.get(key) != current.get(key):
            structural.append(f"- {description} changed")
    class_delta = current.get("class_count", 0) - previous.get("class_count", 0)
    if class_delta:
        structural.append(
            f"- Class table: {previous.get('class_count', 0)} → {current.get('class_count', 0)} "
            f"({class_delta:+,} classes, source: {current.get('class_source', 'dex')})"
        )

    added, removed = _added_removed(previous.get("spider_classes") or [], current.get("spider_classes") or [])
    for name in added:
        structural.append(f"- CatVod class added: `{name}`")
    for name in removed:
        structural.append(f"- CatVod class removed: `{name}`")

    previous_cloud = set(previous.get("cloud_classes") or [])
    current_cloud = set(current.get("cloud_classes") or [])
    if previous_cloud and previous_cloud == current_cloud:
        notes.append(
            f"- Cloud-drive surface: unchanged ({len(current_cloud)} classes) — "
            "class names match; their implementations may differ"
        )
    else:
        for name in sorted(current_cloud - previous_cloud):
            structural.append(f"- Cloud-drive class added: `{name}`")
        for name in sorted(previous_cloud - current_cloud):
            structural.append(f"- Cloud-drive class removed: `{name}`")

    lines.append(
        f"- **{'Artifact changed' if previous.get('sha256') != current['sha256'] else 'Preparation changed'}**: `{previous.get('sha256', '?')[:16]}…` → "
        f"`{current['sha256'][:16]}…` ({delta:+,} bytes)"
    )
    if structural:
        lines.extend(structural)
    else:
        lines.append("- Fingerprint changed but no structural difference was observed "
                     "(bytecode or resources may still have changed)")
    lines.extend(notes)
    return lines


def render_report(label: str, snapshot: dict, bullets: list[str], previous: dict | None) -> str:
    if previous is None:
        verdict = "First snapshot for this label. Nothing to compare yet."
    elif bullets:
        verdict = f"**Changed since {previous.get('captured_at')}.**"
    else:
        verdict = f"No change since {previous.get('captured_at')}."

    lines = [
        f"# JAR watch: {label}",
        "",
        f"- Captured: `{snapshot['captured_at']}`",
        f"- Spider origin (redacted): `{snapshot.get('spider_url') or 'n/a'}`",
        f"- Prepared ABI: {snapshot.get('prepared_abi') or 'n/a' }",
        f"- Pinned digest: `{snapshot.get('spider_pin') or 'none'}`",
        f"- SHA-256: `{snapshot['sha256']}`",
        f"- Size: {snapshot['size']:,} bytes",
        f"- ABI: {', '.join(snapshot['abi']) or 'none'}",
        f"- Classes: {snapshot['class_count']:,} from {snapshot.get('class_source', 'dex')} "
        f"({snapshot['dex_count']} DEX file(s))",
        f"- CatVod classes: {len(snapshot['spider_classes'])}, "
        f"cloud-drive classes: {len(snapshot['cloud_classes'])}",
        "",
        "## Verdict",
        "",
        verdict,
        "",
    ]
    if bullets:
        lines.extend(["## Differences", ""])
        lines.extend(bullets)
        lines.append("")
    if snapshot["cloud_classes"]:
        lines.extend(["## Cloud-drive classes in this artifact", ""])
        lines.extend(f"- `{name}`" for name in snapshot["cloud_classes"][:80])
        if len(snapshot["cloud_classes"]) > 80:
            lines.append(f"- … {len(snapshot['cloud_classes']) - 80} more")
        lines.append("")
    lines.extend([
        "## What this does not prove",
        "",
        "A structural change is a reason to look, not evidence that playback broke. "
        "This snapshot never executes the artifact, never loads a DEX and never "
        "signs in to a provider. Login, transfer and playback must still be "
        "verified separately against a real account.",
        "",
    ])
    return "\n".join(lines)


def build_snapshot(label: str, source: str | None, spider_url: str | None,
                   algorithm: str | None, digest: str | None, payload: bytes, origin: str) -> dict:
    if algorithm or digest:
        if algorithm not in ("md5", "sha256") or not digest:
            raise FetchError("incomplete or unsupported digest declaration")
        actual = hashlib.new(algorithm, payload).hexdigest()
        if actual != digest:
            raise PinMismatch(
                f"pinned {algorithm} mismatch for {safe_origin(origin)}: configuration says {digest}, "
                f"artifact is {actual}. Refusing to record a snapshot."
            )
    snapshot = {
        "label": label,
        "captured_at": iso_now(),
        "source": safe_origin(source),
        "spider_url": safe_origin(spider_url),
        "spider_pin": f"{algorithm}:{digest}" if algorithm else None,
    }
    snapshot.update(describe_jar(payload, origin))
    return snapshot


def read_metadata(path: pathlib.Path) -> dict[str, str]:
    """Read the `key=value` pairs of a guarded preparation cache entry."""
    if not path.is_file():
        return {}
    values: dict[str, str] = {}
    for line in read_file(path, 128 * 1024).decode("utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, _, value = line.partition("=")
        values[key.strip()] = value.strip()
    return values


def discover_cache(cache_dir: pathlib.Path) -> list[dict]:
    """Read metadata without running preparation, conversion or provider code."""
    entries = []
    for metadata_path in sorted(cache_dir.glob("*/**/prepared-*/metadata.properties")):
        jar = metadata_path.parent / "spider.jar"
        if not jar.is_file():
            continue
        metadata = read_metadata(metadata_path)
        entries.append({
            "jar": jar, "abi": metadata.get("abi") or metadata_path.parent.parent.name,
            "artifact_sha256": metadata.get("artifactSha256"),
            "package_sha256": metadata.get("packageSha256"),
            "guard_sha256": metadata.get("guardDataSha256"),
            "native_sha256": metadata.get("nativeLibrarySha256"),
            "has_runtime_assets": metadata.get("hasRuntimeAssets") == "true",
            "cache_format": metadata.get("cacheFormat") or metadata_path.parent.name,
            "captured": _dt.datetime.fromtimestamp(metadata_path.stat().st_mtime, _dt.timezone.utc).isoformat(),
            "class_count": metadata.get("classCount"),
        })
    return sorted(entries, key=lambda entry: (entry["captured"], str(entry["jar"])))


def cache_snapshot(label: str, entry: dict) -> dict:
    snapshot = build_snapshot(label, str(entry["jar"]), None, None, None,
                              read_file(entry["jar"]), str(entry["jar"]))
    declared = entry["artifact_sha256"]
    if not declared or not re.fullmatch(r"[0-9a-fA-F]{64}", declared):
        raise FetchError("cache metadata must declare the prepared artifact SHA-256")
    if snapshot["sha256"] != declared.lower():
        raise PinMismatch("prepared artifact does not match its cache metadata")
    if entry["class_count"] is not None and str(snapshot["class_count"]) != entry["class_count"]:
        raise FetchError("prepared class count does not match cache metadata")
    if entry["package_sha256"] and not re.fullmatch(r"[0-9a-fA-F]{64}", entry["package_sha256"]):
        raise FetchError("cache source-package digest is malformed")
    snapshot.update(captured_at=entry["captured"], prepared_abi=entry["abi"],
                    package_sha256=entry["package_sha256"].lower() if entry["package_sha256"] else None,
                    cache_format=entry["cache_format"])
    for filename, field, declared_field in (("guard.so", "prepared_native_sha256", "native_sha256"),
                                            ("ftyshinidie.guard", "guard_sha256", "guard_sha256")):
        path = entry["jar"].parent / filename
        if path.exists() or entry["has_runtime_assets"]:
            actual = hashlib.sha256(read_file(path)).hexdigest()
            expected = entry[declared_field]
            if not expected or not re.fullmatch(r"[0-9a-fA-F]{64}", expected):
                raise FetchError("cache runtime assets require complete SHA-256 metadata")
            if expected.lower() != actual:
                raise PinMismatch("prepared runtime asset does not match cache metadata")
            snapshot[field] = actual
    return snapshot


def shared_abi(entries: list[dict], requested: str | None) -> str | None:
    """Pick one ABI so every version in a series is compared like for like."""
    if requested:
        return requested
    # Guarded artifacts are per-ABI, so compare the ABI that covers the most
    # versions rather than the newest binary on disk.
    versions: dict[str, set[str]] = {}
    for entry in entries:
        versions.setdefault(entry["abi"], set()).add((entry.get("package_sha256") or entry["artifact_sha256"]).lower())
    counts = {abi: len(values) for abi, values in versions.items()}
    if not counts:
        return None
    ranked = sorted(counts.items(), key=lambda item: (item[1], item[0] == "arm64-v8a"), reverse=True)
    return ranked[0][0]


def classify_class(name: str) -> str:
    """Split the class space into what a reader can actually act on."""
    if "/merge/" in name:
        return "merge"
    if "/parser/" in name:
        return "parser"
    simple = name.rsplit("/", 1)[-1].split("$")[0]
    if len(simple) <= 2 or any(ord(character) > 127 for character in simple):
        return "obfuscated"
    return "business"


def summarize_change(previous: dict, current: dict) -> list[str]:
    """Group the churn instead of printing hundreds of obfuscated names."""
    added = set(current.get("spider_classes") or []) - set(previous.get("spider_classes") or [])
    removed = set(previous.get("spider_classes") or []) - set(current.get("spider_classes") or [])
    lines = [f"    bytes {current['size'] - previous['size']:+,}, "
             f"classes {previous.get('class_count', 0)} → {current.get('class_count', 0)}"]
    for group in ("business", "obfuscated", "parser", "merge"):
        group_added = sorted(name for name in added if classify_class(name) == group)
        group_removed = sorted(name for name in removed if classify_class(name) == group)
        if not group_added and not group_removed:
            continue
        note = ""
        if group == "business" and group_added:
            simple = sorted({name.rsplit("/", 1)[-1].split("$")[0] for name in group_added})
            note = f"  added: {', '.join(simple[:8])}"
        elif group in ("merge", "parser", "obfuscated"):
            note = "  (name churn; behavior not inferred)"
        lines.append(f"    {group:<9} +{len(group_added):<3} -{len(group_removed):<3}{note}")
    return lines


def run_cache_scan(arguments) -> int:
    cache_dir = pathlib.Path(arguments.cache).expanduser()
    if not cache_dir.is_dir():
        raise FetchError("cache input is not a directory")
    entries = discover_cache(cache_dir)
    abi = shared_abi(entries, arguments.abi)
    selected = [entry for entry in entries if entry["abi"] == abi]
    if not selected:
        raise FetchError("no prepared artifacts for the selected ABI")
    label = arguments.label or "spider-cache"
    registry_file = pathlib.Path(arguments.registry).expanduser() / f"{slugify(label)}.json"
    with registry_lock(registry_file, arguments.no_save):
        snapshots = load_registry(registry_file)
        if any(snapshot.get("prepared_abi") != abi for snapshot in snapshots):
            raise FetchError("cache history belongs to another ABI or input mode; choose a different label")
        known = {snapshot_identity(snapshot) for snapshot in snapshots}
        # Validate every input before creating any report or changing history.
        observed = [cache_snapshot(label, entry) for entry in selected]
        combined = {snapshot_identity(snapshot): snapshot for snapshot in snapshots}
        for snapshot in observed:
            combined.setdefault(snapshot_identity(snapshot), snapshot)
        ordered = sorted(combined.values(), key=lambda snapshot: (snapshot["captured_at"], snapshot_identity(snapshot)))
        added = set(combined) - known
        rows = []
        for index, snapshot in enumerate(ordered):
            previous = ordered[index - 1] if index else None
            bullets = diff_snapshots(previous, snapshot) if previous else []
            rows.append((snapshot, bullets, previous))
        if not arguments.no_save and added:
            for snapshot, bullets, previous in rows:
                if snapshot_identity(snapshot) in added:
                    write_report(arguments, label, snapshot, render_report(label, snapshot, bullets, previous))
            save_registry(registry_file, label, ordered)
    if arguments.json:
        print(json.dumps(ordered, ensure_ascii=False, indent=2))
    else:
        print(f"Prepared artifacts (ABI {abi}), oldest first:\n")
        print(f"{'captured':<25} {'classes':>8} {'cloud':>6}  artifact")
        for snapshot, bullets, previous in rows:
            print(f"{snapshot['captured_at']:<25} {snapshot['class_count']:>8} "
                  f"{len(snapshot['cloud_classes']):>6}  {snapshot['sha256'][:16]}…")
            if bullets:
                if arguments.verbose:
                    print("\n".join(bullets))
                else:
                    print("\n".join(summarize_change(previous, snapshot)))
                    # Group class-name churn, but keep runtime/ABI/format changes
                    # visible even when the prepared JAR and class names match.
                    print("\n".join(line for line in bullets if not line.startswith(
                        ("- CatVod class ", "- Cloud-drive class ", "- Class table:", "- Defined class set changed"))))
        if len(rows) > 1 and all(row[0]["cloud_classes"] == rows[0][0]["cloud_classes"] for row in rows):
            print("\nCloud-drive class names match across these versions; implementations may differ.")
    if not arguments.no_save:
        print(f"registry: {registry_file}", file=sys.stderr)
    return 10 if added and len(ordered) > 1 else 0


def run_single(arguments) -> int:
    source_label = arguments.label
    spider_url = algorithm = digest = None
    if arguments.jar:
        path = pathlib.Path(arguments.jar).expanduser()
        payload = read_file(path)
        origin = path.name
        source = None
        source_label = source_label or path.stem
    else:
        if arguments.config_file:
            path = pathlib.Path(arguments.config_file).expanduser().resolve()
            raw = read_file(path, MAX_CONFIG_BYTES)
            origin = path.name
            base_url = path.as_uri()
        else:
            raw, base_url = fetch(arguments.config, arguments.timeout, MAX_CONFIG_BYTES)
            origin = base_url
        source = origin
        document = parse_config(raw, origin)
        spider_url, algorithm, digest = resolve_spider(document, base_url)
        if not spider_url:
            raise FetchError("configuration declares no top-level spider artifact")
        parsed = urllib.parse.urlsplit(spider_url)
        if arguments.config_file and parsed.scheme == "file" and parsed.netloc in ("", "localhost"):
            payload = read_file(pathlib.Path(urllib.request.url2pathname(parsed.path)))
        else:
            payload, _ = fetch(spider_url, arguments.timeout)
        origin = spider_url
        name = document.get("name")
        source_label = source_label or (name if isinstance(name, str) and name.strip() else parsed.hostname)
    label = source_label or "artifact"
    # Pin and container validation happen before opening persistent state.
    snapshot = build_snapshot(label, source, spider_url, algorithm, digest, payload, origin)
    registry_file = pathlib.Path(arguments.registry).expanduser() / f"{slugify(label)}.json"
    with registry_lock(registry_file, arguments.no_save):
        snapshots = load_registry(registry_file)
        if any(previous.get("prepared_abi") for previous in snapshots):
            raise FetchError("registry contains a prepared-cache series; choose a different label")
        previous = snapshots[-1] if snapshots else None
        bullets = diff_snapshots(previous, snapshot) if previous else []
        report = render_report(label, snapshot, bullets, previous)
        if not arguments.no_save:
            report_path = write_report(arguments, label, snapshot, report)
            save_registry(registry_file, label, snapshots + [snapshot])
            print(f"report: {report_path}\nregistry: {registry_file}", file=sys.stderr)
    print(json.dumps(snapshot, ensure_ascii=False, indent=2) if arguments.json else report)
    return 10 if bullets else 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Record and diff a spider JAR without executing it.")
    inputs = parser.add_mutually_exclusive_group(required=True)
    inputs.add_argument("--config", help="HTTP(S) configuration URL (strict JSON)")
    inputs.add_argument("--config-file", help="local JSON; relative spider paths are relative to this file")
    inputs.add_argument("--jar", help="inspect a local JAR directly")
    inputs.add_argument("--cache", nargs="?", const=str(DEFAULT_CACHE), help="scan prepared desktop cache")
    parser.add_argument("--abi", help="ABI for --cache (default: most captured versions)")
    parser.add_argument("--label", help="name for one artifact series")
    parser.add_argument("--registry", default=str(DEFAULT_REGISTRY), help="history directory")
    parser.add_argument("--out", default=str(DEFAULT_OUT), help="report directory (default: user state)")
    parser.add_argument("--timeout", type=float, default=30.0, help="HTTP socket timeout in seconds")
    parser.add_argument("--no-save", action="store_true", help="read-only: print without writing history or reports")
    parser.add_argument("--json", action="store_true", help="print snapshot JSON (an array in cache mode)")
    parser.add_argument("--verbose", action="store_true", help="show all cache difference bullets")
    arguments = parser.parse_args(argv)
    if not math.isfinite(arguments.timeout) or arguments.timeout <= 0:
        parser.error("--timeout must be a positive finite number")
    if arguments.cache is None and (arguments.abi or arguments.verbose):
        parser.error("--abi and --verbose require --cache")
    try:
        return run_cache_scan(arguments) if arguments.cache is not None else run_single(arguments)
    except PinMismatch as error:
        print(f"jar-watch: {error}", file=sys.stderr)
        return 3
    except (FetchError, OSError, UnicodeError, ValueError, zipfile.BadZipFile) as error:
        message = str(error) if isinstance(error, FetchError) else type(error).__name__
        print(f"jar-watch: {message}; no complete verdict", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
