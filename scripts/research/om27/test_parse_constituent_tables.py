"""Synthetic regression tests for the constituent parser and its derived-file checks (no market data)."""

import hashlib
import json
import os
import shutil
import tempfile
import unittest
from decimal import Decimal

import parse_constituent_tables as p
from om27_guard import GuardError, assert_git_ignored

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
MONTH_NAME = "April 30, 2018"
TITLE = "Constituents of NIFTY 500"
COLUMNS = "Symbol  Security Name  Industry  Close Price  Index Mcap  Weightage"


def rows_text(start, n, weight="0.20"):
    return "\n".join(
        f"SYM{i:04d}   Name {i} Ltd.   SERVICES   100.00   1000   {weight}" for i in range(start, start + n)
    )


def page(rows, page_no=None, date=MONTH_NAME, title=TITLE):
    lines = [title, "", date, "", COLUMNS, ""]
    lines.append(rows)
    if page_no is not None:
        lines.append(str(page_no))
    return "\n".join(lines) + "\n"


def doc(n=500, date=MONTH_NAME, weight="0.20", split=None):
    if split is None:
        return page(rows_text(0, n, weight), date=date)
    a, b = split
    return page(rows_text(0, a, weight), date=date) + "\f" + page(rows_text(a, b, weight), page_no=2, date=date)


