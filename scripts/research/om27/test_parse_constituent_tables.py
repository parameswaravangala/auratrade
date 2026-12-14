"""Synthetic regression tests for the constituent parser and its derived-file checks (no market data)."""

import hashlib
import json
import os
import shutil
import uuid
import unittest
from decimal import Decimal

import parse_constituent_tables as p
from om27_guard import REPO

MONTH_NAME = "April 30, 2018"
TITLE = "Constituents of NIFTY 500"
COLUMNS = "Symbol  Security Name  Industry  Close Price  Index Mcap  Weightage"
DISCLAIMER = "Disclaimer: All information contained herewith is provided for reference purpose only."


def rows_text(start, n, weight="0.20"):
    return "\n".join(
        f"SYM{i:04d}   Name {i} Ltd.   SERVICES   100.00   1000   {weight}" for i in range(start, start + n)
    )


def page_text(rows, page_no, date, last):
    lines = [TITLE, "", date, "", COLUMNS, "", rows]
    if last:
        lines += ["", DISCLAIMER]
    else:
        lines += ["", str(page_no)]
    return "\n".join(lines) + "\n"


def doc(n=500, date=MONTH_NAME, weight="0.20", split=None):
    if split is None:
        return page_text(rows_text(0, n, weight), 1, date, last=True)
    a, b = split
    return (page_text(rows_text(0, a, weight), 1, date, last=False) + "\f"
            + page_text(rows_text(a, b, weight), 2, date, last=True))


def pages_in(text):
    pages = text.split("\f")
    return len(pages) - 1 if pages and not pages[-1].strip() else len(pages)


def pt(text, year=2018, month=4, label="t"):
    return p.parse_text(text, year, month, label, expected_pages=pages_in(text))


class ParseTextTests(unittest.TestCase):
    def test_valid_500_and_501_rows_pass_single_and_two_pages(self):
        for n in (500, 501):
            res = pt(doc(n))
            self.assertEqual((len(res["rows"]), res["pages"]), (n, 1))
        res = pt(doc(500, split=(250, 250)))
        self.assertEqual((res["pages"], len(res["rows"])), (2, 500))
        self.assertEqual(res["rows"][-1]["page"], 2)

    def test_empty_text_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text("", 2018, 4, "empty", expected_pages=1)

    def test_pdf_page_count_mismatch_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(doc(500, split=(250, 250)), 2018, 4, "pages", expected_pages=3)

    def test_wrong_month_fails(self):
        with self.assertRaises(p.ValidationError):
            pt(doc(date="May 31, 2018"))

    def test_inconsistent_header_dates_fail(self):
        bad = (page_text(rows_text(0, 250), 1, MONTH_NAME, last=False) + "\f"
               + page_text(rows_text(250, 250), 2, "April 29, 2018", last=True))
        with self.assertRaises(p.ValidationError):
            pt(bad)

    def test_blank_interior_page_fails(self):
        bad = doc(500, split=(250, 250)).replace("\f", "\f\f", 1)
        with self.assertRaises(p.ValidationError):
            pt(bad)

    def test_header_only_page_fails(self):
        first = page_text(rows_text(0, 250), 1, MONTH_NAME, last=False)
        header_only = "\n".join([TITLE, "", MONTH_NAME, "", COLUMNS, "", "2", ""])
        last = page_text(rows_text(250, 250), 3, MONTH_NAME, last=True)
        with self.assertRaises(p.ValidationError):
            pt(first + "\f" + header_only + "\f" + last)

    def test_missing_column_header_fails(self):
        bad = doc(500).replace(COLUMNS, "")
        with self.assertRaises(p.ValidationError):
            pt(bad)

    def test_page_number_mismatch_fails(self):
        bad = doc(500, split=(250, 250)).replace("\n1\n", "\n5\n", 1)
        with self.assertRaises(p.ValidationError):
            pt(bad)

    def test_disclaimer_before_last_page_fails(self):
        bad = doc(500, split=(250, 250)).replace(DISCLAIMER, "", 1)
        bad = bad.replace("\n1\n", "\n1\n" + DISCLAIMER + "\n", 1)
        with self.assertRaises(p.ValidationError):
            pt(bad)

    def test_wrapped_name_line_under_row_is_accepted(self):
        text = doc(500).replace(rows_text(0, 1), rows_text(0, 1) + "\n                Ltd.", 1)
        self.assertEqual(len(pt(text)["rows"]), 500)

    def test_digitless_malformed_row_fails(self):
        # the row's numbers were lost: symbol and name with a column gap but no figures
        bad = doc(500).replace(rows_text(0, 1), rows_text(0, 1) + "\nSYM9999   Last Name Ltd.   SERVICES", 1)
        with self.assertRaises(p.ValidationError):
            pt(bad)

    def test_unrecognised_digit_line_fails(self):
        with self.assertRaises(p.ValidationError):
            pt(doc(500).replace(DISCLAIMER, "Some note 12 units"))

    def test_malformed_row_ending_without_two_decimals_fails(self):
        with self.assertRaises(p.ValidationError):
            pt(doc(500).replace("0.20", "0.2", 1))

    def test_duplicate_symbol_fails(self):
        with self.assertRaises(p.ValidationError):
            pt(doc(500) + "SYM0001   Other   SERVICES   1.00   10   0.10\n")

    def test_out_of_range_weights_fail(self):
        with self.assertRaises(p.ValidationError):
            pt(doc(500, weight="150.00"))

    def test_zero_rounded_weight_is_accepted(self):
        self.assertEqual(len(pt(doc(500).replace("0.20", "0.00", 1))["rows"]), 500)

    def test_row_count_outside_observed_range_fails(self):
        with self.assertRaises(p.ValidationError):
            pt(doc(499))

    def test_weight_total_outside_tolerance_fails(self):
        with self.assertRaises(p.ValidationError):
            pt(doc(500, weight="0.10"))

    def test_non_utf8_bytes_fail(self):
        with self.assertRaises(p.ValidationError):
            p.decode_strict(b"\xff\xfe\x00bad", "bytes")

    def test_pdf_without_page_objects_fails_closed(self):
        with self.assertRaises(p.ValidationError):
            p.pdf_page_count(b"%PDF-1.4 nothing here", "none")
        self.assertEqual(p.pdf_page_count(b"<< /Type /Page >>\n<< /Type /Pages /Count 2 >>\n<< /Type /Page >>", "x"), 2)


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
        base = os.path.join(REPO, "data", "om27-test-" + uuid.uuid4().hex)
        os.makedirs(base)
        try:
            path = os.path.join(base, "m.txt")
            with open(path, "w", encoding="utf-8") as fh:
                fh.write("a" * 64 + "  10  x/a.pdf\n" + "b" * 64 + "  11  x/a.pdf\n")
            with self.assertRaises(p.ValidationError):
                p.load_manifest(path)
        finally:
            shutil.rmtree(base, ignore_errors=True)


