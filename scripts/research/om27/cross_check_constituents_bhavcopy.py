"""Series-aware cross-check of constituent PDFs against the four pinned bhavcopy archives (OM-27).

Inputs are verified first: the parse-run manifest must match every derived file (rows, summary,
counts, months). Each archive must match its pinned digest (OM-27 10728) and MANIFEST.txt, and must
pass the strict structural read: one CSV member, exact header, 14 fields with an empty terminal field,
no blank SYMBOL or SERIES, a well-formed ISIN when present, every TIMESTAMP equal to the archive date.

For each archive, the constituent PDF of the same calendar month is compared with the archive rows
for that symbol. Classes (per constituent-pair):

  EQ_EXCLUSIVE           EQ rows only, one ISIN
  EQ_PLUS_OTHER          EQ rows (one ISIN) plus other series rows; other-series ISIN status reported
  BE_ONLY                BE rows only (BE is an equity series); not EQ tradability
  BE_PLUS_OTHER          BE rows plus other series rows
  UNVERIFIED_OTHER_ONLY only non-equity/unverified series rows; not an equity identity observation
  ABSENT                 no row for the symbol in this archive
  MISSING_IDENTITY       the relevant rows have a blank ISIN
  AMBIGUOUS_IDENTITY     the relevant rows carry more than one ISIN

Other-series presence is never EQ tradability or membership certification.
Pair relation: 'exact' when the PDF header date equals the archive date, else 'noncontemporaneous'.
Row-level output stays in the git-ignored local folder; stdout and the committed notes hold counts only.
"""

from __future__ import annotations

import csv
import datetime as dt
import hashlib
import io
import json
import os
import re
import sys
import zipfile
from collections import Counter, defaultdict

# Isolated mode (-I) drops the script folder from sys.path; add it explicitly.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from om27_guard import GuardError, assert_git_ignored
from parse_constituent_tables import ValidationError, verify_parse_manifest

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
ISIN_RE = re.compile(r"^[A-Z]{2}[A-Z0-9]{9}[0-9]$")
CLASSES = ("EQ_EXCLUSIVE", "EQ_PLUS_OTHER", "BE_ONLY", "BE_PLUS_OTHER", "UNVERIFIED_OTHER_ONLY",
           "ABSENT", "MISSING_IDENTITY", "AMBIGUOUS_IDENTITY")
OTHER_ISIN_STATUS = ("OTHER_SAME_AS_EQ", "OTHER_DIFFERENT_FROM_EQ", "OTHER_MISSING_ISIN")


class CheckError(Exception):
    pass


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def parse_archive(zip_bytes: bytes, archive_date: dt.date, expected_rows: int, label: str) -> list[dict]:
    with zipfile.ZipFile(io.BytesIO(zip_bytes)) as zf:
        names = zf.namelist()
        if len(names) != 1 or not names[0].lower().endswith(".csv"):
            raise CheckError(f"{label}: expected one CSV member, found {len(names)}")
        raw = zf.read(names[0])
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise CheckError(f"{label}: not UTF-8") from exc
    try:
        reader = csv.reader(io.StringIO(text), strict=True)
        header = next(reader)
        if header != HEADER + [""]:
            raise CheckError(f"{label}: unexpected header")
        out = []
        for n, fields in enumerate(reader, start=2):
            if not fields or not any(f.strip() for f in fields):
                continue
            if len(fields) != len(HEADER) + 1 or fields[-1].strip() != "":
                raise CheckError(f"{label}:{n}: field count {len(fields)} is not the documented width")
            rec = dict(zip(HEADER, [f.strip() for f in fields[:len(HEADER)]]))
            if not rec["SYMBOL"] or not rec["SERIES"]:
                raise CheckError(f"{label}:{n}: blank SYMBOL or SERIES")
            if rec["ISIN"] and not ISIN_RE.match(rec["ISIN"]):
                raise CheckError(f"{label}:{n}: malformed ISIN")
            try:
                ts = dt.datetime.strptime(rec["TIMESTAMP"].title(), "%d-%b-%Y").date()
            except ValueError as exc:
                raise CheckError(f"{label}:{n}: bad TIMESTAMP") from exc
            if ts != archive_date:
                raise CheckError(f"{label}:{n}: TIMESTAMP {ts} differs from archive date {archive_date}")
            out.append(rec)
    except csv.Error as exc:
        raise CheckError(f"{label}: malformed CSV ({exc})") from exc
    if len(out) != expected_rows:
        raise CheckError(f"{label}: {len(out)} rows, pinned {expected_rows}")
    return out


def index_by_symbol(rows: list[dict]) -> dict[str, list[tuple[str, str]]]:
    idx: dict[str, list[tuple[str, str]]] = defaultdict(list)
    for r in rows:
        idx[r["SYMBOL"]].append((r["SERIES"], r["ISIN"]))
    return idx


