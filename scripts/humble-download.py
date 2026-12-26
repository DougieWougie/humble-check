#!/usr/bin/env python3
"""Bulk-download Humble Bundle purchases from the command line.

Downloads files in parallel, grouped by date-prefixed purchase folder and
normalized format subdirectory:

  <dest>/<YYYY-MM-DD>_<purchase>/<format>/<filename>

All downloadable formats are included by default (PDF, EPUB, MOBI, CBZ,
supplements, etc.). Authentication resolves automatically from explicit
cookies (--cookies, --cookie-file, HUMBLE_COOKIE), local browsers (Firefox,
Chrome, Chromium, Brave, Vivaldi, Edge), or an offline --orders-json export.

Optionally pass --missing-from <calibre-library-or-catalog.json> to skip
titles that already match your Calibre library (using the same title
normalization and three-bucket rules as bundlecheck.py).

Usage:
  humble-download.py --list
  humble-download.py --dry-run --purchase "O'Reilly"
  humble-download.py --jobs 6 ~/Books/Humble
  humble-download.py --missing-from ~/Calibre --formats epub,pdf* ~/Books/Humble
"""

from __future__ import annotations

import argparse
import concurrent.futures
import configparser
import dataclasses
import fnmatch
import hashlib
import http.cookiejar
import json
import os
import pathlib
import random
import re
import shutil
import signal
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from collections import defaultdict
from dataclasses import dataclass, field
from typing import Any, Callable, Iterable, Sequence

# --- Constants --------------------------------------------------------------

HUMBLE_BASE_URL = "https://www.humblebundle.com"
UA = "Mozilla/5.0 (X11; Linux x86_64; rv:129.0) Gecko/20100101 Firefox/129.0"

STOP = (
    r"\b(the|a|an|and|edition|ed|revised|updated|first|second|third|fourth|"
    r"fifth|sixth|seventh|eighth|ninth|tenth|1st|2nd|3rd|4th|5th|6th|7th|8th|"
    r"9th|10th)\b"
)

EBOOK_PLATFORMS = frozenset({
    "ebook", "epub", "pdf", "mobi", "prc", "azw", "azw3", "cbz", "cbr", "djvu",
    "kobo", "kindle",
})

NON_EBOOK_PLATFORMS = frozenset({
    "audio", "audiobook", "video", "music", "windows", "mac", "linux",
    "android", "asmjs", "ios", "steam", "epic", "gog", "origin", "uplay",
    "battlenet", "unitywasm", "comedy", "image", "other",
})

CHUNK_SIZE = 128 * 1024
ORDERS_BATCH_SIZE = 40
RETRYABLE_HTTP_CODES = frozenset({429, 500, 502, 503, 504})
REFRESH_HTTP_CODES = frozenset({403, 410})
WINDOWS_EPOCH_OFFSET = 11644473600

BROWSER_CHOICES = ("auto", "firefox", "chrome", "chromium", "brave", "vivaldi", "edge")
CHROMIUM_APPS: dict[str, dict[str, Any]] = {
    "chrome": {
        "linux_roots": [
            "~/.config/google-chrome",
            "~/.var/app/com.google.Chrome/config/google-chrome",
        ],
        "macos_roots": ["~/Library/Application Support/Google/Chrome"],
        "secret_apps": ["chrome", "google-chrome"],
    },
    "chromium": {
        "linux_roots": [
            "~/.config/chromium",
            "~/.var/app/org.chromium.Chromium/config/chromium",
            "~/snap/chromium/common/chromium",
        ],
        "macos_roots": ["~/Library/Application Support/Chromium"],
        "secret_apps": ["chromium"],
    },
    "brave": {
        "linux_roots": [
            "~/.config/BraveSoftware/Brave-Browser",
            "~/.var/app/com.brave.Browser/config/BraveSoftware/Brave-Browser",
        ],
        "macos_roots": ["~/Library/Application Support/BraveSoftware/Brave-Browser"],
        "secret_apps": ["brave", "brave-browser"],
    },
    "vivaldi": {
        "linux_roots": [
            "~/.config/vivaldi",
            "~/.var/app/com.vivaldi.Vivaldi/config/vivaldi",
        ],
        "macos_roots": ["~/Library/Application Support/Vivaldi"],
        "secret_apps": ["vivaldi", "vivaldi-stable"],
    },
    "edge": {
        "linux_roots": [
            "~/.config/microsoft-edge",
            "~/.var/app/com.microsoft.Edge/config/microsoft-edge",
        ],
        "macos_roots": ["~/Library/Application Support/Microsoft Edge"],
        "secret_apps": ["microsoft-edge", "msedge", "edge"],
    },
}


# --- Exceptions -------------------------------------------------------------


class HumbleError(Exception):
    """Base error for humble-download."""


class HumbleAuthError(HumbleError):
    """Authentication missing, expired, or rejected."""


class IntegrityError(HumbleError):
    """Downloaded file failed size or checksum verification."""


class DownloadCancelled(HumbleError):
    """Raised when a download is interrupted by SIGINT."""


# --- Title normalization & Calibre matching (parity with bundlecheck.py) ----


def norm(s: str | None) -> str:
    s = unicodedata.normalize("NFKD", s or "")
    s = "".join(c for c in s if not unicodedata.combining(c))
    s = re.sub(r"[^a-z0-9]+", " ", s.lower())
    s = re.sub(STOP, " ", s)
    return " ".join(s.split())


def base(s: str | None) -> str:
    """Title with any subtitle stripped -- 'Foo: Bar' and 'Foo' collide."""
    return norm(re.split(r"[:(–—]| - ", s or "")[0])


def key_edition(key: str | None) -> str | None:
    """'2nd edition' from an item key like 'fluentpython2ndedition_<bundle>'."""
    m = re.search(r"(\d+)(?:st|nd|rd|th)?(?:edition|e)$", (key or "").rsplit("_", 2)[0])
    if not m:
        return None
    n = int(m.group(1))
    suffix = "th" if 10 <= n % 100 <= 20 else {1: "st", 2: "nd", 3: "rd"}.get(n % 10, "th")
    return f"{n}{suffix} edition"


@dataclass
class CalibreCatalog:
    path: str
    books: dict[int, dict[str, Any]]
    authors: dict[int, list[str]]
    index: dict[str, list[int]]
    toksets: dict[int, frozenset[str]]


def load_calibre_library(path: str) -> CalibreCatalog:
    """Load a Calibre library dir, metadata.db file, or exported catalog JSON."""
    abs_path = os.path.abspath(os.path.expanduser(path))
    books: dict[int, dict[str, Any]] = {}
    authors: dict[int, list[str]] = defaultdict(list)

    if os.path.isdir(abs_path):
        db_path = os.path.join(abs_path, "metadata.db")
        if not os.path.isfile(db_path):
            raise HumbleError(f"no metadata.db under {abs_path}")
        _load_calibre_sqlite(db_path, books, authors)
    elif os.path.isfile(abs_path) and abs_path.lower().endswith(".json"):
        _load_calibre_json(abs_path, books, authors)
    elif os.path.isfile(abs_path):
        _load_calibre_sqlite(abs_path, books, authors)
    else:
        raise HumbleError(f"Calibre library or catalog not found: {abs_path}")

    index: dict[str, list[int]] = defaultdict(list)
    toksets: dict[int, frozenset[str]] = {}
    for bid, meta in books.items():
        btitle = base(meta.get("title"))
        if btitle:
            index[btitle].append(bid)
        toksets[bid] = frozenset(btitle.split())
    return CalibreCatalog(path=abs_path, books=books, authors=dict(authors), index=dict(index), toksets=toksets)


def _load_calibre_sqlite(
    db_path: str,
    books: dict[int, dict[str, Any]],
    authors: dict[int, list[str]],
) -> None:
    uri = f"file:{urllib.parse.quote(db_path)}?mode=ro"
    db = sqlite3.connect(uri, uri=True)
    db.row_factory = sqlite3.Row
    try:
        for r in db.execute("SELECT id, title, pubdate FROM books"):
            books[int(r["id"])] = {
                "id": int(r["id"]),
                "title": r["title"] or "",
                "pubdate": str(r["pubdate"])[:10] if r["pubdate"] else "",
            }
        for r in db.execute(
            "SELECT book, name FROM books_authors_link l "
            "JOIN authors a ON a.id = l.author ORDER BY l.id"
        ):
            authors[int(r["book"])].append(r["name"])
    finally:
        db.close()


def _load_calibre_json(
    json_path: str,
    books: dict[int, dict[str, Any]],
    authors: dict[int, list[str]],
) -> None:
    with open(json_path, "r", encoding="utf-8") as f:
        data = json.load(f)
    if isinstance(data, dict) and isinstance(data.get("books"), list):
        rows = data["books"]
    elif isinstance(data, list):
        rows = data
    else:
        raise HumbleError(f"unrecognized catalog JSON structure in {json_path}")
    for i, row in enumerate(rows, start=1):
        if not isinstance(row, dict) or not row.get("title"):
            continue
        bid = int(row.get("id", i))
        pubdate = row.get("pubdate")
        books[bid] = {
            "id": bid,
            "title": str(row["title"]),
            "pubdate": str(pubdate)[:10] if pubdate else "",
        }
        raw_authors = row.get("authors")
        if isinstance(raw_authors, list):
            authors[bid] = [str(a) for a in raw_authors if a]
        elif isinstance(raw_authors, str) and raw_authors.strip():
            authors[bid] = [a.strip() for a in raw_authors.split("&") if a.strip()]


