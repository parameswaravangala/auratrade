"""OM-27 local adapter for AuraTrade's PR #238 parse bundle. No network/DB writes.
All output is aggregate diagnostic; never grants scientific acceptance.
"""
import argparse
import csv
import hashlib
import io
import json
from collections import Counter, defaultdict
from datetime import date, timedelta
from pathlib import Path
from replay import replay, START, END, HEX, day

MONTHS = [f'{y}-{m:02}' for y in range(2014,2020) for m in range(1,13)]
EXPECTED = dict(zip(range(2014,2020), (244,248,247,248,246,245)))


def sha(raw): return hashlib.sha256(raw).hexdigest()


def require(ok, message):
    if not ok: raise ValueError(message)


def read(path):
    require(not path.is_symlink() and path.is_file(), 'missing or nonregular input')
    return path.read_bytes()


def csv_rows(raw):
    reader = csv.DictReader(io.StringIO(raw.decode('utf-8-sig'), newline=''), strict=True)
    require(reader.fieldnames and len(set(reader.fieldnames)) == len(reader.fieldnames), 'invalid CSV header')
    rows = list(reader)
    require(all(None not in r and None not in r.values() for r in rows), 'invalid CSV width')
    return rows


def calendar(raw):
    holidays, special, covers = set(), set(), set()
    for line in raw.decode('utf-8-sig').splitlines():
        if not line.strip() or line.lstrip().startswith('#'): continue
        fields=next(csv.reader([line], strict=True))
        kind, value=fields[:2]
        # Public calendar configuration only, not a market-data dataset.
        if kind == 'COVERS':
            y=int(value)
            if y in EXPECTED:
                require(y not in covers, 'duplicate COVERS'); covers.add(y)
        elif kind in ('HOLIDAY','SPECIAL'):
            d=date.fromisoformat(value)
            if START<=d<=END:
                bucket=holidays if kind=='HOLIDAY' else special
                require(d not in bucket, 'duplicate calendar exception'); bucket.add(d)
        else: raise ValueError('unknown calendar row')
    require(covers==set(EXPECTED),'missing calendar years')
    days=[START+timedelta(days=i) for i in range((END-START).days+1)]
    sessions=[d for d in days if d in special or (d.weekday()<5 and d not in holidays)]
    require(Counter(d.year for d in sessions)==EXPECTED,'calendar count discrepancy')
    return sessions


def parse_bundle(folder, staging_raw):
    man_raw=read(folder/'parse-manifest.json'); man=json.loads(man_raw)
    row_raw=read(folder/'rows.jsonl'); sum_raw=read(folder/'monthly-summary.csv')
    require(sha(row_raw)==man['rows_sha256'] and sha(sum_raw)==man['summary_sha256'],'parse output fingerprint mismatch')
    summaries=csv_rows(sum_raw)
    require([r['month'] for r in summaries]==MONTHS and man['months']==MONTHS,'incomplete snapshot months')
    staging={}
    for line in staging_raw.decode('utf-8-sig').splitlines():
        if not line.strip() or line.startswith('#'): continue
        digest,size,path=line.split(None,2)
        require(path not in staging and HEX.fullmatch(digest) and int(size)>0,'invalid staging manifest')
        staging[path]=digest
    by_month={r['month']:r for r in summaries}; symbols=defaultdict(set); positions=set()
    for r in summaries:
        m=r['month']; d=day(r['header_date']); fn=r['file']; digest=r['pdf_sha256']
        require(d.isoformat()[:7]==m and Path(fn).name==fn and HEX.fullmatch(digest),'invalid snapshot lineage')
        require(man['pdf_sha256'].get(fn)==digest==staging.get('constituents-2014-2019/'+fn),'PDF digest mismatch')
        require(int(r['rows']) in (500,501) and int(r['pages'])>0,'unexpected snapshot shape')
    for line in row_raw.decode('utf-8').splitlines():
        r=json.loads(line); m=r['month']; s=by_month[m]; sym=r['symbol']; p=int(r['page']); l=int(r['line'])
        require(r['file']==s['file'] and isinstance(sym,str) and bool(sym) and 1<=p<=int(s['pages']) and l>=1,'invalid row lineage')
        require((m,p,l) not in positions and sym not in symbols[m],'duplicate snapshot row')
        positions.add((m,p,l)); symbols[m].add(sym)
    for m,s in by_month.items(): require(len(symbols[m])==int(s['rows'])==man['rows_per_month'][m],'snapshot count mismatch')
    require(len(positions)==man['total_rows']==36045,'snapshot total discrepancy')
    return by_month,symbols,sha(man_raw)


