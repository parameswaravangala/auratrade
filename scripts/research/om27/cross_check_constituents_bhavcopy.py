"""Series-aware cross-check of constituent PDFs against the four pinned bhavcopy archives (OM-27).

For each archive, the constituent PDF of the same calendar month is compared with every archive
row whose SYMBOL is that constituent, in any series. Classes per constituent-pair:

  EQ_EXCLUSIVE        EQ rows only, one ISIN
  EQ_AND_OTHER        EQ rows (one ISIN) plus other-series rows
  OTHER_SERIES_ONLY   no EQ row; other-series rows with one ISIN
  ABSENT              no row for the symbol in this archive
  MISSING_IDENTITY    a relevant row has a blank ISIN
  AMBIGUOUS_IDENTITY  EQ rows carry more than one ISIN, or other-series rows carry more than one ISIN

Other-series presence is never treated as EQ tradability or as membership certification.
A pair is 'exact' when the PDF header date equals the archive date, otherwise 'noncontemporaneous'.

Pinned archive digests and row counts are from OM-27 10728 and must match data/nse-historical/
MANIFEST.txt. Row-level output goes to the git-ignored local folder; stdout holds counts only.
"""

from __future__ import annotations

import csv
import datetime as dt
import hashlib
import io
import json
import os
import sys
import zipfile
from collections import Counter, defaultdict

ARCHIVES = {
    "cm22MAR2014bhav.csv.zip": (dt.date(2014, 3, 22),
                                "a83a1b9924ccc4b2c396fca69235027fced18f210f6c009dc5f22a324f7e9410", 1375),
    "cm28FEB2015bhav.csv.zip": (dt.date(2015, 2, 28),
                                "17741347f64e1ec11d188da503f5aa8ee48ebd45661b383e560f68519f08fb55", 1534),
    "cm30OCT2016bhav.csv.zip": (dt.date(2016, 10, 30),
                                "c2c0d671d8d4bbc8d20dbd5e18ebcb57267c603c3db8c8c69746fc73e86c624c", 1626),
    "cm19OCT2017bhav.csv.zip": (dt.date(2017, 10, 19),
                                "6d7e502b7abe4e3cb39d52eed41e14515bf7e09db28cf2774d6ffbdfca307d86", 1694),
}
HEADER = ["SYMBOL", "SERIES", "OPEN", "HIGH", "LOW", "CLOSE", "LAST", "PREVCLOSE", "TOTTRDQTY",
          "TOTTRDVAL", "TIMESTAMP", "TOTALTRADES", "ISIN"]
CLASSES = ("EQ_EXCLUSIVE", "EQ_AND_OTHER", "OTHER_SERIES_ONLY", "ABSENT", "MISSING_IDENTITY",
           "AMBIGUOUS_IDENTITY")


class CheckError(Exception):
    pass


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def parse_archive(zip_bytes: bytes, archive_date: dt.date, expected_rows: int, label: str) -> list[dict]:
    """Strict read: one CSV member, exact header, every TIMESTAMP equal to the archive date."""
    with zipfile.ZipFile(io.BytesIO(zip_bytes)) as zf:
        names = zf.namelist()
        if len(names) != 1 or not names[0].lower().endswith(".csv"):
            raise CheckError(f"{label}: expected one CSV member, found {len(names)}")
        raw = zf.read(names[0])
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise CheckError(f"{label}: not UTF-8") from exc
    reader = csv.reader(io.StringIO(text))
    header = next(reader)
    if header[:len(HEADER)] != HEADER or any(h.strip() for h in header[len(HEADER):]):
        raise CheckError(f"{label}: unexpected header")
    out = []
    for n, fields in enumerate(reader, start=2):
        if not fields or not any(f.strip() for f in fields):
            continue
        rec = dict(zip(HEADER, [f.strip() for f in fields[:len(HEADER)]]))
        try:
            ts = dt.datetime.strptime(rec["TIMESTAMP"].title(), "%d-%b-%Y").date()
        except ValueError as exc:
            raise CheckError(f"{label}:{n}: bad TIMESTAMP") from exc
        if ts != archive_date:
            raise CheckError(f"{label}:{n}: TIMESTAMP {ts} differs from archive date {archive_date}")
        out.append(rec)
    if len(out) != expected_rows:
        raise CheckError(f"{label}: {len(out)} rows, pinned {expected_rows}")
    return out


def index_by_symbol(rows: list[dict]) -> dict[str, list[tuple[str, str]]]:
    idx: dict[str, list[tuple[str, str]]] = defaultdict(list)
    for r in rows:
        idx[r["SYMBOL"]].append((r["SERIES"], r["ISIN"]))
    return idx


def classify(symbol: str, idx: dict[str, list[tuple[str, str]]]) -> tuple[str, list[str], list[str]]:
    """Returns (class, series seen, ISINs relevant to the class)."""
    entries = idx.get(symbol, [])
    if not entries:
        return "ABSENT", [], []
    series = sorted({s for s, _ in entries})
    eq = [i for s, i in entries if s == "EQ"]
    other = [i for s, i in entries if s != "EQ"]
    relevant = eq if eq else other
    if any(not i for i in relevant):
        return "MISSING_IDENTITY", series, sorted(set(relevant))
    isins = sorted(set(relevant))
    if len(isins) > 1:
        return "AMBIGUOUS_IDENTITY", series, isins
    if eq:
        return ("EQ_EXCLUSIVE" if not other else "EQ_AND_OTHER"), series, isins
    return "OTHER_SERIES_ONLY", series, isins


