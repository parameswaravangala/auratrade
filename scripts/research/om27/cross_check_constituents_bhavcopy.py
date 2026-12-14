import json, zipfile, csv, io, collections
parsed = json.load(open('data/nse-historical/parsed.json'))
pairs = [
  ('cm22MAR2014bhav.csv.zip', 'cnx500_Mar2014', '2014-03-22', 'nearest month-end (PDF 2014-03-31)'),
  ('cm28FEB2015bhav.csv.zip', 'cnx500_Feb2015', '2015-02-28', 'exact date'),
  ('cm30OCT2016bhav.csv.zip', 'nifty500_Oct2016', '2016-10-30', 'exact date'),
  ('cm19OCT2017bhav.csv.zip', 'NIFTY_500_Oct2017', '2017-10-19', 'nearest month-end (PDF 2017-10-31)'),
]
for z, pdf, day, note in pairs:
    with zipfile.ZipFile('data/nse-historical/bhavcopy-samples/' + z) as zf:
        rows = list(csv.DictReader(io.TextIOWrapper(zf.open(zf.namelist()[0]), encoding='utf-8')))
    rows = [{k.strip(): (v or '').strip() for k, v in r.items()} for r in rows]
    eq = [r for r in rows if r['SERIES'] == 'EQ']
    sym_isin = collections.defaultdict(set)
    for r in eq:
        sym_isin[r['SYMBOL']].add(r['ISIN'])
    multi = {s: i for s, i in sym_isin.items() if len(i) > 1}
    eq_syms = set(sym_isin)
    pdf_syms = parsed[pdf]['symbols']
    present = [s for s in pdf_syms if s in eq_syms]
    missing = [s for s in pdf_syms if s not in eq_syms]
    print(f"{z} | PDF {pdf} ({note}) | pdf_rows={len(pdf_syms)} eq_rows_in_archive={len(eq)} "
          f"eq_symbols={len(eq_syms)} | pdf_in_archive={len(present)} pdf_missing={len(missing)} "
          f"| symbols_with_multiple_isin_in_archive={len(multi)}")
    print('   missing sample:', missing[:25])