class ParseTextTests(unittest.TestCase):
    def test_valid_500_and_501_rows_pass_single_and_two_pages(self):
        for n in (500, 501):
            res = p.parse_text(doc(n), 2018, 4, "ok")
            self.assertEqual(len(res["rows"]), n)
            self.assertEqual(res["pages"], 1)
        res = p.parse_text(doc(500, split=(250, 250)), 2018, 4, "two")
        self.assertEqual((res["pages"], len(res["rows"])), (2, 500))
        self.assertEqual(res["rows"][-1]["page"], 2)

    def test_empty_text_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text("", 2018, 4, "empty")

    def test_wrong_month_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(doc(date="May 31, 2018"), 2018, 4, "wrong")

    def test_inconsistent_header_dates_fail(self):
        bad = page(rows_text(0, 250)) + "\f" + page(rows_text(250, 250, "0.20"), page_no=2, date="April 29, 2018")
        with self.assertRaises(p.ValidationError):
            p.parse_text(bad, 2018, 4, "mixed")

    def test_page_without_header_fails(self):
        bad = page(rows_text(0, 250)) + "\f" + "\n".join([TITLE, "", rows_text(250, 250), "2"]) + "\n"
        with self.assertRaises(p.ValidationError):
            p.parse_text(bad, 2018, 4, "no-header")

    def test_page_with_two_headers_fails(self):
        bad = page(rows_text(0, 500), date=MONTH_NAME) + "\n" + MONTH_NAME + "\n"
        with self.assertRaises(p.ValidationError):
            p.parse_text(bad, 2018, 4, "two-headers")

    def test_page_number_out_of_order_fails(self):
        bad = page(rows_text(0, 250)) + "\f" + page(rows_text(250, 250), page_no=5)
        with self.assertRaises(p.ValidationError):
            p.parse_text(bad, 2018, 4, "page-no")

    def test_unrecognised_digit_line_fails(self):
        bad = doc(500) + "\nSome note 12 units\n"
        with self.assertRaises(p.ValidationError):
            p.parse_text(bad, 2018, 4, "digits")

    def test_malformed_row_ending_without_two_decimals_fails(self):
        bad = doc(500).replace("0.20", "0.2", 1)
        with self.assertRaises(p.ValidationError):
            p.parse_text(bad, 2018, 4, "one-dp")

    def test_duplicate_symbol_fails(self):
        bad = doc(500) + "SYM0001   Other   SERVICES   1.00   10   0.10\n"
        with self.assertRaises(p.ValidationError):
            p.parse_text(bad, 2018, 4, "dup")

    def test_out_of_range_weights_fail(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(doc(500, weight="150.00"), 2018, 4, "big")

    def test_zero_rounded_weight_is_accepted(self):
        sample = doc(500).replace("0.20", "0.00", 1)
        self.assertEqual(len(p.parse_text(sample, 2018, 4, "zero")["rows"]), 500)

    def test_row_count_outside_observed_range_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(doc(499), 2018, 4, "short")

    def test_weight_total_outside_tolerance_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(doc(500, weight="0.10"), 2018, 4, "sum")

    def test_non_utf8_bytes_fail(self):
        with self.assertRaises(p.ValidationError):
            p.decode_strict(b"\xff\xfe\x00bad", "bytes")


class ManifestMonthTests(unittest.TestCase):
    def names(self, skip=(), extra=()):
        out = [f"NIFTY_500_{p.MONTHS[m - 1]}{y}.pdf" for y, m in p.expected_months() if (y, m) not in skip]
        return out + list(extra)

    def test_full_72_month_manifest_passes(self):
        self.assertEqual(len(p.check_manifest_months(self.names())), 72)

    def test_missing_month_fails(self):
        with self.assertRaises(p.ValidationError):
            p.check_manifest_months(self.names(skip=[(2016, 3)]))

    def test_duplicate_month_fails(self):
        with self.assertRaises(p.ValidationError):
            p.check_manifest_months(self.names(extra=["cnx500_Jan2014.pdf"]))

    def test_out_of_scope_month_fails(self):
        with self.assertRaises(p.ValidationError):
            p.check_manifest_months(self.names(extra=["NIFTY_500_Jan2020.pdf"]))

    def test_unexpected_file_name_fails(self):
        with self.assertRaises(p.ValidationError):
            p.check_manifest_months(self.names(extra=["notes.pdf"]))

    def test_manifest_duplicate_entry_fails(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "m.txt")
            with open(path, "w", encoding="utf-8") as fh:
                fh.write("a" * 64 + "  10  x/a.pdf\n" + "b" * 64 + "  11  x/a.pdf\n")
            with self.assertRaises(p.ValidationError):
                p.load_manifest(path)


class EndToEndTests(unittest.TestCase):
    """Synthetic 72-month run through run_parse, then tamper checks on the derived files."""

    def setUp(self):
        self.root = tempfile.mkdtemp(prefix="om27-test-")
        self.pdf_dir = os.path.join(self.root, "pdfs")
        self.text_dir = os.path.join(self.root, "text")
        self.out_dir = os.path.join(self.root, "parse")
        os.makedirs(self.pdf_dir)
        os.makedirs(self.text_dir)
        self.manifest = os.path.join(self.root, "MANIFEST.txt")
        lines, extraction = [], {"files": {}}
        for y, m in p.expected_months():
            name = f"NIFTY_500_{p.MONTHS[m - 1]}{y}.pdf"
            pdf = os.path.join(self.pdf_dir, name)
            data = f"fake pdf {name}".encode()
            with open(pdf, "wb") as fh:
                fh.write(data)
            n = 501 if m == 6 else 500
            date = f"{p.MONTH_NAMES[m - 1]} 28, {y}"
            text = doc(n, date=date, split=(n // 2, n - n // 2))
            txt_path = os.path.join(self.text_dir, name[:-4] + ".txt")
            text_bytes = text.encode("utf-8")
            with open(txt_path, "wb") as fh:  # bytes, so the hash matches what is on disk
                fh.write(text_bytes)
            lines.append(f"{hashlib.sha256(data).hexdigest()}  {len(data)}  constituents-2014-2019/{name}")
            extraction["files"][name] = {"pdf_sha256": hashlib.sha256(data).hexdigest(),
                                         "text_sha256": hashlib.sha256(text_bytes).hexdigest()}
        with open(self.manifest, "w", encoding="utf-8") as fh:
            fh.write("\n".join(lines) + "\n")
        with open(os.path.join(self.text_dir, "extraction.json"), "w", encoding="utf-8") as fh:
            json.dump(extraction, fh)

    def tearDown(self):
        shutil.rmtree(self.root, ignore_errors=True)

    def run_it(self):
        return p.run_parse(self.pdf_dir, self.text_dir, self.manifest, self.out_dir)

    def test_clean_run_verifies(self):
        man = self.run_it()
        self.assertEqual(man["total_rows"], 72 * 500 + 6)
        summary, rows = p.verify_parse_manifest(self.out_dir)
        self.assertEqual(len(summary), 72)
        self.assertEqual(len(rows), 72 * 500 + 6)

    def test_truncated_rows_file_fails(self):
        self.run_it()
        path = os.path.join(self.out_dir, "rows.jsonl")
        with open(path, "r+", encoding="utf-8") as fh:
            lines = fh.readlines()
            fh.seek(0)
            fh.writelines(lines[:-3])
            fh.truncate()
        with self.assertRaises(p.ValidationError):
            p.verify_parse_manifest(self.out_dir)

    def test_edited_summary_fails(self):
        self.run_it()
        path = os.path.join(self.out_dir, "monthly-summary.csv")
        with open(path, encoding="utf-8") as fh:
            text = fh.read().replace(",500,", ",499,", 1)
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(text)
        with self.assertRaises(p.ValidationError):
            p.verify_parse_manifest(self.out_dir)

    def test_missing_manifest_fails(self):
        self.run_it()
        os.remove(os.path.join(self.out_dir, "parse-manifest.json"))
        with self.assertRaises(p.ValidationError):
            p.verify_parse_manifest(self.out_dir)

    def test_failed_rerun_leaves_no_stale_success(self):
        self.run_it()
        # corrupt one text output so the rerun fails; the earlier manifest must be gone afterwards
        name = "NIFTY_500_Feb2015.pdf"
        with open(os.path.join(self.text_dir, name[:-4] + ".txt"), "a", encoding="utf-8") as fh:
            fh.write("unexpected 99 note\n")
        with self.assertRaises(p.ValidationError):
            self.run_it()
        self.assertFalse(os.path.exists(os.path.join(self.out_dir, "parse-manifest.json")))
        with self.assertRaises(p.ValidationError):
            p.verify_parse_manifest(self.out_dir)


class GuardTests(unittest.TestCase):
    def test_tracked_file_is_refused(self):
        with self.assertRaises(GuardError):
            assert_git_ignored(os.path.join(REPO, "README.md"))

    def test_git_ignored_data_folder_is_accepted(self):
        assert_git_ignored(os.path.join(REPO, "data", "nse-historical", "constituent-parse"))


if __name__ == "__main__":
    unittest.main()