def contemporaneity(pdf_date: dt.date, archive_date: dt.date) -> str:
    return "exact" if pdf_date == archive_date else "noncontemporaneous"


def trace_label(pair_class: str, pair_isins: list[str], elsewhere: dict[str, tuple]) -> str:
    """Explain one non-EQ_EXCLUSIVE constituent-pair observation with the other archives."""
    if pair_class == "MISSING_IDENTITY":
        return "MISSING_IDENTITY"
    if pair_class == "AMBIGUOUS_IDENTITY":
        return "AMBIGUOUS_IDENTITY_IN_PAIR"
    if pair_class == "EQ_AND_OTHER":
        return "EQ_PLUS_OTHER_SERIES"  # EQ identity clear; other-series presence noted only
    other_isins = {i for cls, _, isins in elsewhere.values() for i in isins if i}
    if pair_class == "OTHER_SERIES_ONLY":
        eq_elsewhere = any(cls in ("EQ_EXCLUSIVE", "EQ_AND_OTHER") and set(isins) == set(pair_isins)
                           for cls, _, isins in elsewhere.values())
        return "SERIES_DIFFERENCE_SAME_ISIN" if eq_elsewhere else "OTHER_SERIES_NO_EQ_ELSEWHERE"
    if pair_class == "ABSENT":
        return "ABSENT_IN_PAIR_SAME_ISIN_ELSEWHERE" if len(other_isins) == 1 else "ABSENT_IN_PAIR_UNRESOLVED"
    return "UNRESOLVED"


def run(bhav_dir: str, constituent_dir: str, out_dir: str, manifest_path: str) -> dict:
    manifest = {}
    with open(manifest_path, encoding="utf-8") as fh:
        for line in fh:
            if line.strip() and not line.startswith("#"):
                parts = line.split(None, 2)
                manifest[parts[2].strip()] = parts[0]
    monthly = {}
    with open(os.path.join(constituent_dir, "monthly-summary.csv"), encoding="utf-8") as fh:
        for rec in csv.DictReader(fh):
            monthly[rec["month"]] = rec
    symbols_by_month: dict[str, list[str]] = defaultdict(list)
    with open(os.path.join(constituent_dir, "rows.jsonl"), encoding="utf-8") as fh:
        for line in fh:
            rec = json.loads(line)
            symbols_by_month[rec["month"]].append(rec["symbol"])

    archive_index: dict[str, dict] = {}
    for name, (adate, pinned_sha, pinned_rows) in ARCHIVES.items():
        path = os.path.join(bhav_dir, name)
        with open(path, "rb") as fh:
            data = fh.read()
        if sha256_bytes(data) != pinned_sha:
            raise CheckError(f"{name}: digest differs from pinned OM-27 10728 value")
        if manifest.get(f"bhavcopy-samples/{name}") != pinned_sha:
            raise CheckError(f"{name}: digest differs from MANIFEST.txt")
        archive_index[name] = index_by_symbol(parse_archive(data, adate, pinned_rows, name))

    per_constituent, pair_summary, trace = [], [], []
    for name, (adate, _, _) in sorted(ARCHIVES.items(), key=lambda kv: kv[1][0]):
        month = f"{adate.year}-{adate.month:02d}"
        pdf = monthly.get(month)
        if pdf is None:
            raise CheckError(f"{name}: no constituent PDF for {month}")
        rel = contemporaneity(dt.date.fromisoformat(pdf["header_date"]), adate)
        counts = Counter()
        for sym in symbols_by_month[month]:
            cls, series, isins = classify(sym, archive_index[name])
            counts[cls] += 1
            rec = {"archive": name, "month": month, "symbol": sym, "class": cls, "series": series,
                   "isins": isins, "relation": rel}
            per_constituent.append(rec)
            if cls != "EQ_EXCLUSIVE":
                elsewhere = {n: classify(sym, archive_index[n]) for n in ARCHIVES if n != name}
                trace.append({"archive": name, "symbol": sym, "pair_class": cls,
                              "label": trace_label(cls, isins, elsewhere)})
        pair_summary.append({"archive": name, "pdf_month": month, "relation": rel,
                             "pdf_rows": len(symbols_by_month[month]),
                             **{c: counts.get(c, 0) for c in CLASSES}})

    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "per_constituent.jsonl"), "w", encoding="utf-8") as fh:
        for r in per_constituent:
            fh.write(json.dumps(r, sort_keys=True) + "\n")
    with open(os.path.join(out_dir, "trace.jsonl"), "w", encoding="utf-8") as fh:
        for t in trace:
            fh.write(json.dumps(t, sort_keys=True) + "\n")
    return {"pairs": pair_summary, "trace_labels": dict(Counter(t["label"] for t in trace))}


def main(argv: list[str]) -> int:
    if len(argv) != 4:
        print("usage: cross_check_constituents_bhavcopy.py <bhavcopy-dir> <constituent-parse-dir> "
              "<out-dir> <MANIFEST.txt>", file=sys.stderr)
        return 2
    try:
        result = run(argv[0], argv[1], argv[2], argv[3])
    except CheckError as exc:
        print(f"FAILED: {exc}", file=sys.stderr)
        return 1
    for pr in result["pairs"]:
        print({k: pr[k] for k in ("archive", "pdf_month", "relation", "pdf_rows", *CLASSES)})
    print("trace labels:", result["trace_labels"])
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
