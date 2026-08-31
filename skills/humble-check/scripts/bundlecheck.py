#!/usr/bin/env python3
"""Check a Humble Bundle against a Calibre library.

Read-only. Fetches the bundle page (or takes a plain title list), matches
each item's title against the library, and reports what the bundle would add.

A shared title is a CANDIDATE for ownership, never proof: publishers reissue
under an unchanged title, and Humble routinely bundles a newer edition of a
book the library already holds. Every match is printed with its library
record so the edition can be judged; only NO MATCH is a certainty.

Usage:
  bundlecheck.py https://www.humblebundle.com/books/<slug> <library>
  bundlecheck.py --titles titles.txt <library>      # one title per line

The URL form parses the JSON blob Humble embeds in the page
(<script id="webpack-bundle-page-data">). If Humble changes that structure
or blocks the fetch, extract the item titles by any other means, write them
one per line, and use --titles.
"""
import argparse, json, os, re, sqlite3, sys, unicodedata
import urllib.request
from collections import defaultdict

STOP = r'\b(the|a|an|and|edition|ed|revised|updated|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|1st|2nd|3rd|4th|5th|6th|7th|8th|9th|10th)\b'

UA = 'Mozilla/5.0 (X11; Linux x86_64; rv:129.0) Gecko/20100101 Firefox/129.0'


def norm(s):
    s = unicodedata.normalize('NFKD', s or '')
    s = ''.join(c for c in s if not unicodedata.combining(c))
    s = re.sub(r'[^a-z0-9]+', ' ', s.lower())
    s = re.sub(STOP, ' ', s)
    return ' '.join(s.split())


def base(s):
    """Title with any subtitle stripped -- 'Foo: Bar' and 'Foo' collide."""
    return norm(re.split(r'[:(–—]| - ', s or '')[0])


# --- bundle side ------------------------------------------------------------

def fetch(url):
    req = urllib.request.Request(url, headers={'User-Agent': UA})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read().decode('utf-8', 'replace')


def find_key(obj, key):
    """First value for `key` anywhere in a nested JSON structure."""
    if isinstance(obj, dict):
        if key in obj:
            return obj[key]
        for v in obj.values():
            r = find_key(v, key)
            if r is not None:
                return r
    elif isinstance(obj, list):
        for v in obj:
            r = find_key(v, key)
            if r is not None:
                return r
    return None


def bundle_items(html):
    """(bundle_name, [(human_name, content_type_or_None)]) from the page HTML."""
    blobs = re.findall(
        r'<script[^>]*id="webpack-bundle-page-data"[^>]*>(.*?)</script>',
        html, re.DOTALL)
    if not blobs:  # fall back to any JSON script that mentions the item table
        blobs = [m for m in re.findall(
            r'<script[^>]*type="application/json"[^>]*>(.*?)</script>',
            html, re.DOTALL) if 'tier_item_data' in m]
    for blob in blobs:
        try:
            data = json.loads(blob)
        except ValueError:
            continue
        items = find_key(data, 'tier_item_data')
        if not isinstance(items, dict):
            continue
        basic = find_key(data, 'basic_data') or {}
        name = basic.get('human_name') if isinstance(basic, dict) else None
        out = []
        for it in items.values():
            if isinstance(it, dict) and it.get('human_name'):
                out.append((it['human_name'], it.get('item_content_type')))
        if out:
            return name, out
    raise SystemExit(
        'error: no item data found in the page. Humble may have changed the '
        'page structure or blocked the fetch.\n'
        'Fallback: extract the item titles yourself, one per line, and re-run '
        'with --titles <file>.')


def read_titles(path):
    out = []
    with open(path) as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith('#'):
                out.append((line, None))
    if not out:
        raise SystemExit(f'error: no titles in {path}')
    return out


# --- library side -----------------------------------------------------------

def load(lib):
    db = sqlite3.connect(f'file:{os.path.join(lib, "metadata.db")}?mode=ro', uri=True)
    db.row_factory = sqlite3.Row
    b = {r['id']: dict(r) for r in db.execute('select id,title,pubdate from books')}
    au = defaultdict(list)
    for r in db.execute('select book,name from books_authors_link l join authors a on a.id=l.author order by l.id'):
        au[r['book']].append(r['name'])
    return b, au


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('source', help='bundle URL, or a titles file with --titles')
    ap.add_argument('library', nargs='?', default='.')
    ap.add_argument('--titles', action='store_true',
                    help='treat SOURCE as a file of titles, one per line')
    ap.add_argument('--all-types', action='store_true',
                    help='compare every item, not just ebooks')
    args = ap.parse_args()

    lib = os.path.abspath(args.library)
    if not os.path.isfile(os.path.join(lib, 'metadata.db')):
        raise SystemExit(f'error: no metadata.db under {lib}')

    if args.titles:
        bname, items = args.source, read_titles(args.source)
    else:
        bname, items = bundle_items(fetch(args.source))
        bname = bname or args.source

    # Filter to ebooks when the bundle labels its items; a mixed bundle's
    # audiobooks and software are not what the library holds.
    skipped = defaultdict(int)
    if not args.all_types and any(t for _, t in items):
        kept = []
        for name, t in items:
            if t is None or t.lower() == 'ebook':
                kept.append((name, t))
            else:
                skipped[t] += 1
        items = kept

    b, au = load(lib)
    index = defaultdict(list)
    for bid, m in b.items():
        index[base(m['title'])].append(bid)
    toksets = {bid: frozenset(base(m['title']).split()) for bid, m in b.items()}

    missing, matched, near = [], [], []
    for name, _ in sorted(items, key=lambda x: x[0].lower()):
        k = base(name)
        if k and index.get(k):
            matched.append((name, index[k]))
            continue
        toks = frozenset(k.split())
        hits = [bid for bid, ts in toksets.items()
                if len(toks) >= 2 and len(ts) >= 2 and (toks <= ts or ts <= toks)]
        if hits:
            near.append((name, hits))
        else:
            missing.append(name)

    total = len(items)
    print(f'bundle : {bname}')
    print(f'library: {lib}  ({len(b)} books)')
    print(f'items  : {total} compared'
          + (''.join(f'   [{n} {t} skipped]' for t, n in sorted(skipped.items())) or ''))
    print()

    if missing:
        print(f'NOT IN LIBRARY ({len(missing)}):')
        for name in missing:
            print(f'  - {name}')
        print()

    def show(bucket, label, note):
        if not bucket:
            return
        print(f'{label} ({len(bucket)}) -- {note}:')
        for name, ids in bucket:
            print(f'  - bundle: {name!r}')
            for bid in ids:
                m = b[bid]
                print(f'      id={bid:<6} {m["title"]!r}'
                      f'   authors={au.get(bid)}   pubdate={str(m["pubdate"])[:10]}')
                if norm(name) != norm(m['title']):
                    print('      [titles differ -- check the edition]')
        print()

    show(matched, 'OWNED?', 'title match, judge the edition')
    show(near, 'NEAR', 'token overlap only, probably distinct books')

    if total:
        pct = 100 * len(missing) / total
        print(f'{len(missing)} of {total} titles have no library match: '
              f'{pct:.0f}% of the bundle is definitely new.')
        unsure = len(matched) + len(near)
        if unsure:
            hi = 100 * (len(missing) + unsure) / total
            word = 'is a candidate' if unsure == 1 else 'are candidates'
            print(f'{unsure} more {word} -- up to {hi:.0f}% if none of '
                  f'those matches is the edition you own.')
    else:
        print('nothing to compare.')


if __name__ == '__main__':
    main()
