"""Synthetic regression tests for the series-aware cross-check (no market data)."""

import datetime as dt
import io
import unittest
import zipfile

import cross_check_constituents_bhavcopy as c

HDR = "SYMBOL,SERIES,OPEN,HIGH,LOW,CLOSE,LAST,PREVCLOSE,TOTTRDQTY,TOTTRDVAL,TIMESTAMP,TOTALTRADES,ISIN,"
D = dt.date(2016, 10, 30)


def zipped(rows, header=HDR, ts="30-OCT-2016"):
    body = "\n".join(
        f"{s},{ser},1,1,1,1,1,1,1,1,{ts},1,{isin},"
        for s, ser, isin in rows
    )
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        zf.writestr("x.csv", header + "\n" + body + "\n")
    return buf.getvalue()


def idx_of(rows):
    return c.index_by_symbol(c.parse_archive(zipped(rows), D, len(rows), "t"))


class ClassifyTests(unittest.TestCase):
    def test_exclusive_eq(self):
        cls, series, isins = c.classify("AAA", idx_of([("AAA", "EQ", "INE1")]))
        self.assertEqual((cls, series), ("EQ_EXCLUSIVE", ["EQ"]))

    def test_eq_plus_other_series_is_not_ambiguous(self):
        idx = idx_of([("AAA", "EQ", "INE1"), ("AAA", "N1", "INE9")])
        self.assertEqual(c.classify("AAA", idx)[0], "EQ_AND_OTHER")

    def test_series_change_only(self):
        self.assertEqual(c.classify("AAA", idx_of([("AAA", "BE", "INE1")]))[0], "OTHER_SERIES_ONLY")

    def test_absent(self):
        self.assertEqual(c.classify("ZZZ", idx_of([("AAA", "EQ", "INE1")]))[0], "ABSENT")

    def test_blank_isin_is_missing_identity(self):
        self.assertEqual(c.classify("AAA", idx_of([("AAA", "EQ", "")]))[0], "MISSING_IDENTITY")

    def test_conflicting_eq_isin_is_ambiguous(self):
        idx = idx_of([("AAA", "EQ", "INE1"), ("AAA", "EQ", "INE2")])
        self.assertEqual(c.classify("AAA", idx)[0], "AMBIGUOUS_IDENTITY")

    def test_conflicting_other_series_isins_are_ambiguous(self):
        idx = idx_of([("AAA", "N1", "INE1"), ("AAA", "N3", "INE2")])
        self.assertEqual(c.classify("AAA", idx)[0], "AMBIGUOUS_IDENTITY")


class ArchiveReadTests(unittest.TestCase):
    def test_wrong_timestamp_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(zipped([("AAA", "EQ", "INE1")], ts="29-OCT-2016"), D, 1, "t")

    def test_wrong_header_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(zipped([("AAA", "EQ", "INE1")], header="SYMBOL,SERIES"), D, 1, "t")

    def test_row_count_mismatch_fails(self):
        with self.assertRaises(c.CheckError):
            c.parse_archive(zipped([("AAA", "EQ", "INE1")]), D, 2, "t")

    def test_two_members_fail(self):
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w") as zf:
            zf.writestr("a.csv", HDR + "\n")
            zf.writestr("b.csv", HDR + "\n")
        with self.assertRaises(c.CheckError):
            c.parse_archive(buf.getvalue(), D, 0, "t")


class ContemporaneityAndTraceTests(unittest.TestCase):
    def test_exact_and_noncontemporaneous(self):
        self.assertEqual(c.contemporaneity(D, D), "exact")
        self.assertEqual(c.contemporaneity(dt.date(2016, 10, 31), D), "noncontemporaneous")

    def test_series_difference_with_same_isin_elsewhere(self):
        elsewhere = {"b": ("EQ_EXCLUSIVE", ["EQ"], ["INE1"])}
        self.assertEqual(c.trace_label("OTHER_SERIES_ONLY", ["INE1"], elsewhere), "SERIES_DIFFERENCE_SAME_ISIN")

    def test_absent_with_same_isin_elsewhere_is_not_explained_by_series(self):
        elsewhere = {"b": ("EQ_EXCLUSIVE", ["EQ"], ["INE1"])}
        self.assertEqual(c.trace_label("ABSENT", [], elsewhere), "ABSENT_IN_PAIR_SAME_ISIN_ELSEWHERE")

    def test_missing_identity_and_ambiguous_are_reported_not_resolved(self):
        self.assertEqual(c.trace_label("MISSING_IDENTITY", [], {}), "MISSING_IDENTITY")
        self.assertEqual(c.trace_label("AMBIGUOUS_IDENTITY", ["A", "B"], {}), "AMBIGUOUS_IDENTITY_IN_PAIR")


if __name__ == "__main__":
    unittest.main()
