#!/usr/bin/env python3
"""Unit and integration tests for scripts/humble-download.py."""

from __future__ import annotations

import contextlib
import hashlib
import http.server
import importlib.util
import io
import json
import os
import pathlib
import sqlite3
import tempfile
import threading
import time
import unittest
import urllib.parse
from unittest import mock

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent


def _load_module(name: str, path: pathlib.Path):
    spec = importlib.util.spec_from_file_location(name, path)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    import sys
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


hd = _load_module("humble_download", REPO_ROOT / "scripts" / "humble-download.py")
bc = _load_module(
    "bundlecheck",
    REPO_ROOT / "skills" / "humble-check" / "scripts" / "bundlecheck.py",
)


def _make_order(
    gamekey: str,
    name: str,
    created: str,
    subproducts: list[dict],
) -> dict:
    return {
        "gamekey": gamekey,
        "created": created,
        "product": {"human_name": name},
        "subproducts": subproducts,
    }


def _make_sub(
    title: str,
    machine_name: str,
    downloads: list[dict],
) -> dict:
    return {
        "human_name": title,
        "machine_name": machine_name,
        "downloads": downloads,
    }


def _make_dl(platform: str, structs: list[dict]) -> dict:
    return {"platform": platform, "download_struct": structs}


def _make_struct(
    fmt: str,
    url: str,
    *,
    file_size: int | None = None,
    md5: str | None = None,
    sha1: str | None = None,
) -> dict:
    out: dict = {"name": fmt, "url": {"web": url}}
    if file_size is not None:
        out["file_size"] = file_size
    if md5 is not None:
        out["md5"] = md5
    if sha1 is not None:
        out["sha1"] = sha1
    return out


class SanitizationAndGroupingTests(unittest.TestCase):
    def test_purchase_dir_name_date_prefix_and_fallback(self):
        self.assertEqual(
            hd.purchase_dir_name(
                "Humble Book Bundle: O'Reilly Python",
                "2024-06-10T12:34:56.000",
                "abc12345def",
            ),
            "2024-06-10_Humble_Book_Bundle_OReilly_Python",
        )
        self.assertEqual(
            hd.purchase_dir_name("No Date Bundle", None, "gk1"),
            "No_Date_Bundle",
        )
        self.assertEqual(
            hd.purchase_dir_name("", "2025-01-02T00:00:00", "deadbeef"),
            "2025-01-02_deadbeef",
        )

    def test_purchase_dir_collision_disambiguated_by_gamekey(self):
        orders = [
            _make_order(
                "aaaa1111bbbb",
                "Python Bundle",
                "2024-06-10T01:00:00",
                [
                    _make_sub(
                        "Book One",
                        "bookone",
                        [_make_dl("ebook", [_make_struct("EPUB", "https://dl.example/b1.epub")])],
                    )
                ],
            ),
            _make_order(
                "cccc2222dddd",
                "Python Bundle",
                "2024-06-10T02:00:00",
                [
                    _make_sub(
                        "Book Two",
                        "booktwo",
                        [_make_dl("ebook", [_make_struct("EPUB", "https://dl.example/b2.epub")])],
                    )
                ],
            ),
        ]
        plan = hd.plan_downloads(orders, "/tmp/out")
        dirs = sorted({t.purchase_dir for t in plan.tasks})
        self.assertEqual(
            dirs,
            ["2024-06-10_Python_Bundle_aaaa1111", "2024-06-10_Python_Bundle_cccc2222"],
        )

    def test_format_dir_normalization(self):
        self.assertEqual(hd.normalize_format_dir("EPUB", "https://dl.example/a.epub"), "epub")
        self.assertEqual(hd.normalize_format_dir("PDF (HD)", "https://dl.example/a.pdf"), "pdf-hd")
        self.assertEqual(
            hd.normalize_format_dir("Download", "https://dl.example/guide.pdf?token=1"),
            "pdf",
        )
        self.assertEqual(
            hd.normalize_format_dir("", "https://dl.example/code.tar.gz?t=x"),
            "tar-gz",
        )

    def test_filename_derivation_and_traversal_guard(self):
        self.assertEqual(
            hd.derive_filename("https://dl.example/books/fluent_python.pdf?t=1", "Fluent Python", "pdf"),
            "fluent_python.pdf",
        )
        self.assertEqual(
            hd.derive_filename(
                "https://dl.example/books/x",
                "My Book",
                "pdf",
                content_disposition='attachment; filename="../../evil/book.pdf"',
            ),
            "book.pdf",
        )
        self.assertEqual(
            hd.derive_filename("https://dl.example/", "My Book: 2nd Ed", "epub"),
            "My_Book_2nd_Ed.epub",
        )

    def test_filename_collision_within_same_purchase_and_format(self):
        orders = [
            _make_order(
                "gk1",
                "Bundle",
                "2024-05-01T00:00:00",
                [
                    _make_sub(
                        "Alpha Guide",
                        "alpha",
                        [_make_dl("ebook", [_make_struct("PDF", "https://dl.example/a/guide.pdf")])],
                    ),
                    _make_sub(
                        "Beta Guide",
                        "beta",
                        [_make_dl("ebook", [_make_struct("PDF", "https://dl.example/b/guide.pdf")])],
                    ),
                ],
            )
        ]
        plan = hd.plan_downloads(orders, "/tmp/out")
        names = sorted(t.filename for t in plan.tasks)
        self.assertEqual(names, ["Alpha_Guide_guide.pdf", "Beta_Guide_guide.pdf"])


