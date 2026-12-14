# OM-27 historical NIFTY 500 constituent PDFs: structural extraction

Date: 2026-12-14. Branch feat/om27-pdf-extraction. Scope: 72 PDFs in
data/nse-historical/constituents-2014-2019 (git-ignored source). Method: Poppler pdftotext 4.06,
`-table` mode, one text file per PDF in data/nse-historical/constituents-table (git-ignored),
then scripts/research/om27/parse_constituent_tables.py (row = symbol, then close, mcap, weight).

## Result

- 72 of 72 files extracted and parsed; no extraction failures.
- Every file has a parsed header date, and every date matches the month in its file name (checked by script).
- No duplicate symbols within any file.
- Index weights total 99.89 to 100.14 per file.
- Suspect unmatched data-like lines: 0 in every file.
- Row counts: 45 files have 501 rows and 27 have 500. The earlier unvalidated line-count proxy
  gave the same split. The nominal index size is not verified here, so the 500 versus 501
  difference is recorded, not interpreted.

## Not certified by this step

- Historical security identity (symbol to ISIN) is not certified.
- Membership is a structural read of a PDF, not an official membership certificate.
- Corporate-action price adjustment and calendar certification are separate items.
- No symbol lists or raw text are committed; they stay in the git-ignored data folder.

## Per-file summary

