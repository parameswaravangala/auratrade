"""Synthetic regression tests for the constituent parser (no market data)."""

import unittest
from decimal import Decimal

import parse_constituent_tables as p

HEADER = "Constituents of NIFTY 500\n\nApril 30, 2018\n\nSymbol  Security Name  Industry  Close  Mcap  Weight\n"


def rows(n, weight="0.20", prefix="SYM"):
    return "\n".join(
        f"{prefix}{i:04d}   Name {i} Ltd.   SERVICES   100.00   1000   {weight}" for i in range(n)
    )


def text(n=500, weight="0.20", month="April 30, 2018", extra=""):
    return HEADER.replace("April 30, 2018", month) + rows(n, weight) + "\n" + extra


class ParseTextTests(unittest.TestCase):
    def test_valid_500_and_501_rows_pass(self):
        for n in (500, 501):
            res = p.parse_text(text(n), 2018, 4, "ok")
            self.assertEqual(len(res["rows"]), n)
            self.assertEqual(res["header_date"].isoformat(), "2018-04-30")

    def test_empty_text_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text("", 2018, 4, "empty")

    def test_wrong_header_month_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(text(month="May 31, 2018"), 2018, 4, "wrong")

    def test_inconsistent_header_dates_fail(self):
        page2 = "\nApril 29, 2018\n"
        with self.assertRaises(p.ValidationError):
            p.parse_text(text(extra=page2), 2018, 4, "mixed")

    def test_repeated_identical_header_dates_pass(self):
        page2 = "\nApril 30, 2018\n"
        self.assertEqual(len(p.parse_text(text(extra=page2), 2018, 4, "same")["rows"]), 500)

    def test_duplicate_symbol_fails(self):
        dup = text(500) + "\nSYM0001   Other Name   SERVICES   1.00   10   0.10"
        with self.assertRaises(p.ValidationError):
            p.parse_text(dup, 2018, 4, "dup")

    def test_malformed_data_like_line_fails(self):
        bad = text(500) + "\nBADROW   Name only   SERVICES   12.5x   10   0.10"
        with self.assertRaises(p.ValidationError):
            p.parse_text(bad, 2018, 4, "malformed")

    def test_invalid_weights_fail(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(text(500, weight="150.00"), 2018, 4, "too-big")
        with self.assertRaises(p.ValidationError):
            p.parse_text(text(500).replace("0.20", "-0.20", 1), 2018, 4, "negative")

    def test_zero_rounded_weight_is_accepted(self):
        sample = text(500, weight="0.20").replace("0.20", "0.00", 1)
        self.assertEqual(len(p.parse_text(sample, 2018, 4, "zero")["rows"]), 500)

    def test_row_count_outside_observed_range_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(text(499, weight="0.20"), 2018, 4, "short")

    def test_weight_total_outside_tolerance_fails(self):
        with self.assertRaises(p.ValidationError):
            p.parse_text(text(500, weight="0.10"), 2018, 4, "sum")

    def test_weight_total_within_rounding_passes(self):
        res = p.parse_text(text(500, weight="0.20"), 2018, 4, "round")
        self.assertEqual(res["weight_total"], Decimal("100.00"))

    def test_non_utf8_bytes_fail(self):
        with self.assertRaises(p.ValidationError):
            p.decode_strict(b"\xff\xfe\x00bad", "bytes")


class ManifestTests(unittest.TestCase):
    def names(self, skip=(), extra=()):
        out = []
        for y, m in p.expected_months():
            if (y, m) in skip:
                continue
            out.append(f"NIFTY_500_{p.MONTHS[m - 1]}{y}.pdf")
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
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "m.txt")
            with open(path, "w", encoding="utf-8") as fh:
                fh.write("a" * 64 + "  10  x/a.pdf\n" + "b" * 64 + "  11  x/a.pdf\n")
            with self.assertRaises(p.ValidationError):
                p.load_manifest(path)


if __name__ == "__main__":
    unittest.main()