def classify_against_calibre(
    title: str,
    books: dict[int, dict[str, Any]],
    index: dict[str, list[int]],
    toksets: dict[int, frozenset[str]],
) -> tuple[str, list[int]]:
    """Classify a title against Calibre index -> ('OWNED?'|'NEAR'|'NOT IN LIBRARY', ids)."""
    k = base(title)
    if k and index.get(k):
        return ("OWNED?", list(index[k]))
    toks = frozenset(k.split())
    if len(toks) >= 2:
        hits = [
            bid for bid, ts in toksets.items()
            if len(ts) >= 2 and (toks <= ts or ts <= toks)
        ]
        if hits:
            return ("NEAR", hits)
    return ("NOT IN LIBRARY", [])


# --- Path & format sanitization ---------------------------------------------


def sanitize_segment(text: str | None, max_len: int = 120) -> str:
    """Make a single safe filesystem path segment."""
    if not text:
        return "unknown"
    s = unicodedata.normalize("NFKC", text)
    s = s.replace("'", "").replace("\u2019", "").replace("\u2018", "")
    s = re.sub(r"[^A-Za-z0-9._-]+", "_", s)
    s = re.sub(r"_+", "_", s)
    s = s.strip("_.-")
    if max_len > 0 and len(s) > max_len:
        s = s[:max_len].rstrip("_.-")
    if not s or s in (".", ".."):
        return "unknown"
    return s


def extract_date_prefix(created: str | None) -> str | None:
    if not created or not isinstance(created, str):
        return None
    m = re.match(r"^(\d{4}-\d{2}-\d{2})", created.strip())
    return m.group(1) if m else None


def purchase_dir_name(
    product_name: str | None,
    created: str | None,
    gamekey: str,
) -> str:
    label = (product_name or "").strip() or gamekey or "unknown_purchase"
    safe = sanitize_segment(label)
    date = extract_date_prefix(created)
    return f"{date}_{safe}" if date else safe


def _url_ext_slug(url: str | None) -> str:
    if not url:
        return ""
    path = urllib.parse.unquote(urllib.parse.urlparse(url).path)
    basename = os.path.basename(path)
    lower = basename.lower()
    for compound in (".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst"):
        if lower.endswith(compound):
            return compound.lstrip(".").replace(".", "-")
    _, ext = os.path.splitext(lower)
    ext = ext.lstrip(".")
    return re.sub(r"[^a-z0-9]+", "-", ext).strip("-")


def normalize_format_dir(
    raw_name: str | None,
    url: str | None = None,
    platform: str | None = None,
) -> str:
    cleaned = (raw_name or "").strip().replace("'", "").replace("\u2019", "")
    slug = re.sub(r"[^a-z0-9]+", "-", cleaned.lower()).strip("-")
    if not slug or slug == "download":
        ext_slug = _url_ext_slug(url)
        if ext_slug:
            return ext_slug
        plat_slug = re.sub(r"[^a-z0-9]+", "-", (platform or "").lower()).strip("-")
        return plat_slug or "other"
    return slug


def _parse_content_disposition_filename(header: str | None) -> str | None:
    if not header:
        return None
    m_star = re.search(r"filename\*\s*=\s*(?:UTF-8''|utf-8'')?([^;\r\n]+)", header)
    if m_star:
        return urllib.parse.unquote(m_star.group(1).strip().strip('"'))
    m = re.search(r'filename\s*=\s*"([^"]+)"', header)
    if m:
        return m.group(1).strip()
    m_unq = re.search(r"filename\s*=\s*([^;\r\n]+)", header)
    if m_unq:
        return m_unq.group(1).strip()
    return None


def _safe_filename(name: str) -> str | None:
    cleaned = name.replace("\x00", "")
    cleaned = cleaned.replace("\\", "/")
    cleaned = os.path.basename(cleaned).strip()
    if not cleaned or cleaned in (".", ".."):
        return None
    # Remove control chars and path-unsafe characters while preserving readable dots/spaces/hyphens
    cleaned = re.sub(r'[\x00-\x1f\x7f<>:"/\\|?*]+', "_", cleaned)
    cleaned = cleaned.strip(" .")
    if not cleaned or cleaned in (".", ".."):
        return None
    return cleaned


def derive_filename(
    url: str,
    subproduct_name: str,
    format_dir: str,
    content_disposition: str | None = None,
) -> str:
    cd_name = _parse_content_disposition_filename(content_disposition)
    if cd_name:
        safe = _safe_filename(cd_name)
        if safe:
            return safe

    url_path = urllib.parse.unquote(urllib.parse.urlparse(url).path)
    base_name = os.path.basename(url_path)
    if base_name:
        safe = _safe_filename(base_name)
        if safe:
            return safe

    ext = format_dir.split("-")[0] if format_dir and format_dir != "other" else "bin"
    return f"{sanitize_segment(subproduct_name)}.{ext}"


def human_size(num_bytes: int | float | None) -> str:
    if num_bytes is None or num_bytes < 0:
        return "?"
    size = float(num_bytes)
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if size < 1024.0 or unit == "TB":
            if unit == "B":
                return f"{int(size)} {unit}"
            return f"{size:.1f} {unit}"
        size /= 1024.0
    return f"{size:.1f} TB"


# --- Authentication & automatic browser cookie reading ----------------------


def normalize_cookie_header(raw: str) -> str:
    trimmed = raw.strip()
    if trimmed.lower().startswith("cookie:"):
        trimmed = trimmed.split(":", 1)[1].strip()
    if not trimmed:
        return ""
    if "=" in trimmed:
        return trimmed
    return f"_simpleauth_sess={trimmed}"


def is_humble_host(host: str | None) -> bool:
    if not host:
        return False
    h = host.lower().lstrip(".")
    return h == "humblebundle.com" or h.endswith(".humblebundle.com")


def has_auth_cookie(cookies: dict[str, str]) -> bool:
    if not cookies:
        return False
    for name in cookies:
        low = name.lower()
        if low in ("_simpleauth_sess", "ory_kratos_session") or "sess" in low or "auth" in low:
            return True
    return False


def _cookie_priority_score(cookies: dict[str, str]) -> int:
    if "_simpleauth_sess" in cookies and cookies["_simpleauth_sess"]:
        return 3
    if "ory_kratos_session" in cookies and cookies["ory_kratos_session"]:
        return 2
    if has_auth_cookie(cookies):
        return 1
    return 0


def _cookies_dict_to_header(cookies: dict[str, str]) -> str:
    return "; ".join(f"{k}={v}" for k, v in cookies.items() if k and v is not None)


def read_netscape_cookies(path: str) -> tuple[str, str]:
    abs_path = os.path.abspath(os.path.expanduser(path))
    if not os.path.isfile(abs_path):
        raise HumbleAuthError(f"cookies file not found: {abs_path}")
    jar = http.cookiejar.MozillaCookieJar()
    try:
        jar.load(abs_path, ignore_discard=True, ignore_expires=False)
    except (http.cookiejar.LoadError, ValueError, OSError) as exc:
        try:
            sample = pathlib.Path(abs_path).read_text(encoding="utf-8", errors="replace").strip()
        except OSError:
            sample = ""
        if sample and ("_simpleauth_sess" in sample or "=" in sample.splitlines()[0]):
            raise HumbleAuthError(
                f"{abs_path} does not look like a Netscape cookies.txt file; "
                f"if it holds a raw cookie header or token, use --cookie-file instead ({exc})"
            ) from exc
        raise HumbleAuthError(f"failed to parse Netscape cookies file {abs_path}: {exc}") from exc

    now = time.time()
    cookies: dict[str, str] = {}
    for c in jar:
        if not is_humble_host(c.domain):
            continue
        if c.expires is not None and c.expires > 0 and c.expires < now:
            continue
        cookies[c.name] = c.value or ""
    if not cookies:
        raise HumbleAuthError(f"no active humblebundle.com cookies found in {abs_path}")
    return _cookies_dict_to_header(cookies), f"Netscape cookies ({abs_path})"


def read_raw_cookie_file(path: str) -> tuple[str, str]:
    abs_path = os.path.abspath(os.path.expanduser(path))
    if not os.path.isfile(abs_path):
        raise HumbleAuthError(f"cookie file not found: {abs_path}")
    raw = pathlib.Path(abs_path).read_text(encoding="utf-8")
    header = normalize_cookie_header(raw)
    if not header:
        raise HumbleAuthError(f"cookie file is empty: {abs_path}")
    return header, f"cookie file ({abs_path})"


def _copy_sqlite_with_wal(src_db: str, dst_dir: str) -> str:
    dst_db = os.path.join(dst_dir, os.path.basename(src_db))
    shutil.copy2(src_db, dst_db)
    for suffix in ("-wal", "-shm"):
        sidecar = src_db + suffix
        if os.path.isfile(sidecar):
            shutil.copy2(sidecar, dst_db + suffix)
    return dst_db