class PlanningAndFilterTests(unittest.TestCase):
    def setUp(self):
        self.orders = [
            _make_order(
                "gk-oreilly",
                "O'Reilly Python Bundle",
                "2024-06-10T10:00:00",
                [
                    _make_sub(
                        "Fluent Python",
                        "fluentpython2ndedition_oreilly_bookbundle",
                        [
                            _make_dl(
                                "ebook",
                                [
                                    _make_struct("EPUB", "https://dl.example/fp.epub", file_size=100),
                                    _make_struct("PDF", "https://dl.example/fp.pdf", file_size=200),
                                    _make_struct("PDF (HD)", "https://dl.example/fp_hd.pdf", file_size=300),
                                    _make_struct("Supplement", "https://dl.example/fp_code.zip", file_size=400),
                                ],
                            )
                        ],
                    ),
                    _make_sub(
                        "Python Audiobook",
                        "pyaudio_oreilly",
                        [_make_dl("audio", [_make_struct("MP3", "https://dl.example/py.mp3", file_size=500)])],
                    ),
                ],
            ),
            _make_order(
                "gk-older",
                "Packt Linux Bundle",
                "2023-01-15T10:00:00",
                [
                    _make_sub(
                        "Linux Kernel Internals",
                        "linuxkernel_packt",
                        [_make_dl("ebook", [_make_struct("PDF", "https://dl.example/lk.pdf", file_size=150)])],
                    )
                ],
            ),
        ]

    def test_defaults_include_all_formats_and_types(self):
        plan = hd.plan_downloads(self.orders, "/tmp/out")
        self.assertEqual(plan.purchases_matched, 2)
        self.assertEqual(len(plan.tasks), 6)
        self.assertEqual(plan.total_bytes, 1650)
        fmts = {t.format_dir for t in plan.tasks}
        self.assertEqual(fmts, {"epub", "pdf", "pdf-hd", "supplement", "mp3"})

    def test_format_glob_and_exclude_filters(self):
        plan_pdf = hd.plan_downloads(self.orders, "/tmp/out", formats=["pdf*"])
        self.assertEqual({t.format_dir for t in plan_pdf.tasks}, {"pdf", "pdf-hd"})
        self.assertEqual(len(plan_pdf.tasks), 3)

        plan_exc = hd.plan_downloads(self.orders, "/tmp/out", exclude_formats=["mp3,supplement"])
        self.assertEqual({t.format_dir for t in plan_exc.tasks}, {"epub", "pdf", "pdf-hd"})

    def test_ebooks_only_and_purchase_since_gamekey_filters(self):
        plan_eb = hd.plan_downloads(self.orders, "/tmp/out", ebooks_only=True)
        self.assertEqual(plan_eb.skipped_non_ebook, 1)
        self.assertNotIn("mp3", {t.format_dir for t in plan_eb.tasks})

        plan_since = hd.plan_downloads(self.orders, "/tmp/out", since="2024-01-01")
        self.assertEqual(plan_since.purchases_matched, 1)
        self.assertEqual(plan_since.tasks[0].gamekey, "gk-oreilly")

        plan_pat = hd.plan_downloads(self.orders, "/tmp/out", purchase_patterns=["packt"])
        self.assertEqual(plan_pat.purchases_matched, 1)
        self.assertEqual(plan_pat.tasks[0].gamekey, "gk-older")

        plan_gk = hd.plan_downloads(self.orders, "/tmp/out", gamekeys=["gk-older"])
        self.assertEqual(plan_gk.purchases_matched, 1)
        self.assertEqual(plan_gk.tasks[0].gamekey, "gk-older")