def run(root, calendar_file, identity_file=None, ledger_file=None, observed_file=None):
    sessions=calendar(read(calendar_file)); session_set=set(sessions)
    summary,symbols,manifest_digest=parse_bundle(root/'constituent-parse',read(root/'MANIFEST.txt'))
    require(all(day(s['header_date']) in session_set for s in summary.values()),'snapshot date not a session')
    result={'status':'UNVERIFIED_DENOMINATOR','sessions':len(sessions),'snapshot_months':len(summary),
            'snapshot_rows':sum(map(len,symbols.values())), 'parse_manifest_sha256':manifest_digest,
            'calendar_authority':'repository date-level reference; not independently attested',
            'blockers':[]}
    if identity_file is None: result['blockers'].append('dated identity mapping unavailable')
    if ledger_file is None: result['blockers'].append('pre-window anchor and normalized event ledger unavailable')
    if observed_file is None: result['blockers'].append('source-separated observed security keys unavailable')
    if identity_file is None or ledger_file is None: return result
    # Explicit dated stable IDs, not ticker-based carry-forward. Local mapping must be separately reviewed.
    mapping={}
    for r in csv_rows(read(identity_file)):
        d=day(r['date']); sym=r['printed_symbol']; key=(d,sym)
        require(d in session_set and key not in mapping and bool(r['security_id']) and HEX.fullmatch(r['sha256']),'invalid identity mapping')
        mapping[key]=r['security_id']
    snapshots=[]; missing=0
    expected_keys={(day(s['header_date']),sym) for m,s in summary.items() for sym in symbols[m]}
    require(set(mapping)<=expected_keys,'identity mapping contains non-snapshot rows')
    for m,s in summary.items():
        d=day(s['header_date']); ids=[mapping.get((d,sym)) for sym in symbols[m]]
        missing+=ids.count(None)
        if None in ids: continue
        require(len(set(ids))==len(ids),'ambiguous snapshot security identity')
        snapshots.append({'as_of':d.isoformat(),'members':sorted(ids),'source_id':s['file'],'sha256':s['pdf_sha256']})
    result['unmapped_snapshot_rows']=missing
    if missing:
        result['blockers'].append('identity mapping incomplete'); return result
    ledger=json.loads(read(ledger_file)); require(ledger['partition']=='development','invalid ledger partition')
    require(set(ledger)<= {'partition','anchor','events','coverage'},'unexpected ledger fields')
    doc={**ledger,'sessions':[d.isoformat() for d in sessions],'snapshots':snapshots}
    if observed_file is not None:
        obs=json.loads(read(observed_file)); require(set(obs)=={'observed_sources','observed_keys'},'invalid observation envelope')
        doc.update(obs)
    result['replay']=replay(doc)
    result['blockers'].append('independent authority, historical eligibility and price basis not certified')
    return result


def main():
    p=argparse.ArgumentParser(description=__doc__); p.add_argument('--root',type=Path,required=True);p.add_argument('--calendar',type=Path,required=True)
    for n in ('identity','ledger','observed'): p.add_argument('--'+n,type=Path)
    a=p.parse_args()
    try: print(json.dumps(run(a.root,a.calendar,a.identity,a.ledger,a.observed),indent=2,sort_keys=True))
    except (ValueError,KeyError,OSError,TypeError,IndexError):
        p.exit(1,'FAILED: input missing, malformed or inconsistent; inspect local input contracts.\n')

if __name__=='__main__': main()