def _discover_firefox_cookie_dbs(profile_path: str | None = None) -> list[str]:
    if profile_path:
        p = os.path.expanduser(profile_path)
        if os.path.isfile(p):
            return [p]
        db = os.path.join(p, "cookies.sqlite")
        return [db] if os.path.isfile(db) else []

    if sys.platform == "darwin":
        roots = [os.path.expanduser("~/Library/Application Support/Firefox")]
    else:
        roots = [
            os.path.expanduser("~/.mozilla/firefox"),
            os.path.expanduser("~/.var/app/org.mozilla.firefox/.mozilla/firefox"),
            os.path.expanduser("~/snap/firefox/common/.mozilla/firefox"),
        ]

    default_dbs: list[str] = []
    other_dbs: list[str] = []
    seen: set[str] = set()

    for root in roots:
        if not os.path.isdir(root):
            continue
        preferred_paths: set[str] = set()
        for ini_name in ("installs.ini", "profiles.ini"):
            ini_path = os.path.join(root, ini_name)
            if not os.path.isfile(ini_path):
                continue
            cfg = configparser.ConfigParser(interpolation=None)
            try:
                cfg.read(ini_path, encoding="utf-8")
            except (configparser.Error, OSError):
                continue
            for section in cfg.sections():
                is_default = (
                    cfg.get(section, "Default", fallback="") == "1"
                    or section.startswith("Install")
                )
                if ini_name == "installs.ini" and cfg.has_option(section, "Default"):
                    rel = cfg.get(section, "Default")
                    preferred_paths.add(os.path.normpath(os.path.join(root, rel)))
                elif is_default and cfg.has_option(section, "Path"):
                    rel = cfg.get(section, "Path")
                    is_rel = cfg.get(section, "IsRelative", fallback="1") == "1"
                    full = os.path.join(root, rel) if is_rel else rel
                    preferred_paths.add(os.path.normpath(full))

        candidates = [root]
        profiles_subdir = os.path.join(root, "Profiles")
        if os.path.isdir(profiles_subdir):
            candidates.append(profiles_subdir)

        for cand_root in candidates:
            try:
                entries = list(os.scandir(cand_root))
            except OSError:
                continue
            for entry in entries:
                if not entry.is_dir():
                    continue
                db = os.path.join(entry.path, "cookies.sqlite")
                if not os.path.isfile(db):
                    continue
                norm_db = os.path.normpath(db)
                if norm_db in seen:
                    continue
                seen.add(norm_db)
                if os.path.normpath(entry.path) in preferred_paths:
                    default_dbs.append(norm_db)
                else:
                    other_dbs.append(norm_db)

    other_dbs.sort(key=lambda p: os.path.getmtime(p), reverse=True)
    default_dbs.sort(key=lambda p: os.path.getmtime(p), reverse=True)
    return default_dbs + other_dbs


def read_firefox_cookies(profile_path: str | None = None) -> tuple[str, str] | None:
    dbs = _discover_firefox_cookie_dbs(profile_path)
    best: tuple[int, dict[str, str], str] | None = None
    now = time.time()

    for db_path in dbs:
        cookies: dict[str, str] = {}
        try:
            with tempfile.TemporaryDirectory() as tmpdir:
                tmp_db = _copy_sqlite_with_wal(db_path, tmpdir)
                conn = sqlite3.connect(f"file:{urllib.parse.quote(tmp_db)}?mode=ro", uri=True)
                try:
                    rows = conn.execute(
                        "SELECT host, name, value, expiry FROM moz_cookies "
                        "WHERE host LIKE '%humblebundle.com'"
                    ).fetchall()
                finally:
                    conn.close()
        except (sqlite3.Error, OSError):
            continue

        for host, name, value, expiry in rows:
            if not is_humble_host(host):
                continue
            if expiry and int(expiry) > 0:
                exp = float(expiry)
                # Normalize millisecond expiries if ever encountered
                if exp > 1e12:
                    exp /= 1000.0
                if exp < now:
                    continue
            if name:
                cookies[str(name)] = str(value or "")

        if not cookies:
            continue
        score = _cookie_priority_score(cookies)
        if best is None or score > best[0]:
            best = (score, cookies, db_path)
        if score >= 3:
            break

    if best is None:
        return None
    _, cookies, db_path = best
    profile_name = os.path.basename(os.path.dirname(db_path))
    return _cookies_dict_to_header(cookies), f"Firefox profile '{profile_name}' ({db_path})"


def _discover_chromium_cookie_dbs(
    browser: str,
    profile_path: str | None = None,
) -> list[str]:
    if profile_path:
        p = os.path.expanduser(profile_path)
        if os.path.isfile(p):
            return [p]
        for rel in ("Cookies", os.path.join("Network", "Cookies")):
            cand = os.path.join(p, rel)
            if os.path.isfile(cand):
                return [cand]
        return []

    spec = CHROMIUM_APPS[browser]
    roots = spec["macos_roots"] if sys.platform == "darwin" else spec["linux_roots"]
    results: list[str] = []
    seen: set[str] = set()

    for raw_root in roots:
        root = os.path.expanduser(raw_root)
        if not os.path.isdir(root):
            continue
        profile_dirs: list[str] = []
        default_dir = os.path.join(root, "Default")
        if os.path.isdir(default_dir):
            profile_dirs.append(default_dir)
        try:
            for entry in sorted(os.scandir(root), key=lambda e: e.name):
                if entry.is_dir() and entry.name.startswith("Profile "):
                    profile_dirs.append(entry.path)
        except OSError:
            pass
        profile_dirs.append(root)

        for pdir in profile_dirs:
            for rel in ("Cookies", os.path.join("Network", "Cookies")):
                cand = os.path.join(pdir, rel)
                if os.path.isfile(cand):
                    norm_cand = os.path.normpath(cand)
                    if norm_cand not in seen:
                        seen.add(norm_cand)
                        results.append(norm_cand)
    results.sort(key=lambda p: (0 if f"{os.sep}Default{os.sep}" in p else 1, -os.path.getmtime(p)))
    return results


def _get_chromium_secret_password(app_names: Sequence[str]) -> bytes | None:
    """Query GNOME Keyring / Secret Service for Chromium Safe Storage password."""
    # 1. Try secretstorage Python library
    try:
        import secretstorage  # type: ignore[import-not-found]

        bus = secretstorage.dbus_init()
        try:
            collection = secretstorage.get_default_collection(bus)
            if collection.is_locked():
                collection.unlock()
            for item in collection.get_all_items():
                attrs = item.get_attributes() or {}
                app = attrs.get("application", "").lower()
                schema = attrs.get("xdg:schema", "")
                if app in app_names or (
                    schema == "chrome_libsecret_os_crypt_password_v2"
                    and any(a in app for a in app_names)
                ):
                    secret = item.get_secret()
                    if secret:
                        return secret
        finally:
            try:
                bus.close()
            except Exception:
                pass
    except Exception:
        pass

    # 2. Try secret-tool CLI fallback
    if shutil.which("secret-tool"):
        for app in app_names:
            try:
                proc = subprocess.run(
                    ["secret-tool", "lookup", "application", app],
                    capture_output=True,
                    timeout=5,
                    check=False,
                )
                if proc.returncode == 0 and proc.stdout:
                    return proc.stdout.rstrip(b"\r\n")
            except (OSError, subprocess.SubprocessError):
                pass
    return None


def _aes_128_cbc_decrypt(key: bytes, iv: bytes, ciphertext: bytes) -> bytes | None:
    if not ciphertext or len(ciphertext) % 16 != 0:
        return None
    # 1. Prefer cryptography library
    try:
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes  # type: ignore[import-not-found]

        decryptor = Cipher(algorithms.AES(key), modes.CBC(iv)).decryptor()
        return decryptor.update(ciphertext) + decryptor.finalize()
    except Exception:
        pass

    # 2. Fallback to openssl CLI
    if shutil.which("openssl"):
        try:
            proc = subprocess.run(
                [
                    "openssl", "enc", "-d", "-aes-128-cbc", "-nopad",
                    "-K", key.hex(),
                    "-iv", iv.hex(),
                ],
                input=ciphertext,
                capture_output=True,
                timeout=5,
                check=False,
            )
            if proc.returncode == 0 and proc.stdout:
                return proc.stdout
        except (OSError, subprocess.SubprocessError):
            pass
    return None


def _strip_pkcs7(data: bytes) -> bytes | None:
    if not data:
        return None
    pad = data[-1]
    if pad < 1 or pad > 16 or pad > len(data):
        return None
    if data[-pad:] != bytes([pad]) * pad:
        return None
    return data[:-pad]


