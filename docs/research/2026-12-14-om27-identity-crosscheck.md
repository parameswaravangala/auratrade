# OM-27 identity cross-check: constituent PDFs against pinned bhavcopy archives (aggregate only)

Date: 2026-12-14. Branch feat/om27-pdf-extraction (PR #238). Supersedes the earlier symbol-level notes
(commits 49a4d7e1 and 5fa0689d); this version holds no symbols and no ISINs.

## Scope and boundary

- Script: `scripts/research/om27/cross_check_constituents_bhavcopy.py`. Tests: `test_cross_check_constituents_bhavcopy.py`.
- Inputs are verified first: the parse-run manifest must match every derived file (rows, summary,
  counts, months, PDF digests).
- Archives: pinned digests and row counts (OM-27 10728), checked against MANIFEST.txt, then a strict read:
  one CSV member, exact header, documented width with an empty terminal field, no blank SYMBOL or SERIES,
  well-formed ISIN when present, TIMESTAMP equal to the archive date, csv strict mode.
- Row-level output stays in git-ignored local folders.

## Classes (per constituent-pair)

- EQ_EXCLUSIVE: EQ rows only, one ISIN.
- EQ_PLUS_OTHER: EQ rows (one ISIN) plus other-series rows. The other-series ISIN status is reported
  separately (same as EQ, different, or missing).
- BE_ONLY: BE rows only. BE is an equity series; this is not EQ tradability or membership certification.
- BE_PLUS_OTHER: BE rows plus other series.
- UNVERIFIED_OTHER_ONLY: only non-equity or unverified series. Not an equity identity observation.
- ABSENT: no row in this archive.
- MISSING_IDENTITY: a relevant row has a blank ISIN.
- AMBIGUOUS_IDENTITY: the relevant rows carry more than one ISIN.

Relevant rows are the EQ rows if any exist, otherwise BE, otherwise other series.

## Results per pair (counts)

Relation: `exact` = PDF header date equals the archive date; `noncontemporaneous` = it does not.

| Archive | PDF month | Relation | PDF rows | EQ_EXCLUSIVE | EQ_PLUS_OTHER | BE_ONLY | BE_PLUS_OTHER | UNVERIFIED_OTHER_ONLY | ABSENT | MISSING_IDENTITY | AMBIGUOUS_IDENTITY | OTHER_SAME_AS_EQ | OTHER_DIFFERENT_FROM_EQ | OTHER_MISSING_ISIN |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| cm22MAR2014bhav.csv.zip | 2014-03 | noncontemporaneous | 500 | 490 | 8 | 1 | 0 | 0 | 1 | 0 | 0 | 0 | 16 | 0 |
| cm28FEB2015bhav.csv.zip | 2015-02 | exact | 500 | 488 | 11 | 1 | 0 | 0 | 0 | 0 | 0 | 0 | 36 | 0 |
| cm30OCT2016bhav.csv.zip | 2016-10 | exact | 501 | 490 | 11 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 24 | 0 |
| cm19OCT2017bhav.csv.zip | 2017-10 | noncontemporaneous | 501 | 484 | 16 | 1 | 0 | 0 | 0 | 0 | 0 | 0 | 27 | 0 |

Other-series rows carry a different ISIN from the EQ row in every pair above; none matches it.

## Trace (counts, from the other archives)

- SERIES_DIFFERENCE_SAME_ISIN: 3 (BE-only pair; same ISIN as an EQ row elsewhere)
- ABSENT_IN_PAIR_SAME_ISIN_ELSEWHERE: 1 (no row in the pair; same ISIN elsewhere; not explained by series; unresolved)
- EQ_PLUS_OTHER_SERIES: 46 (EQ identity clear; other-series rows noted only)
- Other labels: none

## What this does not establish

- No historical symbol-to-ISIN certification for any constituent.
- Four of 72 PDF months are covered; two pairs are noncontemporaneous.
- The one unresolved absence is not traced to a rename, series change or delisting.
- Earlier symbol-level commits remain in git history; history was not rewritten.
