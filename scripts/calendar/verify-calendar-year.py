#!/usr/bin/env python3
"""Audit annual calendar candidates against dated report observations; never publish coverage."""
import argparse
import csv
from datetime import date, timedelta
from pathlib import Path


def verify(year, candidate_path, observed_path):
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
    args = parser.parse_args()
    try:
        traded, differences = verify(args.year, args.candidate, args.observations)
    except (ValueError, OSError, IndexError) as exc:
        parser.exit(2, f"Evidence rejected: {exc}\n")
    for day, reason in differences:
        print(f"{day},{reason}")
    print(f"{traded} archive-positive days; {len(differences)} differences.")
    print("Review exchange circulars and NIFTY history before adding COVERS.")
    return 1 if differences else 0


if __name__ == "__main__":
    raise SystemExit(main())
