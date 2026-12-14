"""Strict extraction and validation of the staged NIFTY 500 constituent PDFs (OM-27).

Two steps, both local and read-only with respect to the source PDFs:

  extract  runs Poppler ``pdftotext -table`` on each PDF and records the Poppler version,
           the command and the SHA-256 of the PDF and of the text output.
  parse    validates the 72-month manifest, the PDF digests (against data/nse-historical/
           MANIFEST.txt), strict UTF-8, the header date (must match the file-name month), the
           rows (symbol, close, market cap, weight) and the weight total. Any failure stops the
           run with a non-zero exit. Row-level output is written to the git-ignored output folder;
           the summary printed to stdout contains no symbols.

Row counts of 500 or 501 are recorded as observed counts, not certified index sizes.
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import hashlib
import json
import os
import re
import subprocess
import sys
from decimal import Decimal, InvalidOperation

MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
MONTH_NAMES = [
    "January", "February", "March", "April", "May", "June", "July", "August", "September",
    "October", "November", "December",
]
FILE_RE = re.compile(r"^(cnx500|nifty500|NIFTY_500)_([A-Z][a-z]{2})(\d{4})\.pdf$")
HEADER_DATE_RE = re.compile(
    r"^\s*(January|February|March|April|May|June|July|August|September|October|November|"
    r"December) (\d{1,2}), (\d{4})\s*$"
)
# symbol, security name (may include the industry text), close, market cap, weight
ROW_RE = re.compile(
    r"^\s*([A-Z0-9][A-Z0-9&.\-]*)\s+(.+?)\s+(\d[\d,]*(?:\.\d+)?)\s+(\d[\d,]*)\s+(\d+\.\d+)\s*$"
)
ALLOWED_ROW_COUNTS = (500, 501)
WEIGHT_SUM_TOLERANCE = Decimal("0.5")  # rounding sanity bound for 2-dp weights, not certification


class ValidationError(Exception):
    """Raised for any structural failure; the run must not produce output for that input."""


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
    """Exactly one PDF per month, Jan 2014 to Dec 2019, and nothing else."""
    by_month: dict[tuple[int, int], str] = {}
    for name in sorted(pdf_names):
        _, year, month = parse_file_name(name)
        if (year, month) in by_month:
            raise ValidationError(f"duplicate month {year}-{month:02d}: {by_month[(year, month)]}, {name}")
        by_month[(year, month)] = name
    missing = [ym for ym in expected_months() if ym not in by_month]
    extra = [ym for ym in by_month if ym not in set(expected_months())]
    if missing:
        raise ValidationError(f"missing months: {missing}")
    if extra:
        raise ValidationError(f"out-of-scope months: {extra}")
    if len(by_month) != 72:
        raise ValidationError(f"expected 72 PDFs, found {len(by_month)}")
    return by_month


def load_manifest(path: str) -> dict[str, tuple[str, int]]:
    """relative path -> (sha256, bytes) from data/nse-historical/MANIFEST.txt."""
    out: dict[str, tuple[str, int]] = {}
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            if not line.strip() or line.startswith("#"):
                continue
            parts = line.split(None, 2)
            if len(parts) != 3:
                raise ValidationError(f"malformed manifest line: {line.rstrip()}")
            sha, size, rel = parts
            rel = rel.strip()
            if rel in out:
                raise ValidationError(f"duplicate manifest entry: {rel}")
            out[rel] = (sha, int(size))
    return out


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def decode_strict(data: bytes, label: str) -> str:
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise ValidationError(f"{label}: text is not valid UTF-8 ({exc})") from exc


def parse_text(text: str, year: int, month: int, label: str) -> dict:
    """Validate one month's text. Returns header date and rows (no I/O)."""
    # The as-of date repeats on each page; every occurrence must agree (consistent header).
    found = set()
    for line in text.splitlines():
        h = HEADER_DATE_RE.match(line)
        if h:
            try:
                found.add(dt.datetime.strptime(
                    f"{h.group(1)} {int(h.group(2))} {h.group(3)}", "%B %d %Y").date())
            except ValueError as exc:
                raise ValidationError(f"{label}: invalid header date: {exc}") from exc
    if not found:
        raise ValidationError(f"{label}: no header date")
    if len(found) != 1:
        raise ValidationError(f"{label}: inconsistent header dates {sorted(found)}")
    header_date = found.pop()
    if (header_date.year, header_date.month) != (year, month):
        raise ValidationError(f"{label}: header date {header_date} is not in {year}-{month:02d}")

    rows, suspects = [], []
    for lineno, line in enumerate(text.splitlines(), start=1):
        if not line.strip() or HEADER_DATE_RE.match(line):
            continue
        m = ROW_RE.match(line)
        if m:
            symbol, _name, close_s, mcap_s, weight_s = m.groups()
            try:
                close = Decimal(close_s.replace(",", ""))
                weight = Decimal(weight_s)
            except InvalidOperation as exc:
                raise ValidationError(f"{label}:{lineno}: non-numeric value") from exc
            mcap = int(mcap_s.replace(",", ""))
            # weights are rounded to 2 dp, so 0.00 is a valid (rounded) value
            if close <= 0 or mcap <= 0 or not (Decimal(0) <= weight <= Decimal(100)):
                raise ValidationError(f"{label}:{lineno}: value out of range")
            rows.append({"line": lineno, "symbol": symbol, "close": close_s,
                         "mcap": mcap_s, "weight": weight_s})
        elif re.search(r"\d+\.\d+\s*$", line) and re.match(r"^\s*[A-Z0-9&.\-]+\s+\S", line):
            suspects.append(lineno)
    if suspects:
        raise ValidationError(f"{label}: {len(suspects)} unmatched data-like lines, e.g. {suspects[:5]}")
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
    return {"header_date": header_date, "rows": rows, "weight_total": total}