| File | Header date | Rows | Unique | Weight sum % | Suspect lines |
| --- | --- | ---: | ---: | ---: | ---: |
| cnx500_Apr2014.pdf | April 30, 2014 | 500 | 500 | 100.04 | 0 |
| cnx500_Aug2014.pdf | August 28, 2014 | 500 | 500 | 100.08 | 0 |
| cnx500_Dec2014.pdf | December 31, 2014 | 500 | 500 | 100.08 | 0 |
| cnx500_Feb2014.pdf | February 28, 2014 | 500 | 500 | 100.09 | 0 |
| cnx500_Jan2014.pdf | January 31, 2014 | 500 | 500 | 100.09 | 0 |
| cnx500_Jul2014.pdf | July 31, 2014 | 500 | 500 | 100.07 | 0 |
| cnx500_Jun2014.pdf | June 30, 2014 | 500 | 500 | 99.94 | 0 |
| cnx500_Mar2014.pdf | March 31, 2014 | 500 | 500 | 100.10 | 0 |
| cnx500_May2014.pdf | May 30, 2014 | 500 | 500 | 99.98 | 0 |
| cnx500_Nov2014.pdf | November 28, 2014 | 500 | 500 | 99.99 | 0 |
| cnx500_Oct2014.pdf | October 31, 2014 | 500 | 500 | 100.06 | 0 |
| cnx500_Sep2014.pdf | September 30, 2014 | 500 | 500 | 100.11 | 0 |
| cnx500_Apr2015.pdf | April 30, 2015 | 500 | 500 | 100.14 | 0 |
| cnx500_Aug2015.pdf | August 31, 2015 | 500 | 500 | 100.02 | 0 |
| cnx500_Feb2015.pdf | February 28, 2015 | 500 | 500 | 100.07 | 0 |
| cnx500_Jan2015.pdf | January 30, 2015 | 500 | 500 | 100.04 | 0 |
| cnx500_Jul2015.pdf | July 31, 2015 | 500 | 500 | 100.10 | 0 |
| cnx500_Jun2015.pdf | June 30, 2015 | 500 | 500 | 100.05 | 0 |
| cnx500_Mar2015.pdf | March 31, 2015 | 500 | 500 | 99.96 | 0 |
| cnx500_May2015.pdf | May 29, 2015 | 500 | 500 | 100.06 | 0 |
| cnx500_Sep2015.pdf | September 30, 2015 | 500 | 500 | 99.97 | 0 |
| nifty500_Dec2015.pdf | December 31, 2015 | 500 | 500 | 100.14 | 0 |
| nifty500_Nov2015.pdf | November 30, 2015 | 500 | 500 | 100.09 | 0 |
| nifty500_Oct2015.pdf | October 30, 2015 | 500 | 500 | 100.11 | 0 |
| nifty500_Apr2016.pdf | April 29, 2016 | 501 | 501 | 100.07 | 0 |
| nifty500_Aug2016.pdf | August 31, 2016 | 501 | 501 | 100.03 | 0 |
| nifty500_Dec2016.pdf | December 30, 2016 | 501 | 501 | 100.01 | 0 |
| nifty500_Feb2016.pdf | February 29, 2016 | 500 | 500 | 100.08 | 0 |
| nifty500_Jan2016.pdf | January 29, 2016 | 500 | 500 | 100.03 | 0 |
| nifty500_Jul2016.pdf | July 29, 2016 | 501 | 501 | 99.99 | 0 |
| nifty500_Jun2016.pdf | June 30, 2016 | 501 | 501 | 99.96 | 0 |
| nifty500_Mar2016.pdf | March 31, 2016 | 500 | 500 | 99.98 | 0 |
| nifty500_May2016.pdf | May 31, 2016 | 501 | 501 | 100.12 | 0 |
| nifty500_Nov2016.pdf | November 30, 2016 | 501 | 501 | 100.07 | 0 |
| nifty500_Oct2016.pdf | October 30, 2016 | 501 | 501 | 99.99 | 0 |
| nifty500_Sep2016.pdf | September 30, 2016 | 501 | 501 | 100.04 | 0 |
| NIFTY_500_Aug2017.pdf | August 31, 2017 | 501 | 501 | 100.03 | 0 |
| NIFTY_500_Dec2017.pdf | December 29, 2017 | 501 | 501 | 99.89 | 0 |
| NIFTY_500_Jul2017.pdf | July 31, 2017 | 501 | 501 | 100.03 | 0 |
| NIFTY_500_Nov2017.pdf | November 30, 2017 | 501 | 501 | 100.03 | 0 |
| NIFTY_500_Oct2017.pdf | October 31, 2017 | 501 | 501 | 99.93 | 0 |
| NIFTY_500_Sep2017.pdf | September 29, 2017 | 501 | 501 | 99.96 | 0 |
| nifty500_Apr2017.pdf | April 28, 2017 | 501 | 501 | 100.06 | 0 |
| nifty500_Feb2017.pdf | February 28, 2017 | 501 | 501 | 100.05 | 0 |
| nifty500_Jan2017.pdf | January 31, 2017 | 501 | 501 | 100.05 | 0 |
| nifty500_Jun2017.pdf | June 30, 2017 | 501 | 501 | 100.09 | 0 |
| nifty500_Mar2017.pdf | March 31, 2017 | 501 | 501 | 100.03 | 0 |
| nifty500_May2017.pdf | May 31, 2017 | 501 | 501 | 99.95 | 0 |
| NIFTY_500_Apr2018.pdf | April 30, 2018 | 501 | 501 | 99.90 | 0 |
| NIFTY_500_Aug2018.pdf | August 31, 2018 | 501 | 501 | 100.02 | 0 |
| NIFTY_500_Dec2018.pdf | December 31, 2018 | 501 | 501 | 99.95 | 0 |
| NIFTY_500_Feb2018.pdf | February 28, 2018 | 501 | 501 | 99.91 | 0 |
| NIFTY_500_Jan2018.pdf | January 31, 2018 | 501 | 501 | 100.01 | 0 |
| NIFTY_500_Jul2018.pdf | July 31, 2018 | 501 | 501 | 99.96 | 0 |
| NIFTY_500_Jun2018.pdf | June 29, 2018 | 501 | 501 | 100.02 | 0 |
| NIFTY_500_Mar2018.pdf | March 28, 2018 | 501 | 501 | 99.95 | 0 |
| NIFTY_500_May2018.pdf | May 31, 2018 | 501 | 501 | 100.08 | 0 |
| NIFTY_500_Nov2018.pdf | November 30, 2018 | 501 | 501 | 100.12 | 0 |
| NIFTY_500_Oct2018.pdf | October 31, 2018 | 501 | 501 | 100.00 | 0 |
| NIFTY_500_Sep2018.pdf | September 28, 2018 | 501 | 501 | 100.05 | 0 |
| NIFTY_500_Apr2019.pdf | April 30, 2019 | 501 | 501 | 100.01 | 0 |
| NIFTY_500_Aug2019.pdf | August 30, 2019 | 501 | 501 | 99.92 | 0 |
| NIFTY_500_Dec2019.pdf | December 31, 2019 | 501 | 501 | 100.03 | 0 |
| NIFTY_500_Feb2019.pdf | February 28, 2019 | 501 | 501 | 99.91 | 0 |
| NIFTY_500_Jan2019.pdf | January 31, 2019 | 501 | 501 | 100.00 | 0 |
| NIFTY_500_Jul2019.pdf | July 31, 2019 | 501 | 501 | 100.02 | 0 |
| NIFTY_500_Jun2019.pdf | June 28, 2019 | 501 | 501 | 99.91 | 0 |
| NIFTY_500_Mar2019.pdf | March 29, 2019 | 501 | 501 | 100.02 | 0 |
| NIFTY_500_May2019.pdf | May 31, 2019 | 501 | 501 | 100.00 | 0 |
| NIFTY_500_Nov2019.pdf | November 29, 2019 | 501 | 501 | 100.06 | 0 |
| NIFTY_500_Oct2019.pdf | October 31, 2019 | 501 | 501 | 99.97 | 0 |
| NIFTY_500_Sep2019.pdf | September 30, 2019 | 501 | 501 | 100.00 | 0 |
