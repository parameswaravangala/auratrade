"""Synthetic regression tests for the series-aware cross-check (no market data)."""

import datetime as dt
import io
import os
import shutil
import unittest
import uuid
import zipfile

import cross_check_constituents_bhavcopy as c
from om27_guard import REPO
from parse_constituent_tables import ValidationError

HDR = "SYMBOL,SERIES,OPEN,HIGH,LOW,CLOSE,LAST,PREVCLOSE,TOTTRDQTY,TOTTRDVAL,TIMESTAMP,TOTALTRADES,ISIN,"
D = dt.date(2016, 10, 30)
GOOD = "INE000A01001"
OTHER = "INE000B01002"


def line(sym, ser, isin, ts="30-OCT-2016"):
    return f"{sym},{ser},1,1,1,1,1,1,1,1,{ts},1,{isin},"


def archive(lines, header=HDR):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        zf.writestr("x.csv", header + "\n" + "\n".join(lines) + "\n")
    return buf.getvalue()


def index(lines, n=None, date=D):
    rows = c.parse_archive(archive(lines), date, len(lines) if n is None else n, "t")
    return c.index_by_symbol(rows)


class ArchiveReadTests(unittest.TestCase):
    def test_valid_archive_reads(self):
        self.assertEqual(len(c.parse_archive(archive([line("AAA", "EQ", GOOD)]), D, 1, "t")), 1)

    def test_wrong_header_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive([line("AAA", "EQ", GOOD)], header="SYMBOL,SERIES"), D, 1, "t")

    def test_extra_nonempty_field_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive([line("AAA", "EQ", GOOD) + "junk,"]), D, 1, "t")

    def test_short_row_fails_explicitly(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive(["AAA,EQ,1"]), D, 1, "t")

    def test_blank_symbol_or_series_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive([line("", "EQ", GOOD)]), D, 1, "t")
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive([line("AAA", "", GOOD)]), D, 1, "t")

    def test_malformed_isin_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive([line("AAA", "EQ", "XYZ123")]), D, 1, "t")

    def test_blank_isin_is_allowed_for_classification(self):
        self.assertEqual(len(c.parse_archive(archive([line("AAA", "EQ", "")]), D, 1, "t")), 1)

    def test_wrong_timestamp_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive([line("AAA", "EQ", GOOD, ts="29-OCT-2016")]), D, 1, "t")

    def test_unterminated_quote_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive(['"AAA,EQ']), D, 1, "t")

    def test_row_count_mismatch_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(archive([line("AAA", "EQ", GOOD)]), D, 2, "t")

    def test_two_members_fail(self):
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w") as zf:
            zf.writestr("a.csv", HDR + "\n")
            zf.writestr("b.csv", HDR + "\n")
        with self.assertRaises(c.CheckError):
            c.parse_archive(buf.getvalue(), D, 0, "t")


class ClassifyTests(unittest.TestCase):
    def test_exclusive_eq(self):
        self.assertEqual(c.classify("AAA", index([line("AAA", "EQ", GOOD)]))["class"], "EQ_EXCLUSIVE")

    def test_eq_plus_other_with_different_isin_is_reported(self):
        r = c.classify("AAA", index([line("AAA", "EQ", GOOD), line("AAA", "N1", OTHER)]))
        self.assertEqual(r["class"], "EQ_PLUS_OTHER")
        self.assertEqual(r["other_isin_status"], ["OTHER_DIFFERENT_FROM_EQ"])

    def test_be_only_is_a_distinct_equity_series_class(self):
        self.assertEqual(c.classify("AAA", index([line("AAA", "BE", GOOD)]))["class"], "BE_ONLY")

    def test_non_equity_only_is_unverified(self):
        self.assertEqual(c.classify("AAA", index([line("AAA", "N1", OTHER)]))["class"], "UNVERIFIED_OTHER_ONLY")

    def test_absent(self):
        self.assertEqual(c.classify("ZZZ", index([line("AAA", "EQ", GOOD)]))["class"], "ABSENT")

    def test_blank_eq_isin_is_missing_identity(self):
        self.assertEqual(c.classify("AAA", index([line("AAA", "EQ", "")]))["class"], "MISSING_IDENTITY")

    def test_conflicting_eq_isin_is_ambiguous(self):
        r = c.classify("AAA", index([line("AAA", "EQ", GOOD), line("AAA", "EQ", OTHER)]))
        self.assertEqual(r["class"], "AMBIGUOUS_IDENTITY")

    def test_other_series_missing_isin_is_reported(self):
        r = c.classify("AAA", index([line("AAA", "EQ", GOOD), line("AAA", "N1", "")]))
        self.assertEqual(r["class"], "EQ_PLUS_OTHER")
        self.assertEqual(r["other_isin_status"], ["OTHER_MISSING_ISIN"])


class TraceTests(unittest.TestCase):
    def test_series_difference_with_same_isin_elsewhere(self):
        rec = {"class": "BE_ONLY", "isins": [GOOD], "other_isin_status": []}
        elsewhere = {"b": {"class": "EQ_EXCLUSIVE", "isins": [GOOD], "other_isin_status": []}}
        self.assertEqual(c.trace_label(rec, elsewhere), "SERIES_DIFFERENCE_SAME_ISIN")

    def test_absent_with_same_isin_elsewhere_is_unresolved(self):
        rec = {"class": "ABSENT", "isins": [], "other_isin_status": []}
        elsewhere = {"b": {"class": "EQ_EXCLUSIVE", "isins": [GOOD], "other_isin_status": []}}
        self.assertEqual(c.trace_label(rec, elsewhere), "ABSENT_IN_PAIR_SAME_ISIN_ELSEWHERE")

    def test_non_equity_only_is_not_an_eq_observation(self):
        rec = {"class": "UNVERIFIED_OTHER_ONLY", "isins": [OTHER], "other_isin_status": []}
        elsewhere = {"b": {"class": "EQ_EXCLUSIVE", "isins": [GOOD], "other_isin_status": []}}
        self.assertEqual(c.trace_label(rec, elsewhere), "NON_EQUITY_SERIES_ONLY")

    def test_missing_and_ambiguous_are_not_resolved(self):
        self.assertEqual(c.trace_label({"class": "MISSING_IDENTITY", "isins": [], "other_isin_status": []}, {}),
                         "MISSING_IDENTITY")
        self.assertEqual(c.trace_label({"class": "AMBIGUOUS_IDENTITY", "isins": [GOOD, OTHER],
                                        "other_isin_status": []}, {}), "AMBIGUOUS_IDENTITY_IN_PAIR")


class InvalidationTests(unittest.TestCase):
    """A failed run removes this script's earlier outputs; it never leaves a stale success behind."""

    def test_failed_run_removes_stale_outputs(self):
        base = os.path.join(REPO, "data", "om27-test-" + uuid.uuid4().hex)
        out = os.path.join(base, "out")
        empty = os.path.join(base, "constituent-parse")  # no parse manifest, so verification fails
        os.makedirs(out)
        os.makedirs(empty)
        try:
            for name in c.OUTPUTS:
                with open(os.path.join(out, name), "w", encoding="utf-8") as fh:
                    fh.write("stale success\n")
            with self.assertRaises(ValidationError):
                c.run(os.path.join(base, "bhav"), empty, out, os.path.join(base, "MANIFEST.txt"))
            for name in c.OUTPUTS:
                self.assertFalse(os.path.exists(os.path.join(out, name)), name)
        finally:
            shutil.rmtree(base, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()
