"""Strict extraction and validation of the staged NIFTY 500 constituent PDFs (OM-27).

  extract  runs the local pdftotext binary (-table) per PDF and records its path, version banner,
           command, and SHA-256 of each PDF and text output.
  parse    checks each PDF against data/nse-historical/MANIFEST.txt and its extraction record, reads
           the PDF's own page count, and validates every text page against a fixed layout:
             one title, one header date, one column header, one page number (equal to the page
             ordinal) and at least one row per page; non-row text limited to fixed strings, name
             lines wrapped directly under a row, and the disclaimer on the last page only.
           Any other line with a digit, and any other text, fails.
           Outputs are written only after every check passes, with a parse-run manifest binding them
           by SHA-256. These are local self-generated fingerprints, not independent provenance and
           not cryptographic authenticity.

Row counts of 500 or 501 are observed counts, not certified index sizes.
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
from collections import Counter
from decimal import Decimal

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # isolated mode (-I) omits it
from om27_guard import GuardError, assert_git_ignored, assert_safe_file  # noqa: E402

MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
MONTH_NAMES = [
    "January", "February", "March", "April", "May", "June", "July", "August", "September",
    "October", "November", "December",
]
FILE_RE = re.compile(r"^(cnx500|nifty500|NIFTY_500)_([A-Z][a-z]{2})(\d{4})\.pdf$")
HEADER_DATE_RE = re.compile(r"^\s*(" + "|".join(MONTH_NAMES) + r") (\d{1,2}), (\d{4})\s*$")
TITLE_RE = re.compile(r"^\s*Constituents of (NIFTY|Nifty|CNX) 500\s*$")
PAGE_NUMBER_RE = re.compile(r"^\s*(\d{1,3})\s*$")
COLUMN_HEADER = "Symbol Security Name Industry Close Price Index Mcap Weightage"
UNITS_RE = re.compile(r"^\s*\(Rs\. Crores\)\s+\(%\)\s*$")
DISCLAIMER_START_RE = re.compile(r"^\s*Disclaimer:")
NAME_TEXT_RE = re.compile(r"^\s*[A-Za-z(][A-Za-z .,&()'\-/]*$")
SYMBOL_GAP_RE = re.compile(r"^\s*[A-Z0-9&.\-]+\s{2,}")  # a symbol-like token followed by a column gap
# symbol, security name, close (2 dp), market cap (integer), weight (2 dp)
ROW_RE = re.compile(
    r"^\s*([A-Z0-9][A-Z0-9&.\-]*)\s+(.+?)\s+(\d[\d,]*\.\d{2})\s+(\d[\d,]*)\s+(\d+\.\d{2})\s*$"
)
PDF_PAGE_RE = re.compile(rb"/Type\s*/Page(?![A-Za-z])")
ALLOWED_ROW_COUNTS = (500, 501)
WEIGHT_SUM_TOLERANCE = Decimal("0.5")  # chosen sanity bound for 2-dp weights; not a completeness proof
PROVENANCE = ("local self-generated SHA-256 fingerprints; not independent provenance and not "
              "cryptographic authenticity")
SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))


class ValidationError(Exception):
    """Any structural failure. No outputs are published for that input."""


def expected_months() -> list[tuple[int, int]]:
    return [(y, m) for y in range(2014, 2020) for m in range(1, 13)]


def parse_file_name(name: str) -> tuple[str, int, int]:
    m = FILE_RE.match(name)
    if not m:
        raise ValidationError(f"unexpected file name: {name}")
    family, mon, year = m.group(1), m.group(2), int(m.group(3))
    if mon not in MONTHS:
        raise ValidationError(f"unknown month in file name: {name}")
    return family, year, MONTHS.index(mon) + 1


def check_manifest_months(pdf_names: list[str]) -> dict[tuple[int, int], str]:
    by_month: dict[tuple[int, int], str] = {}
    for name in sorted(pdf_names):
        _, year, month = parse_file_name(name)
        if (year, month) in by_month:
            raise ValidationError(f"duplicate month {year}-{month:02d}: {by_month[(year, month)]}, {name}")
        by_month[(year, month)] = name
    expected = set(expected_months())
    missing = sorted(expected - set(by_month))
    extra = sorted(set(by_month) - expected)
    if missing:
        raise ValidationError(f"missing months: {missing}")
    if extra:
        raise ValidationError(f"out-of-scope months: {extra}")
    if len(by_month) != 72:
        raise ValidationError(f"expected 72 PDFs, found {len(by_month)}")
    return by_month


def load_manifest(path: str) -> dict[str, tuple[str, int]]:
    """Shared loader: rejects duplicate relpaths; returns relpath -> (sha256, size)."""
    out: dict[str, tuple[str, int]] = {}
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            if not line.strip() or line.startswith("#"):
                continue
            parts = line.split(None, 2)
            if len(parts) != 3:
                raise ValidationError(f"malformed manifest line: {line.rstrip()}")
            sha, size, rel = parts[0], parts[1], parts[2].strip()
            if rel in out:
                raise ValidationError(f"duplicate manifest entry: {rel}")
            out[rel] = (sha, int(size))
    return out


def bind_to_staging(summary: list[dict], staging: dict[str, tuple[str, int]]) -> None:
    """Every derived PDF digest must equal the staging manifest entry for that exact PDF."""
    expected = {f"constituents-2014-2019/{s['file']}": s["pdf_sha256"] for s in summary}
    for rel, sha in expected.items():
        if rel not in staging:
            raise ValidationError(f"{rel} is not in the staging MANIFEST.txt")
        if staging[rel][0] != sha:
            raise ValidationError(f"{rel}: derived PDF digest differs from the staging MANIFEST.txt")
    extra = [r for r in staging if r.startswith("constituents-2014-2019/") and r not in expected]
    if extra or len(expected) != 72:
        raise ValidationError(f"staging manifest lists PDFs outside the derived set: {extra[:3]}")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: str) -> str:
    with open(path, "rb") as fh:
        return sha256_bytes(fh.read())


def decode_strict(data: bytes, label: str) -> str:
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise ValidationError(f"{label}: text is not valid UTF-8 ({exc})") from exc


def pdf_page_count(data: bytes, label: str) -> int:
    """Page count from the PDF's own page objects; fails closed if none are found."""
    count = len(PDF_PAGE_RE.findall(data))
    if count == 0:
        raise ValidationError(f"{label}: no page objects found in the PDF")
    return count