class CalibreIntegrationTests(unittest.TestCase):
    def test_normalization_parity_with_bundlecheck(self):
        titles = [
            "Fluent Python, 2nd Edition",
            "The Cafés of Paris (Revised 3rd Ed.)",
            "Bare Metal C: Embedded Programming for the Real World",
            "Clean Code — A Handbook of Agile Software Craftsmanship",
            "Clean Code - Updated Edition",
        ]
        for t in titles:
            self.assertEqual(hd.norm(t), bc.norm(t), f"norm mismatch for {t!r}")
            self.assertEqual(hd.base(t), bc.base(t), f"base mismatch for {t!r}")

        keys = [
            "fluentpython2ndedition_oreilly_bookbundle",
            "my_book_3e_bundle_bookbundle",
            "foo11thedition_bundle_bookbundle",
            "fluentpython_oreilly_bookbundle",
        ]
        for k in keys:
            self.assertEqual(hd.key_edition(k), bc.key_edition(k), f"key_edition mismatch for {k!r}")

    def _create_calibre_db(self, directory: str) -> str:
        db_path = os.path.join(directory, "metadata.db")
        conn = sqlite3.connect(db_path)
        conn.executescript(
            """
            CREATE TABLE books (id INTEGER PRIMARY KEY, title TEXT, pubdate TEXT);
            CREATE TABLE authors (id INTEGER PRIMARY KEY, name TEXT);
            CREATE TABLE books_authors_link (id INTEGER PRIMARY KEY, book INTEGER, author INTEGER);
            INSERT INTO books VALUES (1, 'Fluent Python', '2015-08-20T00:00:00+00:00');
            INSERT INTO books VALUES (2, 'Bare Metal C: Embedded Programming for the Real World', '2022-05-01');
            INSERT INTO authors VALUES (1, 'Luciano Ramalho');
            INSERT INTO authors VALUES (2, 'Stephen Oualline');
            INSERT INTO books_authors_link VALUES (1, 1, 1);
            INSERT INTO books_authors_link VALUES (2, 2, 2);
            """
        )
        conn.commit()
        conn.close()
        return db_path

    def test_missing_from_sqlite_and_json_catalog(self):
        orders = [
            _make_order(
                "gk1",
                "Test Bundle",
                "2024-06-10T00:00:00",
                [
                    _make_sub(
                        "Fluent Python",
                        "fluentpython2ndedition_oreilly_bookbundle",
                        [_make_dl("ebook", [_make_struct("EPUB", "https://dl.example/fp.epub")])],
                    ),
                    _make_sub(
                        "Bare-Metal Embedded C Programming",
                        "baremetalembeddedc_packt",
                        [_make_dl("ebook", [_make_struct("PDF", "https://dl.example/bmc.pdf")])],
                    ),
                    _make_sub(
                        "Rust in Action",
                        "rustinaction_manning",
                        [_make_dl("ebook", [_make_struct("PDF", "https://dl.example/ria.pdf")])],
                    ),
                ],
            )
        ]

        with tempfile.TemporaryDirectory() as tmpdir:
            self._create_calibre_db(tmpdir)
            cal_db = hd.load_calibre_library(tmpdir)

            # Default: skip OWNED?, keep NEAR and NOT IN LIBRARY
            plan = hd.plan_downloads(orders, "/tmp/out", calibre=cal_db)
            self.assertEqual(
                [t.subproduct_name for t in plan.tasks],
                ["Bare-Metal Embedded C Programming", "Rust in Action"],
            )
            self.assertEqual(len(plan.skipped_calibre), 1)
            self.assertEqual(plan.skipped_calibre[0].subproduct_name, "Fluent Python")
            self.assertEqual(plan.skipped_calibre[0].edition, "2nd edition")
            self.assertEqual(plan.skipped_calibre[0].bucket, "OWNED?")

            # --skip-near also skips NEAR
            plan_sn = hd.plan_downloads(orders, "/tmp/out", calibre=cal_db, skip_near=True)
            self.assertEqual([t.subproduct_name for t in plan_sn.tasks], ["Rust in Action"])
            self.assertEqual(len(plan_sn.skipped_calibre), 2)

            # --include-owned-candidates keeps all three and annotates buckets
            plan_inc = hd.plan_downloads(
                orders, "/tmp/out", calibre=cal_db, include_owned_candidates=True
            )
            self.assertEqual(len(plan_inc.tasks), 3)
            buckets = {t.subproduct_name: t.calibre_bucket for t in plan_inc.tasks}
            self.assertEqual(buckets["Fluent Python"], "OWNED?")
            self.assertEqual(buckets["Bare-Metal Embedded C Programming"], "NEAR")
            self.assertEqual(buckets["Rust in Action"], "NOT IN LIBRARY")

            # Also verify exported catalog JSON format
            json_path = os.path.join(tmpdir, "calibre-catalog.json")
            with open(json_path, "w", encoding="utf-8") as f:
                json.dump(
                    {
                        "schema_version": 1,
                        "books": [
                            {
                                "id": 1,
                                "title": "Fluent Python",
                                "authors": ["Luciano Ramalho"],
                                "pubdate": "2015-08-20",
                            }
                        ],
                    },
                    f,
                )
            cal_json = hd.load_calibre_library(json_path)
            plan_json = hd.plan_downloads(orders, "/tmp/out", calibre=cal_json)
            self.assertEqual(len(plan_json.skipped_calibre), 1)
            self.assertEqual(len(plan_json.tasks), 2)