def run_extract(pdf_dir: str, out_dir: str) -> dict:
    os.makedirs(out_dir, exist_ok=True)
    names = [n for n in os.listdir(pdf_dir) if n.lower().endswith(".pdf")]
    check_manifest_months(names)
    v = subprocess.run(["pdftotext", "-v"], capture_output=True, text=True)
    version = (v.stdout + v.stderr).strip()
    records = {}
    for name in sorted(names):
        pdf = os.path.join(pdf_dir, name)
        txt = os.path.join(out_dir, name[:-4] + ".txt")
        subprocess.run(["pdftotext", "-table", pdf, txt], check=True)
        with open(pdf, "rb") as fh:
            pdf_sha = sha256_bytes(fh.read())
        with open(txt, "rb") as fh:
            txt_sha = sha256_bytes(fh.read())
        records[name] = {"pdf_sha256": pdf_sha, "text_sha256": txt_sha,
                         "command": f"pdftotext -table <pdf> <text>"}
    meta = {"poppler": version, "files": records}
    with open(os.path.join(out_dir, "extraction.json"), "w", encoding="utf-8") as fh:
        json.dump(meta, fh, indent=1, sort_keys=True)
    return meta


def run_parse(pdf_dir: str, text_dir: str, manifest_path: str, out_dir: str) -> list[dict]:
    os.makedirs(out_dir, exist_ok=True)
    pdf_names = [n for n in os.listdir(pdf_dir) if n.lower().endswith(".pdf")]
    by_month = check_manifest_months(pdf_names)
    manifest = load_manifest(manifest_path)
    extraction_path = os.path.join(text_dir, "extraction.json")
    if not os.path.exists(extraction_path):
        raise ValidationError("missing extraction.json; run the extract step first")
    with open(extraction_path, encoding="utf-8") as fh:
        extraction = json.load(fh)
    summary, all_rows = [], []
    for (year, month) in expected_months():
        name = by_month[(year, month)]
        rel = f"constituents-2014-2019/{name}"
        with open(os.path.join(pdf_dir, name), "rb") as fh:
            pdf_bytes = fh.read()
        pdf_sha = sha256_bytes(pdf_bytes)
        if rel not in manifest:
            raise ValidationError(f"{name}: not in MANIFEST.txt")
        if manifest[rel] != (pdf_sha, len(pdf_bytes)):
            raise ValidationError(f"{name}: digest or size differs from MANIFEST.txt")
        rec = extraction.get("files", {}).get(name)
        if rec is None or rec["pdf_sha256"] != pdf_sha:
            raise ValidationError(f"{name}: extraction record missing or for a different PDF")
        with open(os.path.join(text_dir, name[:-4] + ".txt"), "rb") as fh:
            text_bytes = fh.read()
        if sha256_bytes(text_bytes) != rec["text_sha256"]:
            raise ValidationError(f"{name}: text output changed since extraction")
        parsed = parse_text(decode_strict(text_bytes, name), year, month, name)
        summary.append({"month": f"{year}-{month:02d}", "file": name,
                        "header_date": parsed["header_date"].isoformat(),
                        "rows": len(parsed["rows"]),
                        "weight_total": str(parsed["weight_total"]),
                        "pdf_sha256": pdf_sha})
        for r in parsed["rows"]:
            all_rows.append({"month": f"{year}-{month:02d}", "file": name, **r})
    with open(os.path.join(out_dir, "rows.jsonl"), "w", encoding="utf-8") as fh:
        for r in all_rows:
            fh.write(json.dumps(r, sort_keys=True) + "\n")
    with open(os.path.join(out_dir, "monthly-summary.csv"), "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=list(summary[0].keys()))
        w.writeheader()
        w.writerows(summary)
    return summary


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
        if args.cmd == "extract":
            meta = run_extract(args.pdf_dir, args.out_dir)
            print(f"extracted {len(meta['files'])} PDFs; {meta['poppler'].splitlines()[0]}")
            return 0
        summary = run_parse(args.pdf_dir, args.text_dir, args.manifest, args.out_dir)
    except ValidationError as exc:
        print(f"FAILED: {exc}", file=sys.stderr)
        return 1
    counts = {}
    for s in summary:
        counts[s["rows"]] = counts.get(s["rows"], 0) + 1
    print(f"parsed {len(summary)} months; observed row counts {dict(sorted(counts.items()))}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