def parse_text(text: str, year: int, month: int, label: str, expected_pages: int) -> dict:
    """Validate one month's text page by page against the fixed layout. Pure: no I/O."""
    pages = text.split("\f")
    if pages and not pages[-1].strip():
        pages = pages[:-1]  # the empty element after the final form feed is not a page
    if len(pages) != expected_pages:
        raise ValidationError(f"{label}: {len(pages)} text pages, PDF has {expected_pages}")
    header_dates: set[dt.date] = set()
    rows: list[dict] = []
    for page_no, page in enumerate(pages, start=1):
        if not page.strip():
            raise ValidationError(f"{label} p{page_no}: blank page")
        final = page_no == len(pages)
        kinds: Counter = Counter()
        page_dates: list[dt.date] = []
        page_rows = 0
        last = None  # kind of the previous content line: row, cont, page, disclaimer or None
        for line_no, line in enumerate(page.splitlines(), start=1):
            where = f"{label} p{page_no}:{line_no}"
            if not line.strip():
                continue
            h = HEADER_DATE_RE.match(line)
            if h:
                try:
                    d = dt.datetime.strptime(f"{h.group(1)} {int(h.group(2))} {h.group(3)}", "%B %d %Y").date()
                except ValueError as exc:
                    raise ValidationError(f"{where}: invalid header date") from exc
                page_dates.append(d)
                kinds["header"] += 1
                last = None
                continue
            if TITLE_RE.match(line):
                kinds["title"] += 1
                last = None
                continue
            if " ".join(line.split()) == COLUMN_HEADER:
                kinds["column"] += 1
                last = None
                continue
            if UNITS_RE.match(line):
                last = None
                continue
            pn = PAGE_NUMBER_RE.match(line)
            if pn:
                if int(pn.group(1)) != page_no:
                    raise ValidationError(f"{where}: page number {pn.group(1)} is not {page_no}")
                kinds["page"] += 1
                last = "page"
                continue
            m = ROW_RE.match(line)
            if m:
                symbol, _name, close_s, mcap_s, weight_s = m.groups()
                close, weight, mcap = Decimal(close_s.replace(",", "")), Decimal(weight_s), int(mcap_s.replace(",", ""))
                if close <= 0 or mcap <= 0 or not (Decimal(0) <= weight <= Decimal(100)):
                    raise ValidationError(f"{where}: value out of range")
                rows.append({"page": page_no, "line": line_no, "symbol": symbol,
                             "close": close_s, "mcap": mcap_s, "weight": weight_s})
                page_rows += 1
                last = "row"
                continue
            if re.search(r"\d", line):
                raise ValidationError(f"{where}: unrecognised digit-bearing line")
            if DISCLAIMER_START_RE.match(line) or last == "disclaimer":
                if not final:
                    raise ValidationError(f"{where}: disclaimer text before the last page")
                last = "disclaimer"
                continue
            if last in ("row", "cont") and NAME_TEXT_RE.match(line) and not SYMBOL_GAP_RE.match(line):
                last = "cont"  # a wrapped security name under its row
                continue
            raise ValidationError(f"{where}: unrecognised text line")
        # Every page but the last carries its own page number; the last page carries the disclaimer.
        expected_numbers = 0 if final else 1
        for kind, want in (("header", 1), ("title", 1), ("column", 1), ("page", expected_numbers)):
            if kinds[kind] != want:
                raise ValidationError(f"{label} p{page_no}: expected {want} {kind} line(s), found {kinds[kind]}")
        if page_rows == 0:
            raise ValidationError(f"{label} p{page_no}: page has no rows")
        if len(page_dates) != 1:
            raise ValidationError(f"{label} p{page_no}: expected one header date")
        header_dates.update(page_dates)
    if len(header_dates) != 1:
        raise ValidationError(f"{label}: inconsistent header dates {sorted(header_dates)}")
    header_date = header_dates.pop()
    if (header_date.year, header_date.month) != (year, month):
        raise ValidationError(f"{label}: header date {header_date} is not in {year}-{month:02d}")
    if not rows:
        raise ValidationError(f"{label}: no rows")
    symbols = [r["symbol"] for r in rows]
    dups = sorted({s for s in symbols if symbols.count(s) > 1})
    if dups:
        raise ValidationError(f"{label}: duplicate symbols {dups[:5]}")
    if len(rows) not in ALLOWED_ROW_COUNTS:
        raise ValidationError(f"{label}: {len(rows)} rows, outside observed range {ALLOWED_ROW_COUNTS}")
    total = sum(Decimal(r["weight"]) for r in rows)
    if abs(total - 100) > WEIGHT_SUM_TOLERANCE:
        raise ValidationError(f"{label}: weight total {total} outside 100 +/- {WEIGHT_SUM_TOLERANCE}")
    return {"header_date": header_date, "pages": len(pages), "rows": rows, "weight_total": total}