def classify(symbol: str, idx: dict[str, list[tuple[str, str]]]) -> dict:
    entries = idx.get(symbol, [])
    if not entries:
        return {"class": "ABSENT", "series": [], "isins": [], "other_isin_status": []}
    series = sorted({s for s, _ in entries})
    eq = [i for s, i in entries if s == "EQ"]
    be = [i for s, i in entries if s == "BE"]
    other = [(s, i) for s, i in entries if s not in ("EQ", "BE")]
    if eq:
        primary, base = eq, ("EQ_EXCLUSIVE" if not (be or other) else "EQ_PLUS_OTHER")
    elif be:
        primary, base = be, ("BE_ONLY" if not other else "BE_PLUS_OTHER")
    else:
        primary, base = [i for _, i in other], "UNVERIFIED_OTHER_ONLY"
    if any(not i for i in primary):
        cls = "MISSING_IDENTITY"
    elif len(set(primary)) > 1:
        cls = "AMBIGUOUS_IDENTITY"
    else:
        cls = base
    status = []
    if eq and (be or other):
        ref = set(eq)
        for _, i in [(s, i) for s, i in entries if s != "EQ"]:
            if not i:
                status.append("OTHER_MISSING_ISIN")
            elif i in ref:
                status.append("OTHER_SAME_AS_EQ")
            else:
                status.append("OTHER_DIFFERENT_FROM_EQ")
    return {"class": cls, "series": series, "isins": sorted(set(primary)), "other_isin_status": sorted(status)}


def contemporaneity(pdf_date: dt.date, archive_date: dt.date) -> str:
    return "exact" if pdf_date == archive_date else "noncontemporaneous"


def trace_label(rec: dict, elsewhere: dict[str, dict]) -> str:
    cls, isins = rec["class"], rec["isins"]
    if cls == "MISSING_IDENTITY":
        return "MISSING_IDENTITY"
    if cls == "AMBIGUOUS_IDENTITY":
        return "AMBIGUOUS_IDENTITY_IN_PAIR"
    if cls in ("EQ_EXCLUSIVE", "EQ_PLUS_OTHER"):
        return "EQ_IDENTITY_CLEAR" if cls == "EQ_EXCLUSIVE" else "EQ_PLUS_OTHER_SERIES"
    same_elsewhere = [o for o in elsewhere.values() if o["isins"] and set(o["isins"]) == set(isins)]
    if cls == "BE_ONLY" and any(o["class"] in ("EQ_EXCLUSIVE", "EQ_PLUS_OTHER") for o in same_elsewhere):
        return "SERIES_DIFFERENCE_SAME_ISIN"
    if cls == "BE_PLUS_OTHER":
        return "BE_PLUS_OTHER"
    if cls == "UNVERIFIED_OTHER_ONLY":
        return "NON_EQUITY_SERIES_ONLY_SAME_ISIN_ELSEWHERE" if same_elsewhere else "NON_EQUITY_SERIES_ONLY"
    if cls == "ABSENT":
        observed = {i for o in elsewhere.values() for i in o["isins"]}
        return "ABSENT_IN_PAIR_SAME_ISIN_ELSEWHERE" if len(observed) == 1 else "ABSENT_IN_PAIR_UNRESOLVED"
    return "UNRESOLVED"


def run(bhav_dir: str, constituent_dir: str, out_dir: str, manifest_path: str) -> dict:
    # 1. Derived inputs must match the parse-run manifest before anything is compared.
    monthly_rows, rows = verify_parse_manifest(constituent_dir)
    monthly = {r["month"]: r for r in monthly_rows}
    symbols_by_month: dict[str, list[str]] = defaultdict(list)
    for r in rows:
        symbols_by_month[r["month"]].append(r["symbol"])

    manifest = {}
    with open(manifest_path, encoding="utf-8") as fh:
        for line in fh:
            if line.strip() and not line.startswith("#"):
                parts = line.split(None, 2)
                manifest[parts[2].strip()] = parts[0]

    # 2. Archives: pinned digest, MANIFEST digest, strict structural read.
    archive_index: dict[str, dict] = {}
    for name, (adate, pinned_sha, pinned_rows) in ARCHIVES.items():
        with open(os.path.join(bhav_dir, name), "rb") as fh:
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
        other_status = Counter()
        for sym in symbols_by_month[month]:
            rec = classify(sym, archive_index[name])
            counts[rec["class"]] += 1
            for s in rec["other_isin_status"]:
                other_status[s] += 1
            per_constituent.append({"archive": name, "month": month, "symbol": sym, "relation": rel, **rec})
            elsewhere = {n: classify(sym, archive_index[n]) for n in ARCHIVES if n != name}
            if rec["class"] != "EQ_EXCLUSIVE":
                trace.append({"archive": name, "symbol": sym, "pair_class": rec["class"],
                              "label": trace_label(rec, elsewhere)})
        pair_summary.append({"archive": name, "pdf_month": month, "relation": rel,
                             "pdf_rows": len(symbols_by_month[month]),
                             **{c: counts.get(c, 0) for c in CLASSES},
                             **{s: other_status.get(s, 0) for s in OTHER_ISIN_STATUS}})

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
        assert_git_ignored(argv[2])
        result = run(argv[0], argv[1], argv[2], argv[3])
    except (CheckError, ValidationError, GuardError) as exc:
        print(f"FAILED: {exc}", file=sys.stderr)
        return 1
    for pr in result["pairs"]:
        print({k: pr[k] for k in ("archive", "pdf_month", "relation", "pdf_rows", *CLASSES, *OTHER_ISIN_STATUS)})
    print("trace labels:", result["trace_labels"])
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
