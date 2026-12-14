# OM-27 identity cross-check: constituent PDFs against pinned bhavcopy archives (aggregate only)

Date: 2026-12-14. Branch feat/om27-pdf-extraction (PR #238). Supersedes the symbol-level note from
commits 49a4d7e1 and 5fa0689d; this version contains no symbols and no ISINs.

## Scope and boundary

- Script: `scripts/research/om27/cross_check_constituents_bhavcopy.py`; tests:
  `scripts/research/om27/test_cross_check_constituents_bhavcopy.py`.
- Local command: `python -I scripts/research/om27/cross_check_constituents_bhavcopy.py data/nse-historical/bhavcopy-samples data/nse-historical/constituent-parse data/nse-historical/constituent-identity data/nse-historical/MANIFEST.txt`
- Four archives, digests and row counts pinned from OM-27 10728 and checked against MANIFEST.txt.
  Each archive must be one CSV member with the exact header; every TIMESTAMP must equal the archive
  date. Any failure stops the run.
- Each constituent is compared with every archive row for that symbol in any series.
- Row-level output (symbols, ISINs, series) stays in the git-ignored local folder.

## Classes

EQ_EXCLUSIVE (EQ rows only, one ISIN); EQ_AND_OTHER (one EQ ISIN plus other-series rows);
OTHER_SERIES_ONLY (no EQ row; one ISIN); ABSENT; MISSING_IDENTITY (blank ISIN on a relevant row);
AMBIGUOUS_IDENTITY (more than one ISIN among EQ rows, or among other-series rows when no EQ row).

Other-series presence is not EQ tradability and not membership certification.

## Results per pair (counts)

| Archive | PDF month | Relation | PDF rows | EQ_EXCLUSIVE | EQ_AND_OTHER | OTHER_SERIES_ONLY | ABSENT | MISSING_IDENTITY | AMBIGUOUS_IDENTITY |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| cm22MAR2014bhav.csv.zip | 2014-03 | noncontemporaneous | 500 | 490 | 8 | 1 | 1 | 0 | 0 |
| cm28FEB2015bhav.csv.zip | 2015-02 | exact | 500 | 488 | 11 | 1 | 0 | 0 | 0 |
| cm30OCT2016bhav.csv.zip | 2016-10 | exact | 501 | 490 | 11 | 0 | 0 | 0 | 0 |
| cm19OCT2017bhav.csv.zip | 2017-10 | noncontemporaneous | 501 | 484 | 16 | 1 | 0 | 0 | 0 |

Relation: `exact` = PDF header date equals archive date; `noncontemporaneous` = it does not.

## Trace of non-EQ_EXCLUSIVE observations (counts)

Labels from the other archives (local output: trace.jsonl):

- SERIES_DIFFERENCE_SAME_ISIN: 3 — the pair shows only other-series
  rows, and an EQ row with the same ISIN exists in another archive.
- ABSENT_IN_PAIR_SAME_ISIN_ELSEWHERE: 1 — no row in the pair, and
  the same ISIN appears in another archive. **Not explained by series; unresolved.**
- EQ_PLUS_OTHER_SERIES: 46 — EQ identity is clear; other-series rows noted only.
- MISSING_IDENTITY: 0; AMBIGUOUS_IDENTITY_IN_PAIR: 0.

Earlier symbol-level tracing identified the same three series differences and one absence. The
symbol names are not repeated here.

## What this does not establish

- No historical symbol-to-ISIN certification for any constituent.
- Only four of 72 PDF months are covered; two pairs are noncontemporaneous (see Relation).
- The one unresolved absence is not traced to a rename, series change or delisting.
- Earlier symbol-level commits (49a4d7e1, 5fa0689d) remain in git history; they were not rewritten
  without coordination.