def find_pdftotext() -> str:
    path = shutil.which("pdftotext")
    if path is None:
        raise ValidationError("pdftotext not found on PATH")
    return path


def run_extract(pdf_dir: str, out_dir: str) -> dict:
    names = [n for n in os.listdir(pdf_dir) if n.lower().endswith(".pdf")]
    check_manifest_months(names)
    binary = find_pdftotext()
    banner = subprocess.run([binary, "-v"], capture_output=True, text=True, check=False)
    version = (banner.stdout + banner.stderr).strip().splitlines()
    os.makedirs(out_dir, exist_ok=True)
    records = {}
    for name in sorted(names):
        pdf = os.path.join(pdf_dir, name)
        txt = os.path.join(out_dir, name[:-4] + ".txt")
        assert_safe_file(txt, inputs=(pdf_dir,))
        subprocess.run([binary, "-table", pdf, txt], check=True)
        records[name] = {"pdf_sha256": sha256_file(pdf), "text_sha256": sha256_file(txt)}
    meta = {"pdftotext_path": binary, "pdftotext_banner": version[0] if version else "",
            "command": "pdftotext -table <pdf> <text>", "files": records}
    ext = os.path.join(out_dir, "extraction.json")
    assert_safe_file(ext, inputs=(pdf_dir,))
    with open(ext, "w", encoding="utf-8") as fh:
        json.dump(meta, fh, indent=1, sort_keys=True)
    return meta