def decrypt_chromium_linux_value(
    encrypted_value: bytes,
    host_key: str,
    app_names: Sequence[str],
    meta_version: int = 0,
    secret_cache: dict[tuple[str, ...], bytes] | None = None,
) -> str | None:
    """Decrypt a Chromium v10/v11 encrypted cookie value on Linux."""
    if not encrypted_value or len(encrypted_value) < 4:
        return None
    prefix = encrypted_value[:3]
    if prefix not in (b"v10", b"v11"):
        return None
    ciphertext = encrypted_value[3:]

    if prefix == b"v10":
        password = b"peanuts"
    else:
        cache_key = tuple(app_names)
        if secret_cache is not None and cache_key in secret_cache:
            password = secret_cache[cache_key]
        else:
            password = _get_chromium_secret_password(app_names) or b"peanuts"
            if secret_cache is not None:
                secret_cache[cache_key] = password

    key = hashlib.pbkdf2_hmac("sha1", password, b"saltysalt", 1, 16)
    iv = b" " * 16
    raw_plain = _aes_128_cbc_decrypt(key, iv, ciphertext)
    if raw_plain is None:
        return None
    plain = _strip_pkcs7(raw_plain)
    if plain is None:
        return None

    # Chrome 130+ (meta.version >= 24) prepends SHA-256(host_key) to the cookie value
    host_digest = hashlib.sha256(host_key.encode("utf-8")).digest()
    if len(plain) >= 32 and plain[:32] == host_digest:
        plain = plain[32:]
    elif meta_version >= 24 and len(plain) >= 32:
        # Try stripping only if decoding full bytes fails
        try:
            return plain.decode("utf-8")
        except UnicodeDecodeError:
            plain = plain[32:]

    try:
        return plain.decode("utf-8")
    except UnicodeDecodeError:
        return None


def read_chromium_cookies(
    browser: str,
    profile_path: str | None = None,
) -> tuple[str, str] | None:
    if browser not in CHROMIUM_APPS:
        raise HumbleAuthError(f"unsupported Chromium browser: {browser}")
    app_names = CHROMIUM_APPS[browser]["secret_apps"]
    dbs = _discover_chromium_cookie_dbs(browser, profile_path)
    best: tuple[int, dict[str, str], str] | None = None
    now = time.time()
    secret_cache: dict[tuple[str, ...], bytes] = {}

    for db_path in dbs:
        cookies: dict[str, str] = {}
        meta_version = 0
        try:
            with tempfile.TemporaryDirectory() as tmpdir:
                tmp_db = _copy_sqlite_with_wal(db_path, tmpdir)
                conn = sqlite3.connect(f"file:{urllib.parse.quote(tmp_db)}?mode=ro", uri=True)
                try:
                    try:
                        mrow = conn.execute(
                            "SELECT value FROM meta WHERE key = 'version'"
                        ).fetchone()
                        if mrow and mrow[0] is not None:
                            meta_version = int(mrow[0])
                    except (sqlite3.Error, ValueError):
                        meta_version = 0
                    rows = conn.execute(
                        "SELECT host_key, name, value, encrypted_value, expires_utc "
                        "FROM cookies WHERE host_key LIKE '%humblebundle.com'"
                    ).fetchall()
                finally:
                    conn.close()
        except (sqlite3.Error, OSError):
            continue

        for host_key, name, value, enc_value, expires_utc in rows:
            if not is_humble_host(host_key) or not name:
                continue
            if expires_utc and int(expires_utc) > 0:
                exp_unix = (int(expires_utc) / 1_000_000.0) - WINDOWS_EPOCH_OFFSET
                if exp_unix < now:
                    continue
            cookie_val = ""
            if value:
                cookie_val = str(value)
            elif enc_value:
                enc_bytes = bytes(enc_value) if not isinstance(enc_value, (bytes, bytearray)) else bytes(enc_value)
                decrypted = decrypt_chromium_linux_value(
                    enc_bytes,
                    str(host_key),
                    app_names,
                    meta_version=meta_version,
                    secret_cache=secret_cache,
                )
                if decrypted is not None:
                    cookie_val = decrypted
            if cookie_val:
                cookies[str(name)] = cookie_val

        if not cookies:
            continue
        score = _cookie_priority_score(cookies)
        if best is None or score > best[0]:
            best = (score, cookies, db_path)
        if score >= 3:
            break

    if best is None:
        return None
    _, cookies, db_path = best
    return _cookies_dict_to_header(cookies), f"{browser.capitalize()} ({db_path})"


def read_browser_cookies(
    browser: str = "auto",
    profile_path: str | None = None,
) -> tuple[str, str] | None:
    if browser == "firefox":
        return read_firefox_cookies(profile_path)
    if browser in CHROMIUM_APPS:
        return read_chromium_cookies(browser, profile_path)
    if browser != "auto":
        raise HumbleAuthError(f"unsupported browser: {browser}")

    # Auto mode: try Firefox first, then Chromium-family browsers; prefer highest auth score.
    best_result: tuple[int, str, str] | None = None
    candidates: list[tuple[str, Callable[[], tuple[str, str] | None]]] = [
        ("firefox", lambda: read_firefox_cookies(profile_path)),
    ]
    for name in ("chrome", "chromium", "brave", "vivaldi", "edge"):
        candidates.append((name, lambda n=name: read_chromium_cookies(n, profile_path)))

    for _, loader in candidates:
        res = loader()
        if not res:
            continue
        header, desc = res
        parsed = {
            part.split("=", 1)[0].strip(): part.split("=", 1)[1].strip()
            for part in header.split(";")
            if "=" in part
        }
        score = _cookie_priority_score(parsed)
        if best_result is None or score > best_result[0]:
            best_result = (score, header, desc)
        if score >= 3:
            break

    if best_result is None:
        return None
    return best_result[1], best_result[2]


def resolve_auth(args: argparse.Namespace) -> tuple[str | None, str]:
    """Resolve cookies without ever logging secret values."""
    if args.orders_json:
        # Offline mode does not require cookies, but use explicit ones if supplied for URL refresh
        if args.cookies:
            return read_netscape_cookies(args.cookies)
        if args.cookie_file:
            return read_raw_cookie_file(args.cookie_file)
        env_cookie = os.environ.get("HUMBLE_COOKIE", "").strip()
        if env_cookie:
            return normalize_cookie_header(env_cookie), "HUMBLE_COOKIE environment variable"
        return None, f"offline orders JSON ({args.orders_json})"

    if args.cookies:
        return read_netscape_cookies(args.cookies)
    if args.cookie_file:
        return read_raw_cookie_file(args.cookie_file)
    env_cookie = os.environ.get("HUMBLE_COOKIE", "").strip()
    if env_cookie:
        return normalize_cookie_header(env_cookie), "HUMBLE_COOKIE environment variable"

    browser = args.browser or "auto"
    found = read_browser_cookies(browser, args.browser_profile)
    if found:
        return found

    raise HumbleAuthError(
        "No Humble Bundle cookies found.\n"
        "Sign in to humblebundle.com in Firefox/Chrome/Chromium/Brave/Vivaldi/Edge,\n"
        "or supply credentials via one of:\n"
        "  --cookies <cookies.txt>      (Netscape format)\n"
        "  --cookie-file <file>         (raw Cookie header or _simpleauth_sess token)\n"
        "  HUMBLE_COOKIE=...            (environment variable)\n"
        "  --orders-json <orders.json>  (offline export fallback)"
    )


# --- Humble API client & order parsing --------------------------------------


