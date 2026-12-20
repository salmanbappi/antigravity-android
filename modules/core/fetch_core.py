#!/usr/bin/env python3
"""
fetch_core.py - Ensures modules/core/pristine/language_server.tar.gz exists locally
and matches modules/core/core.lock.json SHA-256.

Resolution order:
  1. Existing local cache (modules/core/pristine/language_server.tar.gz) if SHA-256 matches.
  2. GitHub Release asset cache (release_cache_url in core.lock.json).
  3. Upstream Antigravity tarball fallback (upstream_url in core.lock.json),
     verifying raw language_server SHA-256 and repacking a flat 0700 tar.gz.
"""
import argparse
import hashlib
import json
import os
import shutil
import sys
import tarfile
import tempfile
import urllib.request
from typing import Any, Dict

CORE_DIR = os.path.dirname(os.path.abspath(__file__))
LOCK_PATH = os.path.join(CORE_DIR, "core.lock.json")
DEFAULT_ARCHIVE_PATH = os.path.join(CORE_DIR, "pristine", "language_server.tar.gz")
USER_AGENT = "Antigravity-Android-CoreFetch/1.0"


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1048576):
            h.update(chunk)
    return h.hexdigest().lower()


def load_lock(lock_path: str = LOCK_PATH) -> Dict[str, Any]:
    with open(lock_path, "r", encoding="utf-8") as f:
        return json.load(f)


def _download_file(url: str, dest: str, timeout: int = 300) -> None:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=timeout) as resp, open(dest, "wb") as out:
        shutil.copyfileobj(resp, out, 1048576)


def _repack_pristine_core(core_bin: str, dest_tar_gz: str) -> str:
    tmp_tar = dest_tar_gz + ".tmp"
    with tarfile.open(tmp_tar, "w:gz") as tf:
        info = tf.gettarinfo(core_bin, arcname="language_server")
        info.mode = 0o700
        info.uid = 0
        info.gid = 0
        info.uname = "root"
        info.gname = "root"
        with open(core_bin, "rb") as f:
            tf.addfile(info, f)
    os.chmod(tmp_tar, 0o644)
    os.replace(tmp_tar, dest_tar_gz)
    return sha256_file(dest_tar_gz)


def ensure_pristine_archive(
    archive_path: str = DEFAULT_ARCHIVE_PATH,
    lock_path: str = LOCK_PATH,
    quiet: bool = False,
) -> str:
    """Return path to a SHA-256-verified pristine language_server.tar.gz."""
    lock = load_lock(lock_path)
    expected_archive_sha = str(lock["archive"]["sha256"]).lower()
    expected_bin_sha = str(lock["binary"]["sha256"]).lower()
    os.makedirs(os.path.dirname(os.path.abspath(archive_path)), exist_ok=True)

    # 1. Local cache hit
    if os.path.isfile(archive_path):
        actual = sha256_file(archive_path)
        if actual == expected_archive_sha:
            if not quiet:
                print(f"[fetch-core] Local cache verified: {archive_path} ({actual[:12]}...)")
            return archive_path
        if not quiet:
            print(f"[fetch-core] Local cache SHA mismatch ({actual[:12]} != {expected_archive_sha[:12]}); refreshing...")

    # 2. GitHub Release cache asset
    cache_url = lock.get("release_cache_url", "")
    if cache_url:
        tmp_dl = archive_path + ".dl.tmp"
        try:
            if not quiet:
                print(f"[fetch-core] Downloading release cache: {cache_url}")
            _download_file(cache_url, tmp_dl)
            actual = sha256_file(tmp_dl)
            if actual == expected_archive_sha:
                os.chmod(tmp_dl, 0o644)
                os.replace(tmp_dl, archive_path)
                if not quiet:
                    print(f"[fetch-core] Release cache verified ({actual[:12]}...)")
                return archive_path
            if not quiet:
                print(f"[fetch-core] Release cache SHA mismatch ({actual[:12]} != {expected_archive_sha[:12]})")
        except Exception as e:
            if not quiet:
                print(f"[fetch-core] Release cache unavailable ({e}); trying upstream fallback...")
        finally:
            if os.path.exists(tmp_dl):
                try:
                    os.remove(tmp_dl)
                except OSError:
                    pass

    # 3. Upstream Antigravity tarball fallback
    upstream_url = lock.get("upstream_url", "")
    if not upstream_url:
        raise RuntimeError("Unable to obtain pristine language_server.tar.gz (no upstream_url in core.lock.json)")

    if not quiet:
        print(f"[fetch-core] Downloading upstream fallback: {upstream_url}")
    with tempfile.TemporaryDirectory(prefix="agy_fetch_core_") as tmp:
        tar_path = os.path.join(tmp, "Antigravity.tar.gz")
        raw_bin = os.path.join(tmp, "language_server")
        _download_file(upstream_url, tar_path)
        with tarfile.open(tar_path, "r:gz") as tf:
            members = [m for m in tf.getmembers() if m.isfile() and m.name.endswith("resources/bin/language_server")]
            if not members:
                raise RuntimeError("resources/bin/language_server not found in upstream tarball")
            src = tf.extractfile(members[0])
            if src is None:
                raise RuntimeError("Failed to read resources/bin/language_server from upstream tarball")
            with open(raw_bin, "wb") as out:
                shutil.copyfileobj(src, out, 1048576)

        actual_bin_sha = sha256_file(raw_bin)
        if actual_bin_sha != expected_bin_sha:
            raise RuntimeError(
                f"Upstream binary SHA-256 mismatch: got {actual_bin_sha}, expected {expected_bin_sha}"
            )
        repacked_sha = _repack_pristine_core(raw_bin, archive_path)
        if not quiet:
            print(f"[fetch-core] Repacked verified upstream core (archive={repacked_sha[:12]}...)")
    return archive_path


def main() -> int:
    parser = argparse.ArgumentParser(description="Fetch and verify pristine language_server.tar.gz.")
    parser.add_argument("--dest", default=DEFAULT_ARCHIVE_PATH)
    parser.add_argument("--lock", default=LOCK_PATH)
    parser.add_argument("--quiet", action="store_true")
    args = parser.parse_args()
    ensure_pristine_archive(args.dest, args.lock, quiet=args.quiet)
    return 0


if __name__ == "__main__":
    sys.exit(main())
