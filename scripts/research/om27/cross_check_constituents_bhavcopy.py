"""Series-aware cross-check of constituent PDFs against the four pinned bhavcopy archives (OM-27).

Order of checks (each failure stops the run and removes this script's earlier outputs):
  1. The derived bundle verifies against its parse-run manifest (row lineage, summary file and header
     month, page bounds, counts).
  2. Every derived PDF digest equals the staging MANIFEST.txt entry for that exact PDF (shared
     duplicate-rejecting loader). These are local self-generated fingerprints, not independent
     provenance.
  3. Each archive matches its pinned digest (OM-27 10728) and MANIFEST.txt, then passes a strict read:
     one CSV member, exact header, documented width with an empty terminal field, no blank SYMBOL or
     SERIES, a well-formed ISIN when present, TIMESTAMP equal to the archive date, csv strict mode.

Classes per constituent-pair (relevant rows are EQ if any exist, otherwise BE, otherwise other series):
  EQ_EXCLUSIVE, EQ_PLUS_OTHER (other-series ISIN status reported), BE_ONLY, BE_PLUS_OTHER,
  UNVERIFIED_OTHER_ONLY (non-equity or unverified series; not an equity identity observation),
  ABSENT, MISSING_IDENTITY, AMBIGUOUS_IDENTITY.
Other-series presence is never EQ tradability or membership certification.
Row-level output stays in git-ignored local folders; stdout and committed notes hold counts only.
"""

from __future__ import annotations

import csv
import datetime as dt
import io
import json
import os
import re
import sys
import zipfile
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # isolated mode (-I) omits it
from om27_guard import GuardError, assert_git_ignored, assert_safe_file  # noqa: E402
from parse_constituent_tables import (  # noqa: E402
    PROVENANCE, ValidationError, bind_to_staging, load_manifest, sha256_bytes, sha256_file,
    verify_parse_manifest,
)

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
OUTPUTS = ("per_constituent.jsonl", "trace.jsonl", "cross-check-manifest.json")


class CheckError(Exception):
    pass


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


def clear_outputs(out_dir: str) -> None:
    for name in OUTPUTS:
        path = os.path.join(out_dir, name)
        if os.path.lexists(path):
            os.remove(path)  # removes a link itself, never its target


def run(bhav_dir: str, constituent_dir: str, out_dir: str, manifest_path: str) -> dict:
    inputs = (bhav_dir, constituent_dir)
    for name in OUTPUTS:
        assert_safe_file(os.path.join(out_dir, name), inputs)
    clear_outputs(out_dir)  # a failed run must not leave an earlier success behind
    try:
        return _run(bhav_dir, constituent_dir, out_dir, manifest_path)
    except BaseException:
        clear_outputs(out_dir)
        raise


def _run(bhav_dir: str, constituent_dir: str, out_dir: str, manifest_path: str) -> dict:
    inputs = (bhav_dir, constituent_dir)
    # 1-2. Derived bundle, then binding to the staging manifest.
    summary, rows = verify_parse_manifest(constituent_dir)
    parse_manifest_sha = sha256_file(os.path.join(constituent_dir, "parse-manifest.json"))
    staging = load_manifest(manifest_path)
    bind_to_staging(summary, staging)
    monthly = {s["month"]: s for s in summary}
    symbols_by_month: dict[str, list[str]] = defaultdict(list)
    for r in rows:
        symbols_by_month[r["month"]].append(r["symbol"])

    # 3. Archives: pinned digest, staging digest, strict structural read.
    archive_index: dict[str, dict] = {}
    archive_digests: dict[str, str] = {}
    for name, (adate, pinned_sha, pinned_rows) in ARCHIVES.items():
        with open(os.path.join(bhav_dir, name), "rb") as fh:
            data = fh.read()
        if sha256_bytes(data) != pinned_sha:
            raise CheckError(f"{name}: digest differs from pinned OM-27 10728 value")
        rel = f"bhavcopy-samples/{name}"
        if rel not in staging or staging[rel][0] != pinned_sha:
            raise CheckError(f"{name}: digest differs from MANIFEST.txt")
        archive_digests[name] = pinned_sha
        archive_index[name] = index_by_symbol(parse_archive(data, adate, pinned_rows, name))

    per_constituent, pair_summary, trace = [], [], []
    for name, (adate, _, _) in sorted(ARCHIVES.items(), key=lambda kv: kv[1][0]):
        month = f"{adate.year}-{adate.month:02d}"
        pdf = monthly.get(month)
        if pdf is None:
            raise CheckError(f"{name}: no constituent PDF for {month}")
        rel = contemporaneity(dt.date.fromisoformat(pdf["header_date"]), adate)
        counts: Counter = Counter()
        other_status: Counter = Counter()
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

    # Publish: temp files, then replace, then the completion manifest last.
    per_path = os.path.join(out_dir, "per_constituent.jsonl")
    trace_path = os.path.join(out_dir, "trace.jsonl")
    man_path = os.path.join(out_dir, "cross-check-manifest.json")
    os.makedirs(out_dir, exist_ok=True)
    for dest in (per_path, trace_path):
        assert_safe_file(dest + ".tmp", inputs)
    with open(per_path + ".tmp", "w", encoding="utf-8") as fh:
        for r in per_constituent:
            fh.write(json.dumps(r, sort_keys=True) + "\n")
    with open(trace_path + ".tmp", "w", encoding="utf-8") as fh:
        for t in trace:
            fh.write(json.dumps(t, sort_keys=True) + "\n")
    os.replace(per_path + ".tmp", per_path)
    os.replace(trace_path + ".tmp", trace_path)
    completion = {
        "provenance": PROVENANCE,
        "parse_manifest_sha256": parse_manifest_sha,
        "staging_manifest_sha256": sha256_file(manifest_path),
        "archive_sha256": archive_digests,
        "output_sha256": {"per_constituent.jsonl": sha256_file(per_path),
                          "trace.jsonl": sha256_file(trace_path)},
        "pairs": [{k: p[k] for k in ("archive", "pdf_month", "relation", "pdf_rows")} for p in pair_summary],
    }
    assert_safe_file(man_path + ".tmp", inputs)
    with open(man_path + ".tmp", "w", encoding="utf-8") as fh:
        json.dump(completion, fh, indent=1, sort_keys=True)
    os.replace(man_path + ".tmp", man_path)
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