class CookieReaderTests(unittest.TestCase):
    def test_normalize_cookie_header(self):
        self.assertEqual(hd.normalize_cookie_header("abc123"), "_simpleauth_sess=abc123")
        self.assertEqual(
            hd.normalize_cookie_header("Cookie: _simpleauth_sess=abc; x=1"),
            "_simpleauth_sess=abc; x=1",
        )
        self.assertEqual(hd.normalize_cookie_header("   "), "")

    def test_netscape_cookies_file(self):
        future = int(time.time()) + 3600
        past = int(time.time()) - 3600
        content = (
            "# Netscape HTTP Cookie File\n"
            f".humblebundle.com\tTRUE\t/\tTRUE\t{future}\t_simpleauth_sess\tsecretval\n"
            f".humblebundle.com\tTRUE\t/\tTRUE\t{past}\told_cookie\texpired\n"
            f".example.com\tTRUE\t/\tTRUE\t{future}\tother\tignored\n"
        )
        with tempfile.TemporaryDirectory() as tmpdir:
            path = os.path.join(tmpdir, "cookies.txt")
            pathlib.Path(path).write_text(content, encoding="utf-8")
            header, source = hd.read_netscape_cookies(path)
            self.assertEqual(header, "_simpleauth_sess=secretval")
            self.assertIn("Netscape cookies", source)

    def test_firefox_sqlite_wal_and_expiry(self):
        future = int(time.time()) + 3600
        past = int(time.time()) - 3600
        with tempfile.TemporaryDirectory() as tmpdir:
            profile_dir = os.path.join(tmpdir, "abc.default-release")
            os.makedirs(profile_dir)
            db_path = os.path.join(profile_dir, "cookies.sqlite")
            conn = sqlite3.connect(db_path)
            conn.execute("PRAGMA journal_mode=WAL;")
            conn.execute(
                "CREATE TABLE moz_cookies (host TEXT, name TEXT, value TEXT, expiry INTEGER)"
            )
            conn.execute(
                "INSERT INTO moz_cookies VALUES (?, ?, ?, ?)",
                (".humblebundle.com", "_simpleauth_sess", "ff_tok", future),
            )
            conn.execute(
                "INSERT INTO moz_cookies VALUES (?, ?, ?, ?)",
                (".humblebundle.com", "expired_tok", "nope", past),
            )
            conn.execute(
                "INSERT INTO moz_cookies VALUES (?, ?, ?, ?)",
                (".other.org", "_simpleauth_sess", "wrong_host", future),
            )
            conn.commit()
            # Keep connection open so WAL file stays active while reader copies db + wal + shm
            try:
                res = hd.read_firefox_cookies(profile_dir)
            finally:
                conn.close()
            self.assertIsNotNone(res)
            header, source = res
            self.assertEqual(header, "_simpleauth_sess=ff_tok")
            self.assertIn("Firefox profile", source)

    def test_chromium_plaintext_v10_and_chrome130_prefix(self):
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

        def encrypt_v10(plaintext: bytes) -> bytes:
            key = hashlib.pbkdf2_hmac("sha1", b"peanuts", b"saltysalt", 1, 16)
            pad_len = 16 - (len(plaintext) % 16)
            padded = plaintext + bytes([pad_len]) * pad_len
            enc = Cipher(algorithms.AES(key), modes.CBC(b" " * 16)).encryptor()
            return b"v10" + enc.update(padded) + enc.finalize()

        host = ".humblebundle.com"
        future_win = int((time.time() + 3600 + hd.WINDOWS_EPOCH_OFFSET) * 1_000_000)
        past_win = int((time.time() - 3600 + hd.WINDOWS_EPOCH_OFFSET) * 1_000_000)
        host_digest = hashlib.sha256(host.encode("utf-8")).digest()

        with tempfile.TemporaryDirectory() as tmpdir:
            profile_dir = os.path.join(tmpdir, "Default")
            os.makedirs(profile_dir)
            db_path = os.path.join(profile_dir, "Cookies")
            conn = sqlite3.connect(db_path)
            conn.execute("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)")
            conn.execute("INSERT INTO meta VALUES ('version', '24')")
            conn.execute(
                "CREATE TABLE cookies ("
                "host_key TEXT, name TEXT, value TEXT, encrypted_value BLOB, expires_utc INTEGER)"
            )
            conn.execute(
                "INSERT INTO cookies VALUES (?, ?, ?, ?, ?)",
                (host, "plain_cookie", "plain_val", b"", future_win),
            )
            conn.execute(
                "INSERT INTO cookies VALUES (?, ?, ?, ?, ?)",
                (host, "v10_old", "", encrypt_v10(b"tok_old"), future_win),
            )
            conn.execute(
                "INSERT INTO cookies VALUES (?, ?, ?, ?, ?)",
                (host, "_simpleauth_sess", "", encrypt_v10(host_digest + b"tok_c130"), future_win),
            )
            conn.execute(
                "INSERT INTO cookies VALUES (?, ?, ?, ?, ?)",
                (host, "expired", "no", b"", past_win),
            )
            conn.commit()
            conn.close()

            res = hd.read_chromium_cookies("chrome", profile_dir)
            self.assertIsNotNone(res)
            header, _ = res
            parsed = dict(part.split("=", 1) for part in header.split("; "))
            self.assertEqual(
                parsed,
                {
                    "plain_cookie": "plain_val",
                    "v10_old": "tok_old",
                    "_simpleauth_sess": "tok_c130",
                },
            )


