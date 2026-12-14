# OM-27 identity cross-check: constituent PDF symbols against bhavcopy ISINs

Date: 2026-12-14. Branch feat/om27-pdf-extraction (PR #238). Script:
scripts/research/om27/cross_check_constituents_bhavcopy.py. Inputs: the four staged bhavcopy zips
(git-ignored) and the parsed constituent symbols from the extraction note.

## What this checks

For each archive, the constituent PDF for the same or nearest month-end is compared with the
archive's EQ rows. The check is whether each PDF symbol is present as an EQ row, and whether each
symbol has one ISIN on that date. The PDFs carry no ISIN, so this is symbol presence only.

| Archive | PDF used | Date relation | PDF symbols | In archive EQ | Missing | Symbols with >1 ISIN |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| cm22MAR2014 | cnx500_Mar2014 | nearest month-end (PDF 31 Mar 2014) | 500 | 498 | 2 (SUPREMEINF, TDPOWERSYS) | 0 |
| cm28FEB2015 | cnx500_Feb2015 | exact date (28 Feb 2015) | 500 | 499 | 1 (ELDERPHARM) | 0 |
| cm30OCT2016 | nifty500_Oct2016 | exact date (30 Oct 2016) | 501 | 501 | 0 | 0 |
| cm19OCT2017 | NIFTY_500_Oct2017 | nearest month-end (PDF 31 Oct 2017) | 501 | 500 | 1 (GVKPIL) | 0 |

## What this does not establish

- The two nearest-month-end pairs are not same-day comparisons. Missing symbols there may reflect
  membership changes inside the month, not identity errors. Not interpreted.
- The three missing symbols (SUPREMEINF, TDPOWERSYS, ELDERPHARM, GVKPIL) are unresolved.
  They were not traced to a rename, series change or delisting.
- Symbol presence does not certify a historical symbol-to-ISIN mapping for any constituent.
- Only four dates are covered. Identity for the other 68 PDF months is not checked.
- Corporate-action price adjustment and calendar certification are separate items.

## Trace of the four missing symbols (local data only)

Checked against all four bhavcopy archives (any series) and the staged corporate-action file.

- **GVKPIL:** EQ on 22 Mar 2014, 28 Feb 2015 and 30 Oct 2016, same ISIN INE251H01024. On 19 Oct 2017 it is BE, not EQ. The EQ-only comparison therefore excluded a constituent on that date.
- **SUPREMEINF:** EQ on 28 Feb 2015 and 30 Oct 2016; BE on 22 Mar 2014 and 19 Oct 2017. Same ISIN INE550H01011 in every archive where it appears. The 22 Mar 2014 miss is a series difference.
- **ELDERPHARM:** EQ on 22 Mar 2014, BE on 28 Feb 2015, same ISIN INE975A01015. The 28 Feb 2015 miss is a series difference.
- **TDPOWERSYS:** EQ on 28 Feb 2015, 30 Oct 2016 and 19 Oct 2017, same ISIN INE419M01019. Not present at all in the 22 Mar 2014 archive. The staged corporate-action file has no earlier row explaining this. **Unexplained.**

Correction to the table above: the EQ-only comparison counted BE-series rows as absent. Three of the four
misses are series changes under the same ISIN, not identity gaps. Membership of BE-series constituents
in the PDFs is not covered by the EQ-only check; a series-agnostic comparison is the next step.
