# OM-27 constituent PDFs: strict extraction and validation (aggregate only)

Date: 2026-12-14. Branch feat/om27-pdf-extraction (PR #238). Supersedes the extraction note from de8fdcc6.

## Scope and boundary

72 PDFs in the git-ignored `data/nse-historical/constituents-2014-2019` (Jan 2014 to Dec 2019, one per
month). Row-level output stays in git-ignored local folders (`constituent-text`, `constituent-parse`).
This note contains aggregates and digests only.

## Tool

- Binary: `C:\Program Files\Git\ucrt64\bin\pdftotext.EXE`
- Banner: `pdftotext version 4.06 [www.xpdfreader.com]`. This is the Xpdf-based pdftotext build; it is not assumed to be
  Poppler. Use under the machine's approved policy.
- Command: `pdftotext -table <pdf> <text>`

## Method (exact local commands)

```
python -I scripts/research/om27/parse_constituent_tables.py extract --pdf-dir data/nse-historical/constituents-2014-2019 --out-dir data/nse-historical/constituent-text
python -I scripts/research/om27/parse_constituent_tables.py parse --pdf-dir data/nse-historical/constituents-2014-2019 --text-dir data/nse-historical/constituent-text --manifest data/nse-historical/MANIFEST.txt --out-dir data/nse-historical/constituent-parse
python -I scripts/research/om27/cross_check_constituents_bhavcopy.py data/nse-historical/bhavcopy-samples data/nse-historical/constituent-parse data/nse-historical/constituent-identity data/nse-historical/MANIFEST.txt
python -m unittest discover -s scripts/research/om27 -p "test_*.py"
```

Checks in `parse` (fixed layout, observed on the 72 files):
- Each PDF's SHA-256 and size match `MANIFEST.txt`; each text output's SHA-256 matches `extraction.json`.
- The PDF's own page count (page objects in the file) must equal the number of text pages.
- Manifest: exactly one PDF per month, Jan 2014 to Dec 2019 (72). Duplicate, missing, out-of-scope or
  unexpected names fail.
- Strict UTF-8. Pages are split on form feeds; a blank interior page fails.
- Every page but the last has exactly one title, one header date, one column header (exact text), one
  page number equal to its ordinal, and at least one row. The last page has the disclaimer and no page
  number. Header dates agree across pages and match the file month.
- Non-row text is limited to: the fixed title, header date, column header and units line; name lines
  wrapped directly under a row (no digits, not a symbol with a column gap); the disclaimer on the last
  page only. Any other line with a digit, and any other text, fails.
- Rows: symbol, name, close (2 dp), market cap (integer), weight (2 dp, 0.00 to 100.00). Duplicate symbols
  fail. Counts must be 500 or 501. Weight total within 100 +/- 0.5, a chosen sanity bound, not a
  completeness proof.
- Outputs are written only after every check passes. The parse-run manifest binds them by SHA-256; a
  failed rerun removes the previous manifest. Digests are local self-generated fingerprints, not
  independent provenance and not cryptographic authenticity.
- The cross-check then binds every derived PDF digest to the staging `MANIFEST.txt` entry for that PDF.

## Result

- 72 of 72 files pass every check.
- Pages per file: [19]. Each page has one header date.
- Observed row counts: {500: 27, 501: 45}. Total rows: 36045.
- Parse-run manifest SHA-256 is recorded locally in `parse-manifest.json`.
- These counts are observed; they are not certified index sizes.

## Per-month aggregates

| Month | Header date | Pages | Rows | Weight total | PDF SHA-256 (first 16) |
| --- | --- | ---: | ---: | ---: | --- |
| 2014-01 | 2014-01-31 | 19 | 500 | 100.09 | 522339f28c0003a8 |
| 2014-02 | 2014-02-28 | 19 | 500 | 100.09 | e36ddfbad1c4c093 |
| 2014-03 | 2014-03-31 | 19 | 500 | 100.10 | ccf348066811194a |
| 2014-04 | 2014-04-30 | 19 | 500 | 100.04 | be4d2308db0e3eec |
| 2014-05 | 2014-05-30 | 19 | 500 | 99.98 | dc1b94c902812ac5 |
| 2014-06 | 2014-06-30 | 19 | 500 | 99.94 | 95a8906b51c75c3b |
| 2014-07 | 2014-07-31 | 19 | 500 | 100.07 | 9e9185af1898ed81 |
| 2014-08 | 2014-08-28 | 19 | 500 | 100.08 | 1ba87c67574de4cc |
| 2014-09 | 2014-09-30 | 19 | 500 | 100.11 | eb1f72f9fe9eacd6 |
| 2014-10 | 2014-10-31 | 19 | 500 | 100.06 | 44f51ebf63c45359 |
| 2014-11 | 2014-11-28 | 19 | 500 | 99.99 | 38de1304c3d19db1 |
| 2014-12 | 2014-12-31 | 19 | 500 | 100.08 | fcb0500787674687 |
| 2015-01 | 2015-01-30 | 19 | 500 | 100.04 | d393c807f443c959 |
| 2015-02 | 2015-02-28 | 19 | 500 | 100.07 | 6b89440a7e37a525 |
| 2015-03 | 2015-03-31 | 19 | 500 | 99.96 | c2e541ef92fa6235 |
| 2015-04 | 2015-04-30 | 19 | 500 | 100.14 | 3ae672d5de44858c |
| 2015-05 | 2015-05-29 | 19 | 500 | 100.06 | ceee4051ef4f1f46 |
| 2015-06 | 2015-06-30 | 19 | 500 | 100.05 | f939a571151ff699 |
| 2015-07 | 2015-07-31 | 19 | 500 | 100.10 | dd6e3bab682a3a04 |
| 2015-08 | 2015-08-31 | 19 | 500 | 100.02 | eb0f478e2e4a042b |
| 2015-09 | 2015-09-30 | 19 | 500 | 99.97 | bb577068053a9f99 |
| 2015-10 | 2015-10-30 | 19 | 500 | 100.11 | 61d279e90b2fefb9 |
| 2015-11 | 2015-11-30 | 19 | 500 | 100.09 | 4eb5dfeb9b30e1bc |
| 2015-12 | 2015-12-31 | 19 | 500 | 100.14 | 7e963a34bd7e4059 |
| 2016-01 | 2016-01-29 | 19 | 500 | 100.03 | abb9468bbb7319dd |
| 2016-02 | 2016-02-29 | 19 | 500 | 100.08 | a5ec1dce33136587 |
| 2016-03 | 2016-03-31 | 19 | 500 | 99.98 | 61fde9dfc5ea4f46 |
| 2016-04 | 2016-04-29 | 19 | 501 | 100.07 | 8ab8d283c707b022 |
| 2016-05 | 2016-05-31 | 19 | 501 | 100.12 | 3234004b464357b1 |
| 2016-06 | 2016-06-30 | 19 | 501 | 99.96 | c551016d958f5f45 |
| 2016-07 | 2016-07-29 | 19 | 501 | 99.99 | 3a081f24f57faed8 |
| 2016-08 | 2016-08-31 | 19 | 501 | 100.03 | 0fb0644047d5460a |
| 2016-09 | 2016-09-30 | 19 | 501 | 100.04 | 5fbda198d34018dc |
| 2016-10 | 2016-10-30 | 19 | 501 | 99.99 | 87e91af112938091 |
| 2016-11 | 2016-11-30 | 19 | 501 | 100.07 | 30134dfea6be3421 |
| 2016-12 | 2016-12-30 | 19 | 501 | 100.01 | 570aba3118cc240b |
| 2017-01 | 2017-01-31 | 19 | 501 | 100.05 | 05ad5d6cf3e236b3 |
| 2017-02 | 2017-02-28 | 19 | 501 | 100.05 | 5e18f1787d0d3eba |
| 2017-03 | 2017-03-31 | 19 | 501 | 100.03 | 4d0dd4c37481390a |
| 2017-04 | 2017-04-28 | 19 | 501 | 100.06 | c2083d38d58cd7f9 |
| 2017-05 | 2017-05-31 | 19 | 501 | 99.95 | 0500dce123bb1d03 |
| 2017-06 | 2017-06-30 | 19 | 501 | 100.09 | 8af21b0fb5c1fa97 |
| 2017-07 | 2017-07-31 | 19 | 501 | 100.03 | 9b7a1ca343ba4bb1 |
| 2017-08 | 2017-08-31 | 19 | 501 | 100.03 | b8425587f9f7309a |
| 2017-09 | 2017-09-29 | 19 | 501 | 99.96 | 86aa1d73ff2453f6 |
| 2017-10 | 2017-10-31 | 19 | 501 | 99.93 | ec51ccf96cf107e7 |
| 2017-11 | 2017-11-30 | 19 | 501 | 100.03 | 28d03cc01d2b529b |
| 2017-12 | 2017-12-29 | 19 | 501 | 99.89 | 8cb2bcd896c18670 |
| 2018-01 | 2018-01-31 | 19 | 501 | 100.01 | d2a2bb804865af1b |
| 2018-02 | 2018-02-28 | 19 | 501 | 99.91 | f0fced26e67eb207 |
| 2018-03 | 2018-03-28 | 19 | 501 | 99.95 | 2ef28a9a018bb78e |
| 2018-04 | 2018-04-30 | 19 | 501 | 99.90 | a8c6a50db78b0b83 |
| 2018-05 | 2018-05-31 | 19 | 501 | 100.08 | b4fcfebfd0b15340 |
| 2018-06 | 2018-06-29 | 19 | 501 | 100.02 | 6b2c2a91fe4edffe |
| 2018-07 | 2018-07-31 | 19 | 501 | 99.96 | cef9895987ec0f74 |
| 2018-08 | 2018-08-31 | 19 | 501 | 100.02 | b87d5b8e1941cc5c |
| 2018-09 | 2018-09-28 | 19 | 501 | 100.05 | 4ed0d9c47efdc8a3 |
| 2018-10 | 2018-10-31 | 19 | 501 | 100.00 | 93bd599c7c8f8465 |
| 2018-11 | 2018-11-30 | 19 | 501 | 100.12 | d9a0e26a76f1e314 |
| 2018-12 | 2018-12-31 | 19 | 501 | 99.95 | 37daea36a9662842 |
| 2019-01 | 2019-01-31 | 19 | 501 | 100.00 | 3d6737696655a356 |
| 2019-02 | 2019-02-28 | 19 | 501 | 99.91 | 43408a5dce424dc9 |
| 2019-03 | 2019-03-29 | 19 | 501 | 100.02 | 202efc633b6a2d79 |
| 2019-04 | 2019-04-30 | 19 | 501 | 100.01 | 2ecc691439a62ca6 |
| 2019-05 | 2019-05-31 | 19 | 501 | 100.00 | b6cb6fc8f8e21eee |
| 2019-06 | 2019-06-28 | 19 | 501 | 99.91 | d97de8ea795a340e |
| 2019-07 | 2019-07-31 | 19 | 501 | 100.02 | 6bf105d98ab47222 |
| 2019-08 | 2019-08-30 | 19 | 501 | 99.92 | a74cb449df73ecd7 |
| 2019-09 | 2019-09-30 | 19 | 501 | 100.00 | 6eb511d710ba76f7 |
| 2019-10 | 2019-10-31 | 19 | 501 | 99.97 | c4adeed425800a86 |
| 2019-11 | 2019-11-29 | 19 | 501 | 100.06 | 8ca4b07e72c8b262 |
| 2019-12 | 2019-12-31 | 19 | 501 | 100.03 | 2636f72b2cbeec50 |

## Limits and open items

- Visual check (partial): Poppler 26.09.0 (`pdftoppm`, installed via winget) rendered the first and last
  pages of three files (January 2014 with 500 rows, June 2016 with 501, December 2019 with 501) and the
  first page of March 2016 (500). Rendered images stay in the git-ignored data folder.
  Compared so far: January 2014 page 1, first six rows (symbol, name, close, market cap, weight) match
  the parsed text; the wrapped name line sits under its row. December 2019 last page: disclaimer at the
  bottom, no page number, title and date as expected. Not yet compared: the June 2016 and March 2016
  pages, and any row-by-row check beyond one page. Renderer printed 'No display font' warnings, so some
  glyphs are substituted in the images; layout and the compared values are unaffected.
- The 500/501 count explanation is not done.
- The symbolic-link refusal test is skipped on this machine (no symlink privilege); it runs where links are available.

- Not certified: historical identity, membership, corporate-action adjustment, calendar.
- The earlier split (62 files at 499, 10 at 500 in comment 10784, and an earlier 27/45 line-count proxy)
  is superseded and unreliable, as the reviewer states. It is not reconciled here, and no claim is made
  that it matched.
- The manual check was a spot check of one page against rendered text. It is not full PDF-to-row
  verification, and it does not cover every layout.
- Git history: commits 49a4d7e1 and 5fa0689d contain symbol-level observations. They remain in history;
  history was not rewritten.