class EndToEndDownloadTests(unittest.TestCase):
    def setUp(self):
        self.payloads = {
            "fp.epub": b"EPUB-CONTENT-" * 200,
            "fp.pdf": b"PDF-CONTENT-" * 300,
            "bad.pdf": b"ACTUAL-DATA-" * 100,
            "flaky.pdf": b"FLAKY-OK-" * 150,
            "expire.pdf": b"FRESH-OK-" * 120,
            "resume.pdf": b"0123456789ABCDEF" * 500,
        }
        self.state = {
            "flaky_hits": 0,
            "refresh_hits": 0,
            "range_seen": False,
        }
        self.lock = threading.Lock()
        self.server_ref: list[http.server.ThreadingHTTPServer] = []

        test_self = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format, *args):  # noqa: A002
                pass

            def _base(self) -> str:
                srv = test_self.server_ref[0]
                return f"http://127.0.0.1:{srv.server_port}"

            def _build_order(self, expired: bool = False) -> dict:
                base = self._base()
                expire_token = "old" if expired else "fresh"
                return _make_order(
                    "gk1",
                    "Test Bundle",
                    "2024-06-10T12:00:00",
                    [
                        _make_sub(
                            "Fluent Python",
                            "fluentpython_bundle",
                            [
                                _make_dl(
                                    "ebook",
                                    [
                                        _make_struct(
                                            "EPUB",
                                            f"{base}/files/fp.epub",
                                            file_size=len(test_self.payloads["fp.epub"]),
                                            md5=hashlib.md5(test_self.payloads["fp.epub"]).hexdigest(),
                                        ),
                                        _make_struct(
                                            "PDF",
                                            f"{base}/files/fp.pdf",
                                            file_size=len(test_self.payloads["fp.pdf"]),
                                            md5=hashlib.md5(test_self.payloads["fp.pdf"]).hexdigest(),
                                        ),
                                    ],
                                )
                            ],
                        ),
                        _make_sub(
                            "Flaky Book",
                            "flaky_bundle",
                            [
                                _make_dl(
                                    "ebook",
                                    [
                                        _make_struct(
                                            "PDF",
                                            f"{base}/files/flaky.pdf",
                                            file_size=len(test_self.payloads["flaky.pdf"]),
                                            md5=hashlib.md5(test_self.payloads["flaky.pdf"]).hexdigest(),
                                        )
                                    ],
                                )
                            ],
                        ),
                        _make_sub(
                            "Expire Book",
                            "expire_bundle",
                            [
                                _make_dl(
                                    "ebook",
                                    [
                                        _make_struct(
                                            "PDF",
                                            f"{base}/files/expire.pdf?t={expire_token}",
                                            file_size=len(test_self.payloads["expire.pdf"]),
                                            md5=hashlib.md5(test_self.payloads["expire.pdf"]).hexdigest(),
                                        )
                                    ],
                                )
                            ],
                        ),
                        _make_sub(
                            "Resume Book",
                            "resume_bundle",
                            [
                                _make_dl(
                                    "ebook",
                                    [
                                        _make_struct(
                                            "PDF",
                                            f"{base}/files/resume.pdf",
                                            file_size=len(test_self.payloads["resume.pdf"]),
                                            md5=hashlib.md5(test_self.payloads["resume.pdf"]).hexdigest(),
                                        )
                                    ],
                                )
                            ],
                        ),
                    ],
                )

            def _send_json(self, obj, status: int = 200):
                body = json.dumps(obj).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                parsed = urllib.parse.urlparse(self.path)
                path = parsed.path

                if path == "/api/v1/user/order":
                    if self.headers.get("Cookie") != "_simpleauth_sess=valid":
                        self._send_json({"error": "unauth"}, status=401)
                        return
                    self._send_json([{"gamekey": "gk1"}])
                    return

                if path == "/api/v1/orders":
                    self._send_json({"gk1": self._build_order(expired=True)})
                    return

                if path == "/api/v1/order/gk1":
                    with test_self.lock:
                        test_self.state["refresh_hits"] += 1
                    self._send_json(self._build_order(expired=False))
                    return

                if path == "/files/expire.pdf" and parsed.query == "t=old":
                    self.send_response(403)
                    self.end_headers()
                    return

                if path == "/files/flaky.pdf":
                    with test_self.lock:
                        test_self.state["flaky_hits"] += 1
                        hit = test_self.state["flaky_hits"]
                    if hit == 1:
                        self.send_response(503)
                        self.send_header("Retry-After", "0.05")
                        self.end_headers()
                        return

                if path.startswith("/files/"):
                    fname = path[len("/files/") :]
                    data = test_self.payloads.get(fname)
                    if data is None:
                        self.send_response(404)
                        self.end_headers()
                        return
                    rng = self.headers.get("Range")
                    if rng and rng.startswith("bytes="):
                        start = int(rng[6:].split("-")[0])
                        slice_data = data[start:]
                        with test_self.lock:
                            test_self.state["range_seen"] = True
                        self.send_response(206)
                        self.send_header("Content-Range", f"bytes {start}-{len(data) - 1}/{len(data)}")
                        self.send_header("Content-Length", str(len(slice_data)))
                        self.end_headers()
                        self.wfile.write(slice_data)
                        return
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                    return

                self.send_response(404)
                self.end_headers()

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server_ref.append(self.server)
        self.base_url = f"http://127.0.0.1:{self.server.server_port}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)

    def test_parallel_download_resume_refresh_retry_and_verify(self):
        client = hd.HumbleClient(cookie_header="_simpleauth_sess=valid", api_base=self.base_url)
        orders = client.fetch_all_orders()
        self.assertEqual(len(orders), 1)

        with tempfile.TemporaryDirectory() as tmpdir:
            dest = pathlib.Path(tmpdir) / "dl"
            # Pre-seed a partial file for resume.pdf
            resume_part = dest / "2024-06-10_Test_Bundle" / "pdf" / "resume.pdf.part"
            resume_part.parent.mkdir(parents=True, exist_ok=True)
            resume_part.write_bytes(self.payloads["resume.pdf"][:1234])

            plan = hd.plan_downloads(orders, dest)
            engine = hd.DownloadEngine(jobs=4, retries=2, timeout=10, quiet=True, client=client)
            with mock.patch.object(hd, "_backoff_delay", return_value=0.01):
                results = engine.run(plan)

            self.assertEqual({r.status for r in results}, {"downloaded"})
            self.assertTrue(self.state["range_seen"])
            self.assertEqual(self.state["refresh_hits"], 1)
            self.assertGreaterEqual(self.state["flaky_hits"], 2)

            # Verify folder layout, exact contents, and zero leftover .part files
            expected_files = {
                "epub/fp.epub": self.payloads["fp.epub"],
                "pdf/fp.pdf": self.payloads["fp.pdf"],
                "pdf/flaky.pdf": self.payloads["flaky.pdf"],
                "pdf/expire.pdf": self.payloads["expire.pdf"],
                "pdf/resume.pdf": self.payloads["resume.pdf"],
            }
            purchase_root = dest / "2024-06-10_Test_Bundle"
            for rel, content in expected_files.items():
                fp = purchase_root / rel
                self.assertTrue(fp.is_file(), f"missing {fp}")
                self.assertEqual(fp.read_bytes(), content)
            self.assertEqual(list(dest.rglob("*.part")), [])

            # Re-run: everything should be skipped idempotently
            results2 = engine.run(plan)
            self.assertEqual({r.status for r in results2}, {"skipped"})

            # Corrupt fp.epub with same byte length -> --verify catches and re-downloads it
            corrupt_path = purchase_root / "epub" / "fp.epub"
            corrupt_path.write_bytes(b"X" * len(self.payloads["fp.epub"]))
            engine_verify = hd.DownloadEngine(
                jobs=2, retries=1, timeout=10, verify=True, quiet=True, client=client
            )
            results3 = engine_verify.run(plan)
            by_name = {r.task.filename: r.status for r in results3}
            self.assertEqual(by_name["fp.epub"], "downloaded")
            self.assertEqual(corrupt_path.read_bytes(), self.payloads["fp.epub"])
            self.assertEqual(by_name["fp.pdf"], "skipped")

    def test_persistent_md5_mismatch_fails_without_creating_dest(self):
        orders = [
            _make_order(
                "gk-bad",
                "Bad Bundle",
                "2024-07-01T00:00:00",
                [
                    _make_sub(
                        "Bad Book",
                        "bad_book",
                        [
                            _make_dl(
                                "ebook",
                                [
                                    _make_struct(
                                        "PDF",
                                        f"{self.base_url}/files/bad.pdf",
                                        file_size=len(self.payloads["bad.pdf"]),
                                        md5="0" * 32,
                                    )
                                ],
                            )
                        ],
                    )
                ],
            )
        ]
        with tempfile.TemporaryDirectory() as tmpdir:
            dest = pathlib.Path(tmpdir) / "dl"
            plan = hd.plan_downloads(orders, dest)
            engine = hd.DownloadEngine(jobs=1, retries=1, timeout=10, quiet=True)
            with mock.patch.object(hd, "_backoff_delay", return_value=0.01):
                results = engine.run(plan)
            self.assertEqual(results[0].status, "failed")
            self.assertIn("md5 mismatch", results[0].error or "")
            self.assertFalse(results[0].task.dest_path.exists())
            self.assertEqual(list(dest.rglob("*.part")), [])

    def test_dry_run_and_list_do_not_create_files(self):
        orders = [
            _make_order(
                "gk1",
                "Preview Bundle",
                "2024-08-01T00:00:00",
                [
                    _make_sub(
                        "Book A",
                        "book_a",
                        [_make_dl("ebook", [_make_struct("PDF", f"{self.base_url}/files/fp.pdf", file_size=123)])],
                    )
                ],
            )
        ]
        with tempfile.TemporaryDirectory() as tmpdir:
            orders_path = os.path.join(tmpdir, "orders.json")
            dest = os.path.join(tmpdir, "should-not-exist")
            with open(orders_path, "w", encoding="utf-8") as f:
                json.dump({"gk1": orders[0]}, f)

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = hd.main(["--orders-json", orders_path, "--list", "-q", dest])
            self.assertEqual(rc, 0)
            self.assertIn("2024-08-01_Preview_Bundle", buf.getvalue())
            self.assertFalse(os.path.exists(dest))

            buf2 = io.StringIO()
            with contextlib.redirect_stdout(buf2):
                rc2 = hd.main(["--orders-json", orders_path, "--dry-run", "-q", dest])
            self.assertEqual(rc2, 0)
            self.assertIn("pdf/", buf2.getvalue())
            self.assertIn("fp.pdf", buf2.getvalue())
            self.assertFalse(os.path.exists(dest))


if __name__ == "__main__":
    unittest.main()
