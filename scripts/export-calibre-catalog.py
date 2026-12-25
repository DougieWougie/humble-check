#!/usr/bin/env python3
"""Export a lightweight catalog JSON from a Calibre library for HumbleCheck mobile.

Only exports (id, title, authors, pubdate) -- typically 50-200 KB even for a
large library -- so you can sync it via Nextcloud/WebDAV or Syncthing without
copying the full metadata.db or ebook files.

Usage:
  export-calibre-catalog.py <calibre-library-dir-or-metadata.db> <output.json>
"""
import argparse
import datetime
import json
import os
import sqlite3
from collections import defaultdict


def export_catalog(source_path: str, output_path: str) -> int:
    db_path = (
        source_path
        if os.path.isfile(source_path)
        else os.path.join(os.path.abspath(source_path), "metadata.db")
    )
    if not os.path.isfile(db_path):
        raise SystemExit(f"error: metadata.db not found at {db_path}")

    db = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    db.row_factory = sqlite3.Row
    try:
        books_rows = db.execute(
            "SELECT id, title, pubdate FROM books ORDER BY id"
        ).fetchall()
        authors = defaultdict(list)
        for row in db.execute(
            "SELECT book, name FROM books_authors_link l "
            "JOIN authors a ON a.id = l.author ORDER BY l.id"
        ):
            authors[row["book"]].append(row["name"])
    finally:
        db.close()

    books = [
        {
            "id": row["id"],
            "title": row["title"],
            "authors": authors.get(row["id"], []),
            "pubdate": str(row["pubdate"])[:10] if row["pubdate"] else None,
        }
        for row in books_rows
    ]

    payload = {
        "schema_version": 1,
        "exported_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "count": len(books),
        "books": books,
    }

    os.makedirs(os.path.dirname(os.path.abspath(output_path)), exist_ok=True)
    tmp_path = f"{output_path}.tmp"
    with open(tmp_path, "w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp_path, output_path)
    return len(books)


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("library", help="Calibre library directory or path to metadata.db")
    ap.add_argument("output", help="Destination JSON file (e.g. ~/Nextcloud/calibre-catalog.json)")
    args = ap.parse_args()
    count = export_catalog(args.library, args.output)
    print(f"Exported {count} books to {args.output}")


if __name__ == "__main__":
    main()
