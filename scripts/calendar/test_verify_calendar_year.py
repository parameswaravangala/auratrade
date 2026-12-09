import importlib.util
from datetime import date, timedelta
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location(
    "calendar_verifier", Path(__file__).with_name("verify-calendar-year.py")
)
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)


class IndexEvidenceTest(unittest.TestCase):
    def test_reports_extra_session_and_closure_without_publishing(self):
        with tempfile.TemporaryDirectory() as folder:
            candidates = Path(folder) / "candidates.csv"
            history = Path(folder) / "history.csv"
            candidates.write_text("HOLIDAY,2014-01-01,Fixture\n", encoding="utf-8")
            start = date(2014, 1, 1)
            days = [start + timedelta(days=i) for i in range(365)]
            sessions = [
                d for d in days if d.weekday() < 5
                and d not in {date(2014, 1, 1), date(2014, 4, 24)}
            ] + [date(2014, 3, 22)]
            history.write_text(
                "Index Name,Date,Close\n" +
                "".join(f"NIFTY 50,{d:%d-%b-%Y},100\n" for d in sessions),
                encoding="utf-8",
            )
            count, differences = verifier.verify(2014, candidates, history, True)
            self.assertEqual(count, len(sessions))
            self.assertEqual(differences, [
                (date(2014, 3, 22), "UNLISTED_SESSION"),
                (date(2014, 4, 24), "UNLISTED_CLOSURE"),
            ])
            self.assertNotIn("COVERS", candidates.read_text())

    def test_duplicate_wrong_index_and_bad_close_are_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            history = Path(folder) / "history.csv"
            for rows in (
                "NIFTY 50,2014-01-02,100\nNIFTY 50,2014-01-02,100\n",
                "NIFTY BANK,2014-01-02,100\n",
                "NIFTY 50,2014-01-02,NaN\n",
                "NIFTY 50,2015-01-02,100\n",
            ):
                history.write_text("Index Name,Date,Close\n" + rows, encoding="utf-8")
                with self.assertRaises(ValueError):
                    verifier.index_observations(2014, history)


if __name__ == "__main__":
    unittest.main()
