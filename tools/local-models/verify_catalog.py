#!/usr/bin/env python3
"""Verify app/src/main/assets/local-models/catalog.json against live upstream URLs.

Usage:
  python tools/local-models/verify_catalog.py
  python tools/local-models/verify_catalog.py --download whisper-tiny-int8
  python tools/local-models/verify_catalog.py --refresh-hashes
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import tarfile
import tempfile
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

DEFAULT_CATALOG = Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "assets" / "local-models" / "catalog.json"
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
LEADING_ZEROS_RE = re.compile(r"^0{48,}")
USER_AGENT = "MikaLocalModelVerifier/1.0"
MIB = 1024 * 1024
MB_DECIMAL = 1000 * 1000


def validate_sha256(value: str) -> str | None:
    h = value.strip()
    if not SHA256_RE.match(h):
        return "must be 64 lowercase hex characters"
    if LEADING_ZEROS_RE.match(h):
        return "placeholder detected (48+ leading zeros)"
    if len(set(h)) == 1:
        return "placeholder detected (single repeated hex character)"
    if "0123456789abcdef" in h:
        return "placeholder detected (sequential hex pattern)"
    return None


def validate_entry(entry: dict, seen_ids: set[str]) -> list[str]:
    errors: list[str] = []
    entry_id = str(entry.get("id", "")).strip()
    label = entry_id or "<blank-id>"
    if not entry_id:
        errors.append(f"{label}: missing id")
    elif entry_id in seen_ids:
        errors.append(f"{label}: duplicate id")
    else:
        seen_ids.add(entry_id)

    size_mb = entry.get("sizeMb")
    if not isinstance(size_mb, int) or size_mb <= 0:
        errors.append(f"{label}: sizeMb must be a positive integer (got {size_mb!r})")

    ram_gb = entry.get("ramGb")
    if not isinstance(ram_gb, (int, float)) or ram_gb <= 0:
        errors.append(f"{label}: ramGb must be > 0 (got {ram_gb!r})")

    languages = entry.get("languages")
    if not isinstance(languages, list) or not languages:
        errors.append(f"{label}: languages must be a non-empty list")

    url = str(entry.get("downloadUrl", ""))
    parsed = urllib.parse.urlparse(url)
    if not url or any(ch.isspace() for ch in url):
        errors.append(f"{label}: downloadUrl must be non-blank without whitespace")
    elif parsed.scheme != "https" or not parsed.netloc or not parsed.path or parsed.path == "/":
        errors.append(f"{label}: downloadUrl must be a valid https:// URL with host and path")

    sha_err = validate_sha256(str(entry.get("sha256", "")))
    if sha_err:
        errors.append(f"{label}: sha256 {sha_err}")

    return errors


def load_catalog(path: Path) -> tuple[dict, list[dict]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    if isinstance(data, dict) and isinstance(data.get("models"), list):
        return data, data["models"]
    raise ValueError(f"Expected object with 'models' list in {path}")


def head_check(url: str, timeout: int = 30) -> tuple[int, int | None, str]:
    req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": USER_AGENT})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            status = resp.getcode()
            length_header = resp.headers.get("Content-Length")
            content_length = int(length_header) if length_header and length_header.isdigit() else None
            return status, content_length, resp.geturl()
    except urllib.error.HTTPError as err:
        if err.code == 405:
            range_req = urllib.request.Request(
                url,
                method="GET",
                headers={"User-Agent": USER_AGENT, "Range": "bytes=0-0"},
            )
            with urllib.request.urlopen(range_req, timeout=timeout) as resp:
                status = resp.getcode()
                content_range = resp.headers.get("Content-Range", "")
                total = None
                if "/" in content_range:
                    tail = content_range.rsplit("/", 1)[1].strip()
                    if tail.isdigit():
                        total = int(tail)
                return status, total, resp.geturl()
        raise


def size_matches(content_length: int, declared_mb: int) -> bool:
    actual_mib = content_length / MIB
    actual_mb = content_length / MB_DECIMAL
    return abs(actual_mib - declared_mb) <= 1.5 or abs(actual_mb - declared_mb) <= 1.5


def stream_download_and_hash(url: str, dest_path: Path, timeout: int = 120) -> tuple[int, str]:
    req = urllib.request.Request(url, method="GET", headers={"User-Agent": USER_AGENT})
    digest = hashlib.sha256()
    total = 0
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        if resp.getcode() != 200:
            raise RuntimeError(f"Expected HTTP 200, got HTTP {resp.getcode()}")
        with dest_path.open("wb") as out:
            while True:
                chunk = resp.read(1024 * 1024)
                if not chunk:
                    break
                out.write(chunk)
                digest.update(chunk)
                total += len(chunk)
    return total, digest.hexdigest()


def inspect_magic(entry: dict, file_path: Path) -> tuple[bool, str]:
    url_lower = str(entry.get("downloadUrl", "")).lower()
    fmt_lower = str(entry.get("format", "")).lower()
    with file_path.open("rb") as f:
        header = f.read(16)

    if url_lower.endswith(".tar.bz2") or fmt_lower == "tar.bz2":
        if not header.startswith(b"BZh"):
            return False, f"expected bzip2 magic 'BZh', got {header[:8].hex()}"
        with tarfile.open(file_path, "r:bz2") as tf:
            names = tf.getnames()
        return True, f"bzip2 magic OK, {len(names)} tar entries (sample: {names[:3]})"

    if fmt_lower == ".litertlm" or url_lower.endswith(".litertlm"):
        if len(header) < 8:
            return False, f"file too small ({len(header)} bytes)"
        ascii_preview = "".join(chr(b) if 32 <= b < 127 else "." for b in header)
        return True, f"litertlm magic hex={header[:8].hex()} ascii='{ascii_preview[:16]}'"

    return True, f"magic hex={header[:8].hex()}"


def cmd_head_verify(entries: list[dict]) -> int:
    seen_ids: set[str] = set()
    failures = 0
    for entry in entries:
        entry_id = str(entry.get("id", "<blank-id>"))
        errors = validate_entry(entry, seen_ids)
        sha_status = "ok"
        if any("sha256" in e for e in errors):
            sha_status = "INVALID"

        try:
            status, content_length, _final_url = head_check(entry["downloadUrl"])
        except Exception as exc:
            print(f"[FAIL] {entry_id}: HEAD error={exc} sha256={sha_status}")
            for err in errors:
                print(f"       validation: {err}")
            failures += 1
            continue

        declared_mb = entry.get("sizeMb", 0)
        if content_length is None:
            size_info = f"Content-Length=unknown declared={declared_mb}MB"
            size_ok = False
        else:
            actual_mib = content_length / MIB
            size_ok = isinstance(declared_mb, int) and size_matches(content_length, declared_mb)
            size_info = f"Content-Length={content_length} ({actual_mib:.1f} MiB) declared={declared_mb}MB match={'yes' if size_ok else 'NO'}"

        http_ok = status in (200, 206)
        entry_ok = http_ok and size_ok and not errors
        tag = "OK" if entry_ok else "FAIL"
        print(f"[{tag}] {entry_id}: HTTP {status} {size_info} sha256={sha_status}")
        for err in errors:
            print(f"       validation: {err}")
        if not entry_ok:
            failures += 1

    return 1 if failures else 0


def cmd_download(entries: list[dict], model_id: str) -> int:
    entry = next((e for e in entries if e.get("id") == model_id), None)
    if entry is None:
        print(f"Unknown model id: {model_id}", file=sys.stderr)
        return 1

    with tempfile.TemporaryDirectory(prefix="mika-model-check-") as tmp:
        dest = Path(tmp) / f"{model_id}.bin"
        print(f"Downloading {model_id} from {entry['downloadUrl']} ...")
        try:
            total, actual_sha = stream_download_and_hash(entry["downloadUrl"], dest)
        except Exception as exc:
            print(f"[FAIL] {model_id}: download failed: {exc}", file=sys.stderr)
            return 1

        expected_sha = str(entry.get("sha256", "")).strip()
        sha_ok = actual_sha == expected_sha
        magic_ok, magic_desc = inspect_magic(entry, dest)
        mib = total / MIB
        print(f"Downloaded {total} bytes ({mib:.1f} MiB)")
        print(f"SHA-256 expected={expected_sha}")
        print(f"SHA-256 actual  ={actual_sha} ({'MATCH' if sha_ok else 'MISMATCH - upstream file may have changed'})")
        print(f"Magic: {magic_desc}")
        return 0 if (sha_ok and magic_ok) else 1


def cmd_refresh_hashes(catalog_path: Path, root: dict, entries: list[dict]) -> int:
    changed = 0
    with tempfile.TemporaryDirectory(prefix="mika-model-refresh-") as tmp:
        for entry in entries:
            model_id = str(entry["id"])
            dest = Path(tmp) / f"{model_id}.bin"
            print(f"Fetching {model_id} ...")
            total, actual_sha = stream_download_and_hash(entry["downloadUrl"], dest)
            actual_mb = max(1, round(total / MIB))
            old_sha = entry.get("sha256")
            old_mb = entry.get("sizeMb")
            if old_sha != actual_sha or old_mb != actual_mb:
                print(f"[UPDATE] {model_id}: sizeMb {old_mb} -> {actual_mb}, sha256 {old_sha} -> {actual_sha}")
                entry["sizeMb"] = actual_mb
                entry["sha256"] = actual_sha
                changed += 1
            else:
                print(f"[UNCHANGED] {model_id}: sizeMb={actual_mb}, sha256={actual_sha[:12]}...")

    if changed:
        catalog_path.write_text(json.dumps(root, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(f"Updated {changed} entry/entries in {catalog_path}")
    else:
        print("All catalog entries are already up to date.")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Mika local model catalog entries.")
    parser.add_argument("--catalog", type=Path, default=DEFAULT_CATALOG, help="Path to catalog.json")
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--download", metavar="MODEL_ID", help="Download a single model, verify SHA-256, and inspect magic bytes.")
    group.add_argument("--refresh-hashes", action="store_true", help="Download all entries and update sizeMb/sha256 in catalog.json.")
    args = parser.parse_args()

    try:
        root, entries = load_catalog(args.catalog)
    except Exception as exc:
        print(f"Failed to load {args.catalog}: {exc}", file=sys.stderr)
        return 1

    if args.download:
        return cmd_download(entries, args.download)
    if args.refresh_hashes:
        return cmd_refresh_hashes(args.catalog, root, entries)
    return cmd_head_verify(entries)


if __name__ == "__main__":
    raise SystemExit(main())