def run_parse(pdf_dir: str, text_dir: str, manifest_path: str, out_dir: str) -> dict:
    os.makedirs(out_dir, exist_ok=True)
    inputs = (pdf_dir, text_dir)
    manifest_out = os.path.join(out_dir, "parse-manifest.json")
    assert_safe_file(manifest_out, inputs)
    if os.path.exists(manifest_out):
        os.remove(manifest_out)  # a failed rerun must not leave a stale success behind
    pdf_names = [n for n in os.listdir(pdf_dir) if n.lower().endswith(".pdf")]
    by_month = check_manifest_months(pdf_names)
    manifest = load_manifest(manifest_path)
    ext_path = os.path.join(text_dir, "extraction.json")
    if not os.path.exists(ext_path):
        raise ValidationError("missing extraction.json; run the extract step first")
    with open(ext_path, encoding="utf-8") as fh:
        extraction = json.load(fh)
    summary, all_rows, pdf_hashes = [], [], {}
    for (year, month) in expected_months():
        name = by_month[(year, month)]
        rel = f"constituents-2014-2019/{name}"
        with open(os.path.join(pdf_dir, name), "rb") as fh:
            pdf_bytes = fh.read()
        pdf_sha = sha256_bytes(pdf_bytes)
        if rel not in manifest or manifest[rel] != (pdf_sha, len(pdf_bytes)):
            raise ValidationError(f"{name}: digest or size differs from MANIFEST.txt")
        rec = extraction.get("files", {}).get(name)
        if rec is None or rec["pdf_sha256"] != pdf_sha:
            raise ValidationError(f"{name}: extraction record missing or for a different PDF")
        with open(os.path.join(text_dir, name[:-4] + ".txt"), "rb") as fh:
            text_bytes = fh.read()
        if sha256_bytes(text_bytes) != rec["text_sha256"]:
            raise ValidationError(f"{name}: text output changed since extraction")
        parsed = parse_text(decode_strict(text_bytes, name), year, month, name,
                            expected_pages=pdf_page_count(pdf_bytes, name))
        month_key = f"{year}-{month:02d}"
        summary.append({"month": month_key, "file": name, "header_date": parsed["header_date"].isoformat(),
                        "pages": parsed["pages"], "rows": len(parsed["rows"]),
                        "weight_total": str(parsed["weight_total"]), "pdf_sha256": pdf_sha,
                        "text_sha256": rec["text_sha256"]})
        pdf_hashes[name] = pdf_sha
        for r in parsed["rows"]:
            all_rows.append({"month": month_key, "file": name, **r})

    # Everything validated: write temp files, then replace.
    rows_path = os.path.join(out_dir, "rows.jsonl")
    summary_path = os.path.join(out_dir, "monthly-summary.csv")
    for dest in (rows_path, rows_path + ".tmp", summary_path, summary_path + ".tmp"):
        assert_safe_file(dest, inputs)
    with open(rows_path + ".tmp", "w", encoding="utf-8") as fh:
        for r in all_rows:
            fh.write(json.dumps(r, sort_keys=True) + "\n")
    with open(summary_path + ".tmp", "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=list(summary[0].keys()))
        w.writeheader()
        w.writerows(summary)
    run_manifest = {
        "provenance": PROVENANCE,
        "parser_sha256": sha256_file(os.path.abspath(__file__)),
        "extraction_sha256": sha256_file(ext_path),
        "pdf_sha256": pdf_hashes,
        "rows_sha256": sha256_file(rows_path + ".tmp"),
        "summary_sha256": sha256_file(summary_path + ".tmp"),
        "months": [s["month"] for s in summary],
        "rows_per_month": {s["month"]: s["rows"] for s in summary},
        "total_rows": len(all_rows),
    }
    os.replace(rows_path + ".tmp", rows_path)
    os.replace(summary_path + ".tmp", summary_path)
    with open(manifest_out, "w", encoding="utf-8") as fh:
        json.dump(run_manifest, fh, indent=1, sort_keys=True)
    return run_manifest


def verify_parse_manifest(out_dir: str) -> tuple[list[dict], list[dict]]:
    """Recompute and check every derived file against parse-manifest.json. Returns (summary, rows)."""
    mpath = os.path.join(out_dir, "parse-manifest.json")
    if not os.path.exists(mpath):
        raise ValidationError("parse-manifest.json missing; run parse first")
    with open(mpath, encoding="utf-8") as fh:
        man = json.load(fh)
    rows_path = os.path.join(out_dir, "rows.jsonl")
    summary_path = os.path.join(out_dir, "monthly-summary.csv")
    if sha256_file(rows_path) != man["rows_sha256"]:
        raise ValidationError("rows.jsonl does not match the parse-run manifest")
    if sha256_file(summary_path) != man["summary_sha256"]:
        raise ValidationError("monthly-summary.csv does not match the parse-run manifest")
    with open(summary_path, encoding="utf-8") as fh:
        summary = list(csv.DictReader(fh))
    with open(rows_path, encoding="utf-8") as fh:
        rows = [json.loads(line) for line in fh if line.strip()]
    expected = [f"{y}-{m:02d}" for y, m in expected_months()]
    if [s["month"] for s in summary] != expected or man["months"] != expected:
        raise ValidationError("summary months are not exactly Jan 2014 to Dec 2019, once each")
    for s in summary:
        _, y, m = parse_file_name(s["file"])
        if f"{y}-{m:02d}" != s["month"]:
            raise ValidationError(f"summary file {s['file']} does not match month {s['month']}")
        hd = dt.date.fromisoformat(s["header_date"])
        if (hd.year, hd.month) != (y, m):
            raise ValidationError(f"summary header date {hd} does not match {s['month']}")
        if man["pdf_sha256"].get(s["file"]) != s["pdf_sha256"]:
            raise ValidationError(f"PDF digest for {s['file']} does not match the parse-run manifest")
    file_for_month = {s["month"]: s["file"] for s in summary}
    pages_for_month = {s["month"]: int(s["pages"]) for s in summary}
    per_month: Counter = Counter()
    seen_keys, seen_symbols = set(), set()
    for r in rows:
        if r["month"] not in file_for_month:
            raise ValidationError("row outside the manifest months")
        if r["file"] != file_for_month[r["month"]]:
            raise ValidationError(f"row lineage: {r['month']} row names a different PDF")
        if not (1 <= int(r["page"]) <= pages_for_month[r["month"]]) or int(r["line"]) < 1:
            raise ValidationError(f"row position outside the PDF for {r['month']}")
        key = (r["month"], r["page"], r["line"])
        if key in seen_keys:
            raise ValidationError("duplicate row position")
        seen_keys.add(key)
        if (r["month"], r["symbol"]) in seen_symbols:
            raise ValidationError("duplicate symbol within a month")
        seen_symbols.add((r["month"], r["symbol"]))
        per_month[r["month"]] += 1
    for s in summary:
        count = per_month.get(s["month"], 0)
        if count != int(s["rows"]) or int(s["rows"]) != man["rows_per_month"][s["month"]]:
            raise ValidationError(f"row count for {s['month']} does not match the manifest")
        if int(s["rows"]) not in ALLOWED_ROW_COUNTS:
            raise ValidationError(f"row count for {s['month']} outside observed range")
    if len(rows) != man["total_rows"]:
        raise ValidationError("total row count does not match the manifest")
    return summary, rows


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    e = sub.add_parser("extract")
    e.add_argument("--pdf-dir", required=True)
    e.add_argument("--out-dir", required=True)
    p = sub.add_parser("parse")
    p.add_argument("--pdf-dir", required=True)
    p.add_argument("--text-dir", required=True)
    p.add_argument("--manifest", required=True)
    p.add_argument("--out-dir", required=True)
    args = ap.parse_args(argv)
    try:
        assert_git_ignored(args.out_dir)
        if args.cmd == "extract":
            meta = run_extract(args.pdf_dir, args.out_dir)
            print(f"extracted {len(meta['files'])} PDFs; {meta['pdftotext_banner']}")
            return 0
        man = run_parse(args.pdf_dir, args.text_dir, args.manifest, args.out_dir)
    except (ValidationError, GuardError) as exc:
        print(f"FAILED: {exc}", file=sys.stderr)
        return 1
    print(f"parsed {len(man['months'])} months; {man['total_rows']} rows; observed counts "
          f"{sorted(set(man['rows_per_month'].values()))}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
