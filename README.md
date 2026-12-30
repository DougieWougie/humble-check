# humble-check

![humble-check banner](assets/humble-check-banner.png)

A toolkit for checking [Humble Bundle](https://www.humblebundle.com/books) ebooks
against a [Calibre](https://calibre-ebook.com/) library, bulk-downloading purchases
from the command line, and triaging bundles on Android.

### Components

| Component | Path | What it does |
|---|---|---|
| **Claude Code skill & CLI checker** | [`skills/humble-check/`](skills/humble-check/) | Read-only check comparing a Humble Bundle URL (or title list) against `metadata.db` |
| **Bulk CLI downloader** | [`scripts/humble-download.py`](scripts/humble-download.py) | Parallel downloader grouped by date-prefixed purchase & format, with browser cookie reading and `--missing-from` Calibre filtering |
| **Calibre catalog exporter** | [`scripts/export-calibre-catalog.py`](scripts/export-calibre-catalog.py) | Exports a compact JSON catalog for mobile sync or `--missing-from` |
| **Android companion app** | [`android/`](android/) | Offline-first Kotlin + Jetpack Compose app with Calibre & Humble sync and deduplication |

The dedupe rule holds across all of them, in reverse:

> **A shared title is a candidate for ownership, never proof.**

Humble routinely bundles a newer edition of a book the library already holds,
and title matching alone can't see that. So every match is printed with the
bundle's edition and authors (where Humble gives them) beside the library
record — authors, pubdate — so the edition can be judged. Only *no match* is a
certainty.

## Install

Two routes. Either way, run it from Claude Code afterwards with `/humble-check`.

### As a plugin

```
/plugin marketplace add ~/Projects/humble-check
/plugin install humble-check@dougie
```

The marketplace `source` is `"./"`, so this works from a local path today and from a
git remote unchanged once the repo is pushed.

### With install.sh

```sh
./install.sh
```

Copies `skills/humble-check/` into `~/.claude/skills/humble-check`, then marks the
script executable. It is safe to re-run: an existing install is moved aside to
`humble-check.bak.<timestamp>` first, never overwritten in place.

Before copying it warns — without failing — if `python3` is missing from `PATH`.

Override the target root with `CLAUDE_DIR` if your config lives elsewhere:

```sh
CLAUDE_DIR=/some/other/.claude ./install.sh
```

To remove it:

```sh
./uninstall.sh
```

That deletes the installed skill and leaves every `.bak.<timestamp>` backup in place,
listing them so you can clear them yourself.

**`install.sh` copies rather than symlinks.** While you are editing the skill in this
repo, re-run `./install.sh` to pick the changes up — an edit here does not reach
`~/.claude/skills` on its own.

## Requirements

Python 3.8+. No third-party packages — the bundle page is fetched and parsed with
the standard library. A Calibre library (a directory holding `metadata.db`).

## What it does

```
python3 skills/humble-check/scripts/bundlecheck.py <bundle-url> <library>
```

Fetches the bundle page, parses the bundle data Humble embeds in it (the
Next.js flight payload, falling back to the older `webpack-bundle-page-data`
blob), and compares each item's subtitle- and edition-stripped title against
the library. Three buckets come out:

| Bucket | Meaning |
|---|---|
| **NOT IN LIBRARY** | No title match — definitely new, no judgment needed |
| **OWNED?** | Title matched — printed with the bundle's edition and authors and the library record, so the edition can be judged |
| **NEAR** | Token overlap only — usually a distinct book that happens to share words |

Mixed bundles (books alongside audiobooks, software, etc.) are filtered to
ebooks by default; pass `--all-types` to compare everything. The script is
entirely read-only on both sides — it never touches the library or the bundle.

It prints a floor and ceiling: how many titles are certainly new (NOT IN
LIBRARY), and how many more could be, if none of the OWNED?/NEAR matches turns
out to be the edition you own.

### If the fetch or parse fails

Humble occasionally reworks the bundle page, or may block a bare fetch. Fetch the
page by hand, extract the item titles, write them to a file one per line, and
re-run with `--titles`:

```
python3 skills/humble-check/scripts/bundlecheck.py --titles titles.txt <library>
```

The comparison from there on is identical.

## Example

Against a 469-book library and the current Packt embedded-firmware bundle:

```
19 of 20 titles have no library match: 95% of the bundle is definitely new.
1 more is a candidate -- up to 100% if none of those matches is the edition you own.
```

The one match — *Bare-Metal Embedded C Programming* — was flagged against an
unrelated book, *Bare Metal C: Embedded Programming for the Real World*, purely on
shared words: `[titles differ -- check the edition]`.

## Bulk Downloading Purchases (`scripts/humble-download.py`)

Download purchased Humble Bundle files in parallel from the command line, grouped by
date-prefixed purchase folder and format:

```text
<dest>/
  2024-06-10_OReilly_Python_Bundle/
    epub/
      fluent_python_2e.epub
    pdf/
      fluent_python_2e.pdf
    supplement/
      code_examples.zip
```

All downloadable formats are included by default (PDF, EPUB, MOBI, CBZ, supplements,
audio, etc.). Files stream to `.part` with HTTP `Range` resume support, MD5/SHA1
verification, atomic rename on completion, transient-error retries, and automatic
single-order URL refresh if a signed CDN URL expires mid-run.

### Authentication

Cookies are resolved automatically in this order (without printing secret values):

1. `--orders-json <path>` — offline fallback using a saved `/api/v1/orders` response.
2. `--cookies <cookies.txt>` — Netscape cookie file.
3. `--cookie-file <path>` — raw `Cookie:` header or `_simpleauth_sess` token file.
4. `HUMBLE_COOKIE` environment variable.
5. Local browser profile (`--browser auto|firefox|chrome|chromium|brave|vivaldi|edge`,
   optional `--browser-profile <path>`), copying cookie SQLite + WAL files to a
   temporary directory so browsers can stay open. On Linux, Chromium `v10`/`v11`
   cookies decrypt via `cryptography` / `secretstorage` (with `secret-tool` / `openssl`
   fallbacks) including Chrome 130+ host-hash prefix stripping.

### Examples

```sh
# List matching purchases (uses browser cookies automatically)
python3 scripts/humble-download.py --list

# Preview the grouped download tree without writing files
python3 scripts/humble-download.py --dry-run --purchase "O'Reilly"

# Bulk-download with 6 parallel workers (all formats)
python3 scripts/humble-download.py --jobs 6 ~/Books/Humble

# Download only items missing from a Calibre library (or exported catalog JSON)
# -- skips OWNED? candidates and prints them with edition/library details;
#    pass --skip-near to also skip NEAR token-overlap matches, or
#    --include-owned-candidates to download and annotate them.
python3 scripts/humble-download.py \
  --missing-from /path/to/calibre-library \
  --formats epub,pdf* \
  ~/Books/Humble
```

Other useful flags: `--gamekey`, `--since YYYY-MM-DD`, `--exclude-formats`,
`--ebooks-only`, `--verify` (re-hash existing files instead of trusting file size),
`--retries`, `--timeout`, and `-q/--quiet`.

Run the unit and integration tests with:

```sh
python3 -m unittest discover -s scripts -p "test_*.py" -v
```

## Android App (`android/`)

A native **Kotlin + Jetpack Compose** Android port (`me.dougals.humblecheck`) lives
under `android/` alongside the Python Claude Code skill:

- **`:core`** — pure Kotlin JVM module implementing the same title normalisation,
  Next.js RSC flight + legacy webpack HTML parser, and three-bucket matcher
  (`NOT IN LIBRARY`, `OWNED?`, `NEAR`).
- **`:app`** — offline-first Android app backed by Room with hybrid ownership
  tracking:
  - **Calibre snapshot sync**: import `metadata.db`, `calibredb list --for-machine`
    JSON, or CSV either via Android's file picker (e.g. Syncthing / Nextcloud local
    sync folder) or directly from a **WebDAV / Nextcloud URL** (with optional
    App Password stored using Android Keystore AES-GCM and optional daily Wi-Fi
    background sync).
  - **Humble Bundle account sync**: sign in via an in-app WebView (or paste a
    `_simpleauth_sess` session cookie) to import ebooks from your past Humble
    orders—even bundles not yet downloaded into Calibre. The session cookie
    stays in the app's private WebView storage, which is excluded from backups; the
    app itself only records that you are signed in.
  - **In-app purchase overlay**: mark a checked bundle (or selected titles) as
    purchased right on your phone so future checks count those titles as owned
    even before importing them into Calibre, and reconcile duplicates after your
    next Calibre sync.
  - **Share Sheet & interactive triage**: share any `humblebundle.com/books/...`
    link straight into HumbleCheck, tap `OWNED?` / `NEAR` matches to record
    edition verdicts, and watch the effective **% new** recalculate live.

### Exporting a tiny Calibre catalog for mobile sync

Instead of syncing the full `metadata.db`, you can dump just `(id, title, authors, pubdate)`
to a compact JSON file (typically 50–200 KB) for Nextcloud/WebDAV or Syncthing:

```sh
python3 scripts/export-calibre-catalog.py /path/to/calibre-library ~/Nextcloud/calibre-catalog.json
```

### Building the Android app

```sh
cd android
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

## Related

Pairs naturally with `calibre-dedupe` if you also want to de-duplicate the library
itself — its `edition.py` proves an edition from the file when a database pubdate
can't be trusted.

## Licence

MIT — see [LICENSE](LICENSE).
