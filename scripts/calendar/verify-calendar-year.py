#!/usr/bin/env python3
"""Audit annual calendar candidates against dated report observations; never publish coverage."""
import argparse
import csv
from datetime import date, datetime, timedelta
from decimal import Decimal, InvalidOperation
from pathlib import Path


def index_observations(year, path):
    """Read NIFTY 50 daily CSV export; missing dates remain reconciliation candidates."""
    sessions = set()
    with Path(path).open(encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        if not reader.fieldnames:
            raise ValueError("Index history CSV has no header")
        columns = {name.strip().lower(): name for name in reader.fieldnames}
        if "date" not in columns or "close" not in columns:
            raise ValueError("Index history must have Date and Close columns")
        index_column = columns.get("index name") or columns.get("indexname")
        for row in reader:
            if index_column and row[index_column].strip().upper() != "NIFTY 50":
                raise ValueError("Only NIFTY 50 index history is accepted")
            raw = row[columns["date"]].strip()
            day = None
            for fmt in ("%Y-%m-%d", "%d-%b-%Y", "%d-%m-%Y", "%d %b %Y"):
                try:
                    day = datetime.strptime(raw, fmt).date()
                    break
                except ValueError:
                    pass
            if day is None or day.year != year or day in sessions:
                raise ValueError(f"Invalid, out-of-year or duplicate index date: {raw}")
            try:
                close = Decimal(row[columns["close"]].replace(",", "").strip())
                if not close.is_finite() or close <= 0:
                    raise ValueError(f"Invalid index close for {day}")
            except (InvalidOperation, AttributeError) as exc:
                raise ValueError(f"Invalid index close for {day}") from exc
            sessions.add(day)
    return sessions


def verify(year, candidate_path, observed_path, index_csv=False):
    start = date(year, 1, 1)
    end = date(year + 1, 1, 1)
    days = {start + timedelta(days=i) for i in range((end - start).days)}
    holidays, special = set(), set()
    with Path(candidate_path).open(encoding="utf-8-sig") as handle:
        for line in handle:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            row = next(csv.reader([line]))
            if row[0] == "COVERS":
                continue
            if row[0] not in {"HOLIDAY", "SPECIAL"}:
                raise ValueError(f"Unknown calendar row: {line}")
            day = date.fromisoformat(row[1])
            if day.year == year:
                (special if row[0] == "SPECIAL" else holidays).add(day)
    if not holidays:
        raise ValueError("No annual holiday candidate rows found")
    if index_csv:
        sessions = index_observations(year, observed_path)
        observed = {day: day in sessions for day in days}
    else:
        observed = {}
        with Path(observed_path).open(encoding="utf-8-sig", newline="") as handle:
            for row in csv.reader(handle):
                if len(row) != 3:
                    raise ValueError(f"Malformed observation: {row}")
                day = date.fromisoformat(row[0])
                if day not in days or day in observed:
                    raise ValueError(f"Out-of-year or duplicate observation: {day}")
                if row[2] not in {"200", "404"}:
                    raise ValueError(f"Unknown archive response for {day}: HTTP {row[2]}")
                observed[day] = row[2] == "200"
        if set(observed) != days:
            raise ValueError(f"Missing {len(days - set(observed))} calendar-day observations")
    traded = sum(observed.values())
    if not 200 <= traded <= 270:
        raise ValueError(f"Implausible archive coverage: {traded} sessions")
    if any(not any(opened and d.month == month for d, opened in observed.items())
           for month in range(1, 13)):
        raise ValueError("Archive has a month with no positive trading-day observations")
    differences = []
    for day in sorted(days):
        expected = day in special or (day.weekday() < 5 and day not in holidays)
        if observed[day] != expected:
            differences.append((day, "UNLISTED_SESSION" if observed[day] else "UNLISTED_CLOSURE"))
    return traded, differences


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("year", type=int)
    parser.add_argument("candidate")
    parser.add_argument("observations")
    parser.add_argument("--index-csv", action="store_true", help="NIFTY 50 daily CSV export")
    args = parser.parse_args()
    try:
        traded, differences = verify(args.year, args.candidate, args.observations, args.index_csv)
    except (ValueError, OSError, IndexError) as exc:
        parser.exit(2, f"Evidence rejected: {exc}\n")
    for day, reason in differences:
        print(f"{day},{reason}")
    print(f"{traded} observed trading days; {len(differences)} differences.")
    print("Review exchange circulars and NIFTY history before adding COVERS.")
    return 1 if differences else 0


if __name__ == "__main__":
    raise SystemExit(main())