class HumbleClient:
    def __init__(
        self,
        cookie_header: str | None,
        user_agent: str = UA,
        api_base: str = HUMBLE_BASE_URL,
        timeout: int = 30,
    ) -> None:
        self.cookie_header = cookie_header
        self.user_agent = user_agent
        self.api_base = api_base.rstrip("/")
        self.timeout = timeout

    def _get_json(self, url: str) -> Any:
        headers = {
            "User-Agent": self.user_agent,
            "Accept": "application/json",
            "X-Requested-With": "XMLHttpRequest",
        }
        if self.cookie_header:
            headers["Cookie"] = self.cookie_header
        req = urllib.request.Request(url, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                raw = resp.read().decode("utf-8", "replace")
                return json.loads(raw)
        except urllib.error.HTTPError as exc:
            code = exc.code
            exc.close()
            if code in (401, 403):
                raise HumbleAuthError(
                    f"Humble session expired or blocked (HTTP {code}). "
                    "Refresh your browser login, pass --cookies, or use --orders-json."
                ) from exc
            raise HumbleError(f"HTTP {code} fetching {url}") from exc
        except (urllib.error.URLError, TimeoutError, OSError, json.JSONDecodeError) as exc:
            raise HumbleError(f"Failed fetching {url}: {exc}") from exc

    def fetch_gamekeys(self) -> list[str]:
        data = self._get_json(f"{self.api_base}/api/v1/user/order")
        if not isinstance(data, list):
            raise HumbleError("Unexpected response from /api/v1/user/order")
        seen: dict[str, None] = {}
        for row in data:
            if isinstance(row, dict):
                gk = str(row.get("gamekey") or "").strip()
                if gk:
                    seen.setdefault(gk, None)
        return list(seen.keys())

    def fetch_orders_batch(self, gamekeys: Sequence[str]) -> dict[str, dict[str, Any]]:
        if not gamekeys:
            return {}
        params = [("all_tpkds", "true")] + [("gamekeys", gk) for gk in gamekeys]
        query = urllib.parse.urlencode(params)
        url = f"{self.api_base}/api/v1/orders?{query}"
        data = self._get_json(url)
        if not isinstance(data, dict):
            raise HumbleError("Unexpected response from /api/v1/orders")
        return {str(k): v for k, v in data.items() if isinstance(v, dict)}

    def fetch_all_orders(
        self,
        filter_gamekeys: Sequence[str] | None = None,
        on_progress: Callable[[str], None] | None = None,
    ) -> list[dict[str, Any]]:
        if filter_gamekeys:
            gamekeys = list(dict.fromkeys(gk.strip() for gk in filter_gamekeys if gk.strip()))
        else:
            if on_progress:
                on_progress("Fetching Humble order list...")
            gamekeys = self.fetch_gamekeys()

        orders: list[dict[str, Any]] = []
        total = len(gamekeys)
        for start in range(0, total, ORDERS_BATCH_SIZE):
            chunk = gamekeys[start : start + ORDERS_BATCH_SIZE]
            if on_progress:
                on_progress(f"Fetching order details {start + len(chunk)}/{total}...")
            batch = self.fetch_orders_batch(chunk)
            for gk in chunk:
                order = batch.get(gk)
                if order:
                    orders.append(order)
            for k, v in batch.items():
                if k not in chunk:
                    orders.append(v)
        return orders

    def fetch_single_order(self, gamekey: str) -> dict[str, Any]:
        url = f"{self.api_base}/api/v1/order/{urllib.parse.quote(gamekey)}?all_tpkds=true"
        data = self._get_json(url)
        if not isinstance(data, dict):
            raise HumbleError(f"Unexpected response for order {gamekey}")
        return data


def load_orders_json(path: str) -> list[dict[str, Any]]:
    abs_path = os.path.abspath(os.path.expanduser(path))
    if not os.path.isfile(abs_path):
        raise HumbleError(f"orders JSON file not found: {abs_path}")
    with open(abs_path, "r", encoding="utf-8") as f:
        root = json.load(f)
    if isinstance(root, list):
        return [o for o in root if isinstance(o, dict)]
    if isinstance(root, dict):
        if "subproducts" in root and "gamekey" in root:
            return [root]
        return [v for v in root.values() if isinstance(v, dict)]
    raise HumbleError(f"unrecognized orders JSON format in {abs_path}")


def is_ebook_subproduct(sub: dict[str, Any]) -> bool:
    """Mirror HumbleOrdersParser.isEbookSubproduct."""
    downloads = sub.get("downloads") or []
    if not isinstance(downloads, list):
        return False
    for dl in downloads:
        if not isinstance(dl, dict):
            continue
        platform = str(dl.get("platform") or "").lower()
        if platform in EBOOK_PLATFORMS:
            return True
        if platform and platform in NON_EBOOK_PLATFORMS:
            continue
        structs = dl.get("download_struct") or []
        if isinstance(structs, list):
            for st in structs:
                if not isinstance(st, dict):
                    continue
                name = str(st.get("name") or "").lower()
                if name in {"epub", "pdf", "mobi", "prc", "cbz", "cbr", "azw3"}:
                    return True
    return False


# --- Planning & filtering ---------------------------------------------------


@dataclass
class DownloadTask:
    gamekey: str
    purchase_name: str
    purchase_date: str | None
    purchase_dir: str
    subproduct_name: str
    subproduct_machine_name: str | None
    platform: str | None
    format_raw: str
    format_dir: str
    filename: str
    dest_path: pathlib.Path
    url: str
    file_size: int | None = None
    md5: str | None = None
    sha1: str | None = None
    calibre_bucket: str | None = None
    calibre_matches: list[str] = field(default_factory=list)


@dataclass
class SkippedCandidate:
    purchase_dir: str
    subproduct_name: str
    edition: str | None
    bucket: str
    calibre_matches: list[str]


@dataclass
class DownloadPlan:
    tasks: list[DownloadTask]
    purchases_matched: int
    skipped_calibre: list[SkippedCandidate] = field(default_factory=list)
    skipped_no_url: int = 0
    skipped_by_format: int = 0
    skipped_non_ebook: int = 0

    @property
    def total_bytes(self) -> int:
        return sum(t.file_size for t in self.tasks if t.file_size is not None)

    @property
    def unknown_size_count(self) -> int:
        return sum(1 for t in self.tasks if t.file_size is None)


@dataclass
class DownloadResult:
    task: DownloadTask
    status: str  # "downloaded", "skipped", "failed", "cancelled"
    bytes_written: int = 0
    error: str | None = None


def _expand_format_patterns(raw_list: Sequence[str] | None) -> list[str]:
    if not raw_list:
        return []
    out: list[str] = []
    for entry in raw_list:
        for part in entry.split(","):
            slug = re.sub(r"[^a-z0-9*?\[\]-]+", "-", part.strip().lower()).strip("-")
            if slug:
                out.append(slug)
    return out


def _matches_any_format(format_dir: str, format_raw: str, patterns: Sequence[str]) -> bool:
    f_dir = format_dir.lower()
    f_raw = format_raw.lower()
    for pat in patterns:
        if fnmatch.fnmatchcase(f_dir, pat) or fnmatch.fnmatchcase(f_raw, pat):
            return True
    return False


def _compile_purchase_patterns(raw_patterns: Sequence[str] | None) -> list[re.Pattern[str]]:
    compiled: list[re.Pattern[str]] = []
    for p in raw_patterns or []:
        if not p:
            continue
        try:
            compiled.append(re.compile(p, re.IGNORECASE))
        except re.error:
            compiled.append(re.compile(re.escape(p), re.IGNORECASE))
    return compiled


def _format_calibre_match_lines(
    sub_name: str,
    ids: list[int],
    catalog: CalibreCatalog,
) -> list[str]:
    out: list[str] = []
    sub_norm = norm(sub_name)
    for bid in ids:
        m = catalog.books[bid]
        au = catalog.authors.get(bid, [])
        differ = " [titles differ -- check edition]" if sub_norm != norm(m["title"]) else ""
        out.append(
            f"id={bid} {m['title']!r} authors={au} pubdate={m.get('pubdate') or '?'}{differ}"
        )
    return out


def _extract_web_url(struct: dict[str, Any]) -> str | None:
    url_obj = struct.get("url")
    if isinstance(url_obj, dict):
        web = url_obj.get("web")
        if isinstance(web, str) and web.startswith(("http://", "https://")):
            return web
    elif isinstance(url_obj, str) and url_obj.startswith(("http://", "https://")):
        return url_obj
    return None


def _parse_file_size(struct: dict[str, Any]) -> int | None:
    val = struct.get("file_size")
    if val is None or isinstance(val, bool):
        return None
    try:
        size = int(val)
        return size if size >= 0 else None
    except (TypeError, ValueError):
        return None


def plan_downloads(
    orders: Sequence[dict[str, Any]],
    dest_dir: str | pathlib.Path,
    *,
    purchase_patterns: Sequence[str] | None = None,
    gamekeys: Sequence[str] | None = None,
    since: str | None = None,
    formats: Sequence[str] | None = None,
    exclude_formats: Sequence[str] | None = None,
    ebooks_only: bool = False,
    calibre: CalibreCatalog | None = None,
    skip_near: bool = False,
    include_owned_candidates: bool = False,
) -> DownloadPlan:
    dest_root = pathlib.Path(dest_dir).expanduser()
    compiled_purchases = _compile_purchase_patterns(purchase_patterns)
    gk_filter = {g.strip().lower() for g in (gamekeys or []) if g.strip()}
    inc_formats = _expand_format_patterns(formats)
    exc_formats = _expand_format_patterns(exclude_formats)
    since_clean = since.strip() if since else None

    # 1. Filter orders & compute deterministic purchase folder names
    matched_orders: list[tuple[dict[str, Any], str, str, str | None, str]] = []
    dir_to_gks: dict[str, set[str]] = defaultdict(set)

    for order in orders:
        if not isinstance(order, dict):
            continue
        gk = str(order.get("gamekey") or "").strip()
        if gk_filter and gk.lower() not in gk_filter:
            continue
        product = order.get("product") if isinstance(order.get("product"), dict) else {}
        pname = str(product.get("human_name") or order.get("human_name") or gk or "Unknown Purchase").strip()
        created = str(order.get("created") or "").strip()
        pdate = extract_date_prefix(created)

        if since_clean and (not pdate or pdate < since_clean):
            continue
        if compiled_purchases and not any(
            rx.search(pname) or rx.search(gk) for rx in compiled_purchases
        ):
            continue

        pdir = purchase_dir_name(pname, created, gk)
        matched_orders.append((order, gk, pname, pdate, pdir))
        dir_to_gks[pdir].add(gk)

    # Disambiguate purchase folder name collisions across distinct gamekeys
    colliding_dirs = {d for d, gks in dir_to_gks.items() if len(gks) > 1}

    # 2. Extract download tasks
    raw_tasks: list[DownloadTask] = []
    skipped_calibre: list[SkippedCandidate] = []
    skipped_no_url = 0
    skipped_by_format = 0
    skipped_non_ebook = 0

    for order, gk, pname, pdate, pdir in matched_orders:
        if pdir in colliding_dirs and gk:
            pdir = f"{pdir}_{sanitize_segment(gk[:8], max_len=8)}"

        subproducts = order.get("subproducts") or []
        if not isinstance(subproducts, list):
            continue

        for sub in subproducts:
            if not isinstance(sub, dict):
                continue
            sub_name = str(sub.get("human_name") or sub.get("machine_name") or "item").strip()
            sub_mname = str(sub.get("machine_name") or "").strip() or None

            if ebooks_only and not is_ebook_subproduct(sub):
                skipped_non_ebook += 1
                continue

            cal_bucket: str | None = None
            cal_lines: list[str] = []
            if calibre is not None:
                cal_bucket, cal_ids = classify_against_calibre(
                    sub_name, calibre.books, calibre.index, calibre.toksets
                )
                if cal_ids:
                    cal_lines = _format_calibre_match_lines(sub_name, cal_ids, calibre)
                if cal_bucket == "OWNED?" and not include_owned_candidates:
                    skipped_calibre.append(
                        SkippedCandidate(
                            purchase_dir=pdir,
                            subproduct_name=sub_name,
                            edition=key_edition(sub_mname),
                            bucket=cal_bucket,
                            calibre_matches=cal_lines,
                        )
                    )
                    continue
                if cal_bucket == "NEAR" and skip_near:
                    skipped_calibre.append(
                        SkippedCandidate(
                            purchase_dir=pdir,
                            subproduct_name=sub_name,
                            edition=key_edition(sub_mname),
                            bucket=cal_bucket,
                            calibre_matches=cal_lines,
                        )
                    )
                    continue

            downloads = sub.get("downloads") or []
            if not isinstance(downloads, list):
                continue

            for dl in downloads:
                if not isinstance(dl, dict):
                    continue
                platform = str(dl.get("platform") or "").strip() or None
                structs = dl.get("download_struct") or []
                if not isinstance(structs, list):
                    continue

                for st in structs:
                    if not isinstance(st, dict):
                        continue
                    url = _extract_web_url(st)
                    if not url:
                        skipped_no_url += 1
                        continue
                    fmt_raw = str(st.get("name") or "").strip()
                    fmt_dir = normalize_format_dir(fmt_raw, url=url, platform=platform)

                    if inc_formats and not _matches_any_format(fmt_dir, fmt_raw, inc_formats):
                        skipped_by_format += 1
                        continue
                    if exc_formats and _matches_any_format(fmt_dir, fmt_raw, exc_formats):
                        skipped_by_format += 1
                        continue

                    filename = derive_filename(url, sub_name, fmt_dir)
                    raw_tasks.append(
                        DownloadTask(
                            gamekey=gk,
                            purchase_name=pname,
                            purchase_date=pdate,
                            purchase_dir=pdir,
                            subproduct_name=sub_name,
                            subproduct_machine_name=sub_mname,
                            platform=platform,
                            format_raw=fmt_raw or fmt_dir,
                            format_dir=fmt_dir,
                            filename=filename,
                            dest_path=dest_root / pdir / fmt_dir / filename,
                            url=url,
                            file_size=_parse_file_size(st),
                            md5=str(st["md5"]).strip().lower() if st.get("md5") else None,
                            sha1=str(st["sha1"]).strip().lower() if st.get("sha1") else None,
                            calibre_bucket=cal_bucket,
                            calibre_matches=cal_lines,
                        )
                    )

    # 3. Disambiguate colliding filenames within the same (purchase_dir, format_dir)
    by_slot: dict[tuple[str, str, str], list[DownloadTask]] = defaultdict(list)
    for task in raw_tasks:
        by_slot[(task.purchase_dir, task.format_dir, task.filename.lower())].append(task)

    for tasks_in_slot in by_slot.values():
        if len(tasks_in_slot) <= 1:
            continue
        used: set[str] = set()
        for idx, task in enumerate(tasks_in_slot, start=1):
            prefix = sanitize_segment(task.subproduct_name, max_len=60)
            candidate = f"{prefix}_{task.filename}"
            if candidate.lower() in used:
                stem, ext = os.path.splitext(candidate)
                candidate = f"{stem}_{idx}{ext}"
            used.add(candidate.lower())
            task.filename = candidate
            task.dest_path = dest_root / task.purchase_dir / task.format_dir / candidate

    raw_tasks.sort(key=lambda t: (t.purchase_dir.lower(), t.format_dir.lower(), t.filename.lower()))

    return DownloadPlan(
        tasks=raw_tasks,
        purchases_matched=len(matched_orders),
        skipped_calibre=skipped_calibre,
        skipped_no_url=skipped_no_url,
        skipped_by_format=skipped_by_format,
        skipped_non_ebook=skipped_non_ebook,
    )


# --- Parallel download engine -----------------------------------------------


class ProgressReporter:
    """Thread-safe line log + throttled TTY status line."""

    def __init__(self, total: int, total_bytes: int, quiet: bool = False) -> None:
        self.total = total
        self.total_bytes = total_bytes
        self.quiet = quiet
        self.is_tty = sys.stderr.isatty() and not quiet
        self._lock = threading.Lock()
        self.done = 0
        self.downloaded = 0
        self.skipped = 0
        self.failed = 0
        self.active = 0
        self.bytes_done = 0
        self._start = time.monotonic()
        self._last_render = 0.0
        self._status_len = 0

    def _clear_status_locked(self) -> None:
        if self.is_tty and self._status_len:
            sys.stderr.write("\r" + (" " * self._status_len) + "\r")
            self._status_len = 0

    def _render_status_locked(self, force: bool = False) -> None:
        if not self.is_tty:
            return
        now = time.monotonic()
        if not force and now - self._last_render < 0.1:
            return
        self._last_render = now
        elapsed = max(now - self._start, 0.001)
        rate = self.bytes_done / elapsed
        total_part = f" / {human_size(self.total_bytes)}" if self.total_bytes > 0 else ""
        msg = (
            f"[{self.done}/{self.total} | skip:{self.skipped} | fail:{self.failed} "
            f"| active:{self.active} | {human_size(self.bytes_done)}{total_part} "
            f"| {human_size(rate)}/s]"
        )
        pad = max(0, self._status_len - len(msg))
        sys.stderr.write("\r" + msg + (" " * pad))
        sys.stderr.flush()
        self._status_len = len(msg)

    def start_task(self) -> None:
        with self._lock:
            self.active += 1
            self._render_status_locked()

    def add_bytes(self, count: int) -> None:
        if count <= 0:
            return
        with self._lock:
            self.bytes_done += count
            self._render_status_locked()

    def finish_task(self, result: DownloadResult) -> None:
        rel = f"{result.task.purchase_dir}/{result.task.format_dir}/{result.task.filename}"
        with self._lock:
            self.active = max(0, self.active - 1)
            self.done += 1
            if result.status == "downloaded":
                self.downloaded += 1
                line = f"OK    {rel} ({human_size(result.bytes_written)})"
            elif result.status == "skipped":
                self.skipped += 1
                line = f"SKIP  {rel}"
            elif result.status == "cancelled":
                line = f"STOP  {rel}"
            else:
                self.failed += 1
                line = f"FAIL  {rel}: {result.error}"

            self._clear_status_locked()
            if not self.quiet or result.status == "failed":
                print(line, file=sys.stderr, flush=True)
            self._render_status_locked(force=True)

    def close(self) -> None:
        with self._lock:
            self._clear_status_locked()
            if self.is_tty:
                sys.stderr.flush()


def _verify_file(
    path: pathlib.Path,
    *,
    expected_size: int | None,
    expected_md5: str | None,
    expected_sha1: str | None,
    check_hashes: bool,
) -> tuple[bool, str | None]:
    try:
        actual_size = path.stat().st_size
    except OSError as exc:
        return False, str(exc)

    if expected_size is not None:
        if actual_size != expected_size:
            return False, f"size mismatch (got {actual_size}, expected {expected_size})"
    elif actual_size <= 0:
        return False, "file is empty"

    if check_hashes and (expected_md5 or expected_sha1):
        md5_h = hashlib.md5() if expected_md5 else None
        sha1_h = hashlib.sha1() if expected_sha1 else None
        try:
            with open(path, "rb") as f:
                while True:
                    chunk = f.read(CHUNK_SIZE)
                    if not chunk:
                        break
                    if md5_h:
                        md5_h.update(chunk)
                    if sha1_h:
                        sha1_h.update(chunk)
        except OSError as exc:
            return False, str(exc)
        if md5_h and md5_h.hexdigest() != expected_md5:
            return False, f"md5 mismatch (got {md5_h.hexdigest()}, expected {expected_md5})"
        if sha1_h and sha1_h.hexdigest() != expected_sha1:
            return False, f"sha1 mismatch (got {sha1_h.hexdigest()}, expected {expected_sha1})"
    return True, None


def _hash_existing_file(
    path: pathlib.Path,
    md5_h: Any,
    sha1_h: Any,
) -> int:
    total = 0
    with open(path, "rb") as f:
        while True:
            chunk = f.read(CHUNK_SIZE)
            if not chunk:
                break
            total += len(chunk)
            if md5_h:
                md5_h.update(chunk)
            if sha1_h:
                sha1_h.update(chunk)
    return total


class DownloadEngine:
    def __init__(
        self,
        *,
        jobs: int = 4,
        retries: int = 3,
        timeout: int = 60,
        verify: bool = False,
        quiet: bool = False,
        user_agent: str = UA,
        client: HumbleClient | None = None,
    ) -> None:
        self.jobs = max(1, jobs)
        self.retries = max(0, retries)
        self.timeout = max(5, timeout)
        self.verify = verify
        self.quiet = quiet
        self.user_agent = user_agent
        self.client = client
        self.stop_event = threading.Event()
        self._refresh_guard = threading.Lock()
        self._refresh_locks: dict[str, threading.Lock] = {}
        self._refreshed_orders: dict[str, dict[str, Any]] = {}

    def _get_refresh_lock(self, gamekey: str) -> threading.Lock:
        with self._refresh_guard:
            lock = self._refresh_locks.get(gamekey)
            if lock is None:
                lock = threading.Lock()
                self._refresh_locks[gamekey] = lock
            return lock

    def _refresh_task_url(self, task: DownloadTask) -> str | None:
        if not self.client or not self.client.cookie_header or not task.gamekey:
            return None
        lock = self._get_refresh_lock(task.gamekey)
        with lock:
            order = self._refreshed_orders.get(task.gamekey)
            if order is None:
                try:
                    order = self.client.fetch_single_order(task.gamekey)
                    self._refreshed_orders[task.gamekey] = order
                except HumbleError:
                    return None
        return self._find_url_in_order(order, task)

    @staticmethod
    def _find_url_in_order(order: dict[str, Any], task: DownloadTask) -> str | None:
        for sub in order.get("subproducts") or []:
            if not isinstance(sub, dict):
                continue
            mname = str(sub.get("machine_name") or "").strip() or None
            hname = str(sub.get("human_name") or "").strip()
            if task.subproduct_machine_name and mname != task.subproduct_machine_name:
                continue
            if not task.subproduct_machine_name and hname != task.subproduct_name:
                continue
            for dl in sub.get("downloads") or []:
                if not isinstance(dl, dict):
                    continue
                plat = str(dl.get("platform") or "").strip() or None
                if task.platform and plat and plat != task.platform:
                    continue
                for st in dl.get("download_struct") or []:
                    if not isinstance(st, dict):
                        continue
                    url = _extract_web_url(st)
                    if not url:
                        continue
                    fmt_raw = str(st.get("name") or "").strip()
                    fmt_dir = normalize_format_dir(fmt_raw, url=url, platform=plat)
                    if fmt_dir == task.format_dir and (
                        fmt_raw == task.format_raw or not task.format_raw
                    ):
                        return url
                    if derive_filename(url, hname or task.subproduct_name, fmt_dir) == task.filename:
                        return url
        return None

    def _download_one(self, task: DownloadTask, reporter: ProgressReporter) -> DownloadResult:
        if self.stop_event.is_set():
            return DownloadResult(task=task, status="cancelled")

        reporter.start_task()
        try:
            dest = task.dest_path
            if dest.is_file():
                ok, _ = _verify_file(
                    dest,
                    expected_size=task.file_size,
                    expected_md5=task.md5,
                    expected_sha1=task.sha1,
                    check_hashes=self.verify,
                )
                if ok:
                    return DownloadResult(task=task, status="skipped")

            dest.parent.mkdir(parents=True, exist_ok=True)
            part = dest.with_name(dest.name + ".part")
            url = task.url
            refreshed = False

            last_err: str | None = None
            attempt = 0
            while attempt <= self.retries:
                if self.stop_event.is_set():
                    return DownloadResult(task=task, status="cancelled")

                try:
                    bytes_written = self._attempt_transfer(url, task, part, dest, reporter)
                    return DownloadResult(
                        task=task,
                        status="downloaded",
                        bytes_written=bytes_written,
                    )
                except DownloadCancelled:
                    return DownloadResult(task=task, status="cancelled")
                except urllib.error.HTTPError as exc:
                    code = exc.code
                    retry_after = exc.headers.get("Retry-After") if exc.headers else None
                    exc.close()
                    if code in REFRESH_HTTP_CODES and not refreshed:
                        fresh = self._refresh_task_url(task)
                        if fresh:
                            url = fresh
                            refreshed = True
                            continue
                    if code in RETRYABLE_HTTP_CODES and attempt < self.retries:
                        delay = _backoff_delay(attempt, retry_after)
                        last_err = f"HTTP {code}"
                        self.stop_event.wait(delay)
                        attempt += 1
                        continue
                    return DownloadResult(task=task, status="failed", error=f"HTTP {code}")
                except (
                    IntegrityError,
                    urllib.error.URLError,
                    TimeoutError,
                    OSError,
                ) as exc:
                    last_err = str(exc)
                    if attempt < self.retries:
                        self.stop_event.wait(_backoff_delay(attempt))
                        attempt += 1
                        continue
                    return DownloadResult(task=task, status="failed", error=last_err)

            return DownloadResult(task=task, status="failed", error=last_err or "download failed")
        finally:
            pass

    def _attempt_transfer(
        self,
        url: str,
        task: DownloadTask,
        part: pathlib.Path,
        dest: pathlib.Path,
        reporter: ProgressReporter,
    ) -> int:
        resume_offset = 0
        if part.is_file():
            part_size = part.stat().st_size
            if task.file_size is not None and part_size == task.file_size:
                ok, _ = _verify_file(
                    part,
                    expected_size=task.file_size,
                    expected_md5=task.md5,
                    expected_sha1=task.sha1,
                    check_hashes=True,
                )
                if ok:
                    os.replace(part, dest)
                    return part_size
                part.unlink(missing_ok=True)
            elif task.file_size is not None and part_size > task.file_size:
                part.unlink(missing_ok=True)
            elif part_size > 0:
                resume_offset = part_size

        headers = {"User-Agent": self.user_agent}
        if resume_offset > 0:
            headers["Range"] = f"bytes={resume_offset}-"

        req = urllib.request.Request(url, headers=headers)
        with urllib.request.urlopen(req, timeout=self.timeout) as resp:
            status = getattr(resp, "status", resp.getcode())
            md5_h = hashlib.md5() if task.md5 else None
            sha1_h = hashlib.sha1() if task.sha1 else None

            if status == 206 and resume_offset > 0:
                existing_bytes = _hash_existing_file(part, md5_h, sha1_h)
                mode = "ab"
                total_written = existing_bytes
            else:
                mode = "wb"
                total_written = 0

            with open(part, mode) as out_f:
                while True:
                    if self.stop_event.is_set():
                        raise DownloadCancelled()
                    chunk = resp.read(CHUNK_SIZE)
                    if not chunk:
                        break
                    out_f.write(chunk)
                    if md5_h:
                        md5_h.update(chunk)
                    if sha1_h:
                        sha1_h.update(chunk)
                    chunk_len = len(chunk)
                    total_written += chunk_len
                    reporter.add_bytes(chunk_len)

        # Verify size and digests before atomic promotion
        if task.file_size is not None and total_written != task.file_size:
            part.unlink(missing_ok=True)
            raise IntegrityError(
                f"size mismatch (got {total_written}, expected {task.file_size})"
            )
        if md5_h and md5_h.hexdigest() != task.md5:
            part.unlink(missing_ok=True)
            raise IntegrityError(
                f"md5 mismatch (got {md5_h.hexdigest()}, expected {task.md5})"
            )
        if sha1_h and sha1_h.hexdigest() != task.sha1:
            part.unlink(missing_ok=True)
            raise IntegrityError(
                f"sha1 mismatch (got {sha1_h.hexdigest()}, expected {task.sha1})"
            )

        os.replace(part, dest)
        return total_written

    def run(self, plan: DownloadPlan) -> list[DownloadResult]:
        reporter = ProgressReporter(
            total=len(plan.tasks),
            total_bytes=plan.total_bytes,
            quiet=self.quiet,
        )
        results: list[DownloadResult] = []
        prev_handler = signal.getsignal(signal.SIGINT)
        in_main_thread = threading.current_thread() is threading.main_thread()

        def _handle_sigint(signum: int, frame: Any) -> None:
            if not self.stop_event.is_set():
                self.stop_event.set()
                print("\nStopping after active chunks (Ctrl+C again to abort)...", file=sys.stderr, flush=True)
            else:
                raise KeyboardInterrupt()

        if in_main_thread:
            signal.signal(signal.SIGINT, _handle_sigint)
        try:
            with concurrent.futures.ThreadPoolExecutor(max_workers=self.jobs) as pool:
                future_map = {
                    pool.submit(self._download_one, task, reporter): task
                    for task in plan.tasks
                }
                for fut in concurrent.futures.as_completed(future_map):
                    res = fut.result()
                    results.append(res)
                    reporter.finish_task(res)
        finally:
            reporter.close()
            if in_main_thread:
                signal.signal(signal.SIGINT, prev_handler)
        return results


def _backoff_delay(attempt: int, retry_after: str | None = None) -> float:
    if retry_after:
        try:
            val = float(retry_after.strip())
            if 0 < val <= 60:
                return val
        except ValueError:
            pass
    return min(30.0, float(2 ** attempt)) + random.uniform(0.0, 0.5)


# --- Output formatting ------------------------------------------------------


def print_list(plan: DownloadPlan) -> None:
    by_purchase: dict[str, list[DownloadTask]] = defaultdict(list)
    for t in plan.tasks:
        by_purchase[t.purchase_dir].append(t)

    if not by_purchase:
        print("No matching downloads found.")
        return

    for pdir in sorted(by_purchase.keys(), key=str.lower):
        tasks = by_purchase[pdir]
        gk = tasks[0].gamekey
        formats = sorted({t.format_dir for t in tasks})
        known_bytes = sum(t.file_size for t in tasks if t.file_size is not None)
        unknown = sum(1 for t in tasks if t.file_size is None)
        size_str = human_size(known_bytes)
        if unknown:
            size_str += f" (+{unknown} unknown size)"
        print(
            f"{pdir}  [{gk}]  files={len(tasks)}  size={size_str}  "
            f"formats={','.join(formats)}"
        )

    print()
    _print_plan_totals(plan)


def print_dry_run(plan: DownloadPlan) -> None:
    by_purchase: dict[str, dict[str, list[DownloadTask]]] = defaultdict(lambda: defaultdict(list))
    for t in plan.tasks:
        by_purchase[t.purchase_dir][t.format_dir].append(t)

    if not by_purchase and not plan.skipped_calibre:
        print("No matching downloads found.")
        return

    for pdir in sorted(by_purchase.keys(), key=str.lower):
        print(f"{pdir}/")
        fmt_map = by_purchase[pdir]
        for fmt in sorted(fmt_map.keys(), key=str.lower):
            print(f"  {fmt}/")
            for t in fmt_map[fmt]:
                size_str = human_size(t.file_size)
                tag = f"  [{t.calibre_bucket}]" if t.calibre_bucket in ("OWNED?", "NEAR") else ""
                print(f"    {t.filename}  ({size_str}){tag}")
        print()

    if plan.skipped_calibre:
        print(f"SKIPPED BY CALIBRE ({len(plan.skipped_calibre)}):")
        for sc in plan.skipped_calibre:
            ed = f" [{sc.edition}]" if sc.edition else ""
            print(f"  - {sc.purchase_dir}: {sc.subproduct_name}{ed}  ({sc.bucket})")
            for line in sc.calibre_matches:
                print(f"      {line}")
        print()

    _print_plan_totals(plan)


def _print_plan_totals(plan: DownloadPlan) -> None:
    size_str = human_size(plan.total_bytes)
    if plan.unknown_size_count:
        size_str += f" (+{plan.unknown_size_count} unknown size)"
    extras: list[str] = []
    if plan.skipped_by_format:
        extras.append(f"{plan.skipped_by_format} filtered by format")
    if plan.skipped_non_ebook:
        extras.append(f"{plan.skipped_non_ebook} non-ebook items skipped")
    if plan.skipped_calibre:
        extras.append(f"{len(plan.skipped_calibre)} skipped by Calibre")
    if plan.skipped_no_url:
        extras.append(f"{plan.skipped_no_url} without direct web URL")
    suffix = f"  ({'; '.join(extras)})" if extras else ""
    print(
        f"Total: {len(plan.tasks)} files across {plan.purchases_matched} purchases, "
        f"{size_str}{suffix}"
    )


# --- CLI --------------------------------------------------------------------


def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        description=__doc__,
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    ap.add_argument(
        "dest",
        nargs="?",
        default="./humble-downloads",
        help="Destination root directory (default: ./humble-downloads)",
    )

    auth = ap.add_argument_group("authentication")
    auth.add_argument("--cookies", metavar="PATH", help="Netscape cookies.txt file")
    auth.add_argument(
        "--cookie-file",
        metavar="PATH",
        help="File containing a raw Cookie header or _simpleauth_sess token",
    )
    auth.add_argument(
        "--browser",
        choices=BROWSER_CHOICES,
        default="auto",
        help="Browser to read Humble cookies from automatically (default: auto)",
    )
    auth.add_argument(
        "--browser-profile",
        metavar="PATH",
        help="Explicit browser profile directory or cookies SQLite file",
    )
    auth.add_argument("--user-agent", default=UA, help="Custom User-Agent header")
    auth.add_argument(
        "--orders-json",
        metavar="PATH",
        help="Read orders from a saved /api/v1/orders JSON file instead of querying the API",
    )

    filt = ap.add_argument_group("selection and filtering")
    filt.add_argument(
        "--list",
        action="store_true",
        help="List matching purchases and exit without downloading",
    )
    filt.add_argument(
        "--dry-run",
        action="store_true",
        help="Print the grouped download plan and exit without downloading",
    )
    filt.add_argument(
        "--purchase",
        action="append",
        metavar="PATTERN",
        help="Match purchase name or gamekey (case-insensitive regex/substring; repeatable)",
    )
    filt.add_argument(
        "--gamekey",
        action="append",
        metavar="KEY",
        help="Only include specific order gamekey(s) (repeatable)",
    )
    filt.add_argument(
        "--since",
        metavar="YYYY-MM-DD",
        help="Only include purchases on or after this date",
    )
    filt.add_argument(
        "--formats",
        action="append",
        metavar="LIST",
        help="Allow only these formats (comma-separated or repeatable; supports globs like pdf*)",
    )
    filt.add_argument(
        "--exclude-formats",
        action="append",
        metavar="LIST",
        help="Exclude these formats (comma-separated or repeatable; supports globs)",
    )
    filt.add_argument(
        "--ebooks-only",
        action="store_true",
        help="Only include ebook subproducts (still keeps all their formats unless --formats is set)",
    )

    cal = ap.add_argument_group("Calibre integration")
    cal.add_argument(
        "--missing-from",
        metavar="PATH",
        help="Skip titles matching this Calibre library dir, metadata.db, or catalog JSON",
    )
    cal.add_argument(
        "--skip-near",
        action="store_true",
        help="With --missing-from, also skip NEAR token-overlap matches",
    )
    cal.add_argument(
        "--include-owned-candidates",
        action="store_true",
        help="With --missing-from, still download OWNED? candidates (annotated in output)",
    )

    dl = ap.add_argument_group("download behavior")
    dl.add_argument(
        "-j",
        "--jobs",
        type=int,
        default=4,
        help="Number of parallel downloads (default: 4)",
    )
    dl.add_argument(
        "--retries",
        type=int,
        default=3,
        help="Retries per file for transient errors or checksum mismatch (default: 3)",
    )
    dl.add_argument(
        "--timeout",
        type=int,
        default=60,
        help="Socket timeout per request in seconds (default: 60)",
    )
    dl.add_argument(
        "--verify",
        action="store_true",
        help="Verify MD5/SHA1 checksums of already-downloaded files instead of trusting file size",
    )
    dl.add_argument("-q", "--quiet", action="store_true", help="Suppress progress output")
    return ap


def main(argv: Sequence[str] | None = None) -> int:
    ap = build_parser()
    args = ap.parse_args(argv)

    if args.jobs < 1:
        ap.error("--jobs must be >= 1")
    if args.retries < 0:
        ap.error("--retries must be >= 0")

    try:
        cookie_header, auth_source = resolve_auth(args)
        if not args.quiet:
            print(f"Auth: {auth_source}", file=sys.stderr)

        client = HumbleClient(
            cookie_header=cookie_header,
            user_agent=args.user_agent,
            timeout=min(args.timeout, 60),
        )

        if args.orders_json:
            orders = load_orders_json(args.orders_json)
        else:
            orders = client.fetch_all_orders(
                filter_gamekeys=args.gamekey,
                on_progress=(lambda msg: print(msg, file=sys.stderr)) if not args.quiet else None,
            )

        calibre: CalibreCatalog | None = None
        if args.missing_from:
            calibre = load_calibre_library(args.missing_from)
            if not args.quiet:
                print(
                    f"Calibre: {calibre.path} ({len(calibre.books)} books)",
                    file=sys.stderr,
                )

        plan = plan_downloads(
            orders,
            args.dest,
            purchase_patterns=args.purchase,
            gamekeys=args.gamekey,
            since=args.since,
            formats=args.formats,
            exclude_formats=args.exclude_formats,
            ebooks_only=args.ebooks_only,
            calibre=calibre,
            skip_near=args.skip_near,
            include_owned_candidates=args.include_owned_candidates,
        )

        if args.list:
            print_list(plan)
            return 0
        if args.dry_run:
            print_dry_run(plan)
            return 0

        if not plan.tasks:
            print("Nothing to download.")
            if plan.skipped_calibre:
                print(f"({len(plan.skipped_calibre)} skipped by Calibre)")
            return 0

        if not args.quiet:
            _print_plan_totals(plan)

        engine = DownloadEngine(
            jobs=args.jobs,
            retries=args.retries,
            timeout=args.timeout,
            verify=args.verify,
            quiet=args.quiet,
            user_agent=args.user_agent,
            client=client,
        )
        results = engine.run(plan)

        downloaded = sum(1 for r in results if r.status == "downloaded")
        skipped = sum(1 for r in results if r.status == "skipped")
        failed = [r for r in results if r.status == "failed"]
        cancelled = sum(1 for r in results if r.status == "cancelled")

        print(
            f"Summary: {downloaded} downloaded, {skipped} skipped, "
            f"{len(failed)} failed"
            + (f", {cancelled} cancelled" if cancelled else "")
        )
        if failed:
            print("Failed downloads:", file=sys.stderr)
            for r in failed:
                print(
                    f"  - {r.task.purchase_dir}/{r.task.format_dir}/{r.task.filename}: {r.error}",
                    file=sys.stderr,
                )
            return 1
        if cancelled:
            return 130
        return 0
    except KeyboardInterrupt:
        print("\nInterrupted.", file=sys.stderr)
        return 130
    except HumbleError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
