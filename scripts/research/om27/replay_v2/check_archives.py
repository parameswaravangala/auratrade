"""Read-only local NSE archive inventory; no downloads, exports or database access."""
import argparse
import csv
import hashlib
import io
import json
import os
import re
import zipfile
from collections import Counter, defaultdict
from datetime import date
from pathlib import Path

MONTHS = 'JAN FEB MAR APR MAY JUN JUL AUG SEP OCT NOV DEC'.split()
EXPECTED = dict(zip(range(2014, 2020), (244, 248, 247, 248, 246, 245)))
HEADER = 'SYMBOL SERIES OPEN HIGH LOW CLOSE LAST PREVCLOSE TOTTRDQTY TOTTRDVAL TIMESTAMP TOTALTRADES ISIN'.split()
LIMIT = 32 * 1024 * 1024
PINS = {
    '2014-03-22': 'a83a1b9924ccc4b2c396fca69235027fced18f210f6c009dc5f22a324f7e9410',
    '2015-02-28': '17741347f64e1ec11d188da503f5aa8ee48ebd45661b383e560f68519f08fb55',
    '2016-10-30': 'c2c0d671d8d4bbc8d20dbd5e18ebcb57267c603c3db8c8c69746fc73e86c624c',
    '2017-10-19': '6d7e502b7abe4e3cb39d52eed41e14515bf7e09db28cf2774d6ffbdfca307d86',
}


def archive_name(d):
    return f'cm{d.day:02}{MONTHS[d.month-1]}{d.year}bhav.csv.zip'


def load_plan(path):
    with path.open(encoding='utf-8-sig', newline='') as f:
        rows = list(csv.DictReader(f, strict=True))
    dates = [date.fromisoformat(r['session_date']) for r in rows]
    if dates != sorted(set(dates)) or Counter(d.year for d in dates) != EXPECTED:
        raise ValueError('unexpected plan date coverage')
    for d, r in zip(dates, rows):
        if r['year'] != str(d.year) or r['session_date'] != d.isoformat():
            raise ValueError('invalid plan date')
        url = f'https://nsearchives.nseindia.com/content/historical/EQUITIES/{d.year}/{MONTHS[d.month-1]}/{archive_name(d)}'
        if r['official_archive_url'] != url:
            raise ValueError('unexpected candidate URL')
    return dates


def check(path, d):
    if path.is_symlink() or not path.is_file() or path.stat().st_size > LIMIT:
        raise ValueError('unsafe archive')
    raw = path.read_bytes()
    digest = hashlib.sha256(raw).hexdigest()
    pin = PINS.get(d.isoformat())
    if pin and digest != pin:
        raise ValueError('pinned hash mismatch')
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        infos = z.infolist()
        if len(infos) != 1 or infos[0].filename.casefold() != archive_name(d)[:-4].casefold() or infos[0].file_size > LIMIT:
            raise ValueError('unexpected zip member')
        data = z.read(infos[0])  # checks CRC; never extracts a file
    reader = csv.reader(io.StringIO(data.decode('utf-8-sig'), newline=''), strict=True)
    header = next(reader)
    if header != HEADER + ['']:
        raise ValueError('unexpected CSV header')
    expected = f'{d.day:02}-{MONTHS[d.month-1]}-{d.year}'
    n = 0
    for row in reader:
        if not row or not any(x.strip() for x in row):
            continue
        if len(row) != len(HEADER) + 1 or row[-1].strip() or not row[0].strip() or not row[1].strip():
            raise ValueError('invalid CSV row')
        if row[10].strip().upper() != expected:
            raise ValueError('trade date mismatch')
        if row[12].strip() and not re.fullmatch(r'[A-Z]{2}[A-Z0-9]{9}[0-9]', row[12].strip()):
            raise ValueError('invalid ISIN format')
        n += 1
    if not n:
        raise ValueError('empty archive')
    return digest, n


def inventory(dates, roots):
    wanted = {archive_name(d).casefold(): d for d in dates}
    found = defaultdict(set)
    def on_error(exc):
        raise OSError('archive directory scan incomplete') from exc
    for root in roots:
        if root.is_symlink() or not root.is_dir():
            raise ValueError('missing or unsafe archive root')
        for folder, dirs, names in os.walk(root, followlinks=False, onerror=on_error):
            dirs[:] = [x for x in dirs if not (Path(folder) / x).is_symlink()]
            for name in names:
                if name.casefold() in wanted:
                    found[wanted[name.casefold()]].add(Path(folder) / name)
    daily, annual = [], defaultdict(Counter)
    for d in dates:
        good, bad = set(), 0
        for p in sorted(found[d]):
            try:
                good.add(check(p, d))
            except (ValueError, OSError, UnicodeError, csv.Error, zipfile.BadZipFile, RuntimeError, StopIteration, NotImplementedError):
                bad += 1
        status = ('MISSING_IN_SCANNED_ROOTS' if not found[d] else 'INVALID' if not good else
                  'REVIEW' if bad or len(good) > 1 else 'STRUCTURE_OK')
        row = {'date': d.isoformat(), 'status': status, 'files': len(found[d]), 'invalid_files': bad}
        if status == 'STRUCTURE_OK':
            row['sha256'], row['rows'] = next(iter(good))
            row['known_pin_checked'] = d.isoformat() in PINS
        daily.append(row)
        annual[str(d.year)][status] += 1
    return {'status': 'INVENTORY_ONLY_NOT_CERTIFIED', 'sessions': len(dates), 'annual': dict(annual), 'daily': daily,
            'limits': 'Missing is scoped to supplied roots and exact legacy filenames; structure and pins do not prove daily PIT eligibility or data rights.'}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--plan', type=Path, required=True)
    p.add_argument('--root', type=Path, action='append', required=True)
    a = p.parse_args()
    try:
        print(json.dumps(inventory(load_plan(a.plan), a.root), indent=2, sort_keys=True))
    except (ValueError, KeyError, OSError, csv.Error):
        p.exit(1, 'FAILED: plan or archive-root inventory incomplete or invalid.\n')


if __name__ == '__main__':
    main()