class EndToEndTests(unittest.TestCase):
    """Synthetic 72-month run under the git-ignored data folder, then tamper checks on derived files."""

    def setUp(self):
        self.root = os.path.join(REPO, "data", "om27-test-" + uuid.uuid4().hex)
        self.pdf_dir = os.path.join(self.root, "pdfs")
        self.text_dir = os.path.join(self.root, "text")
        self.out_dir = os.path.join(self.root, "parse")
        os.makedirs(self.pdf_dir)
        os.makedirs(self.text_dir)
        self.manifest = os.path.join(self.root, "MANIFEST.txt")
        lines, extraction = [], {"files": {}}
        for y, m in p.expected_months():
            name = f"NIFTY_500_{p.MONTHS[m - 1]}{y}.pdf"
            n = 501 if m == 6 else 500
            date = f"{p.MONTH_NAMES[m - 1]} 28, {y}"
            text = doc(n, date=date, split=(n // 2, n - n // 2))
            pdf_bytes = ("%PDF-1.4\n" + "<< /Type /Page >>\n" * 2 + f"synthetic {name}\n").encode()
            with open(os.path.join(self.pdf_dir, name), "wb") as fh:
                fh.write(pdf_bytes)
            text_bytes = text.encode("utf-8")
            with open(os.path.join(self.text_dir, name[:-4] + ".txt"), "wb") as fh:
                fh.write(text_bytes)
            pdf_sha = hashlib.sha256(pdf_bytes).hexdigest()
            lines.append(f"{pdf_sha}  {len(pdf_bytes)}  constituents-2014-2019/{name}")
            extraction["files"][name] = {"pdf_sha256": pdf_sha,
                                         "text_sha256": hashlib.sha256(text_bytes).hexdigest()}
        with open(self.manifest, "w", encoding="utf-8") as fh:
            fh.write("\n".join(lines) + "\n")
        with open(os.path.join(self.text_dir, "extraction.json"), "w", encoding="utf-8") as fh:
            json.dump(extraction, fh)

    def tearDown(self):
        shutil.rmtree(self.root, ignore_errors=True)

    def run_it(self):
        return p.run_parse(self.pdf_dir, self.text_dir, self.manifest, self.out_dir)

    def rehash_manifest(self):
        """Recompute the parse-run manifest over the (tampered) derived files: self-consistent tampering."""
        mpath = os.path.join(self.out_dir, "parse-manifest.json")
        with open(mpath, encoding="utf-8") as fh:
            man = json.load(fh)
        man["rows_sha256"] = p.sha256_file(os.path.join(self.out_dir, "rows.jsonl"))
        man["summary_sha256"] = p.sha256_file(os.path.join(self.out_dir, "monthly-summary.csv"))
        with open(mpath, "w", encoding="utf-8") as fh:
            json.dump(man, fh)

    def test_clean_run_verifies(self):
        man = self.run_it()
        self.assertEqual(man["total_rows"], 72 * 500 + 6)
        summary, rows = p.verify_parse_manifest(self.out_dir)
        self.assertEqual((len(summary), len(rows)), (72, 72 * 500 + 6))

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

    def test_self_consistent_summary_with_wrong_month_fails(self):
        self.run_it()
        path = os.path.join(self.out_dir, "monthly-summary.csv")
        with open(path, encoding="utf-8") as fh:
            text = fh.read().replace("NIFTY_500_Jan2014.pdf", "NIFTY_500_Feb2014.pdf", 1)
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(text)
        self.rehash_manifest()
        with self.assertRaises(p.ValidationError):
            p.verify_parse_manifest(self.out_dir)

    def test_self_consistent_row_lineage_mismatch_fails(self):
        self.run_it()
        path = os.path.join(self.out_dir, "rows.jsonl")
        with open(path, encoding="utf-8") as fh:
            lines = fh.readlines()
        first = json.loads(lines[0])
        first["file"] = "NIFTY_500_Feb2014.pdf"
        lines[0] = json.dumps(first, sort_keys=True) + "\n"
        with open(path, "w", encoding="utf-8") as fh:
            fh.writelines(lines)
        self.rehash_manifest()
        with self.assertRaises(p.ValidationError):
            p.verify_parse_manifest(self.out_dir)

    def test_missing_manifest_fails(self):
        self.run_it()
        os.remove(os.path.join(self.out_dir, "parse-manifest.json"))
        with self.assertRaises(p.ValidationError):
            p.verify_parse_manifest(self.out_dir)

    def test_wrong_staging_manifest_fails(self):
        self.run_it()
        summary, _ = p.verify_parse_manifest(self.out_dir)
        staging = p.load_manifest(self.manifest)
        staging["constituents-2014-2019/NIFTY_500_Jan2014.pdf"] = ("0" * 64, 1)
        with self.assertRaises(p.ValidationError):
            p.bind_to_staging(summary, staging)

    def test_correct_staging_manifest_binds(self):
        self.run_it()
        summary, _ = p.verify_parse_manifest(self.out_dir)
        p.bind_to_staging(summary, p.load_manifest(self.manifest))

    def test_failed_rerun_leaves_no_stale_success(self):
        self.run_it()
        name = "NIFTY_500_Feb2015.pdf"
        with open(os.path.join(self.text_dir, name[:-4] + ".txt"), "ab") as fh:
            fh.write(b"unexpected 99 note\n")
        with self.assertRaises(p.ValidationError):
            self.run_it()
        self.assertFalse(os.path.exists(os.path.join(self.out_dir, "parse-manifest.json")))
        with self.assertRaises(p.ValidationError):
            p.verify_parse_manifest(self.out_dir)


class GuardTests(unittest.TestCase):
    def setUp(self):
        from om27_guard import assert_safe_file, GuardError
        self.assert_safe_file, self.GuardError = assert_safe_file, GuardError
        self.base = os.path.join(REPO, "data", "om27-test-" + uuid.uuid4().hex)
        os.makedirs(self.base)

    def tearDown(self):
        shutil.rmtree(self.base, ignore_errors=True)

    def test_ignored_destination_is_accepted(self):
        self.assert_safe_file(os.path.join(self.base, "out.jsonl"))

    def test_tracked_file_is_refused(self):
        with self.assertRaises(self.GuardError):
            self.assert_safe_file(os.path.join(REPO, "README.md"))

    def test_destination_outside_git_is_refused(self):
        outside = os.path.join(os.path.dirname(REPO), "om27-not-ignored.jsonl")
        with self.assertRaises(self.GuardError):
            self.assert_safe_file(outside)

    def test_destination_inside_input_folder_is_refused(self):
        with self.assertRaises(self.GuardError):
            self.assert_safe_file(os.path.join(self.base, "out.jsonl"), inputs=(self.base,))

    def test_symbolic_link_destination_is_refused(self):
        target = os.path.join(self.base, "target.txt")
        link = os.path.join(self.base, "link.jsonl")
        with open(target, "w", encoding="utf-8") as fh:
            fh.write("x")
        try:
            os.symlink(target, link)
        except (OSError, NotImplementedError):
            self.skipTest("symbolic links unavailable here")
        with self.assertRaises(self.GuardError):
            self.assert_safe_file(link)


if __name__ == "__main__":
    unittest.main()
