---
name: humble-check
description: Check a Humble Bundle against a Calibre library — which titles are new, and what share of the bundle you don't own.
disable-model-invocation: true
---

# Humble Bundle check

The dedupe rule holds here too: **a shared title is a candidate, never proof.**
Humble routinely bundles a newer edition of a book the library already holds, so a
title match means "judge the edition", not "owned". Only *no match* is a certainty.

The script lives beside this file in `scripts/`; it is read-only and carries its
own `--help`.

## 1. Inputs

Two things are needed: the bundle URL (`https://www.humblebundle.com/books/<slug>`)
and the library path. Confirm the library path holds a `metadata.db`. Calibre may
stay open — nothing here writes.

## 2. Run the check

```
python3 scripts/bundlecheck.py <bundle-url> <library>
```

It fetches the page, parses the bundle data Humble embeds in it, and compares each
item's subtitle-stripped title against the library — the same normalisation
`detect.py` uses, so edition words (`6th`, `Edition`, …) don't block a match.
Mixed bundles are filtered to ebooks; pass `--all-types` to compare everything.

**If the fetch or parse fails** (Humble blocks the request, or changes the page
structure): fetch the page yourself with WebFetch, extract the item titles, write
them to a file one per line, and re-run with `--titles <file> <library>`. The
comparison is identical from there.

## 3. Judge the candidates

Three buckets come out:

- **NOT IN LIBRARY** — no title match. These are definitely new. No judgment needed.
- **OWNED?** — title match, printed with the bundle's edition and authors where the
  page gives them (`[2nd edition   authors='…']`), the library record (authors,
  pubdate), and a `[titles differ — check the edition]` flag where the full titles
  diverge. Judge
  each: same book, or a newer edition? The database pubdate is scraped and routinely
  wrong — where it matters, the calibre-dedupe skill's `edition.py` proves the
  library copy's edition from the file itself.
- **NEAR** — token overlap only. Usually distinct books that share words; glance and
  dismiss unless a subtitle variation is hiding a real match.

**Done when:** every OWNED? and NEAR row has a verdict — owned, or effectively new.

## 4. Report

The script prints the floor and ceiling; turn the verdicts into the real number:

> 12 of 15 titles are not in the library — 80% of the bundle is new. Of the 3
> matches, one is a newer edition than you own, so effectively 87% is new.

State which matched titles were counted as owned and why, so the reasoning
survives to the purchase decision.

## Gotchas

- Since November 2026 the page is a Next.js app: the parser decodes the inline
  flight payload (`self.__next_f.push(...)`) and reads
  `bundlePage.tiers[].bundleItems[]`. Higher tiers repeat lower-tier items as
  `"$e:…"` reference strings, so items are deduplicated by id and the count is
  checked against the page's `totalItems`. The older
  `<script id="webpack-bundle-page-data">` layout is kept as a fallback. Humble
  reworks this occasionally; that is what the `--titles` fallback is for.
- Current pages give bare titles (`"Fluent Python"`); the edition survives only in
  the item key (`fluentpython2ndedition_…`), which is where the printed edition
  comes from. No edition shown means the key had none — not that it is a 1st.
  Older pages put edition suffixes in the title; the normaliser strips those for
  matching — which is exactly why a match is only a candidate.
- An audiobook of an ebook you own is a different product. Audiobooks are skipped by
  default; with `--all-types` they will title-match the ebook and land in OWNED?.
- Matching is by title alone. The bundle's authors (Humble's `developers` field)
  are printed beside each match to compare by eye, but are sometimes empty, and
  older pages held the publisher there instead.
