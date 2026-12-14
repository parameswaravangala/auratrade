import csv, io, json, tempfile, unittest
from pathlib import Path
from collections import Counter
from datetime import date
from adapter import calendar, run, sha, MONTHS, EXPECTED

# Development calendar configuration transcribed from AuraTrade main 6f6b3aef.
HOLIDAYS={2014:'0227 0317 0408 0414 0418 0424 0501 0729 0815 0829 1002 1003 1006 1015 1024 1104 1106 1225',2015:'0126 0217 0306 0402 0403 0414 0501 0917 0925 1002 1022 1112 1125 1225',2016:'0126 0307 0324 0325 0414 0415 0419 0706 0815 0905 0913 1011 1012 1031 1114',2017:'0126 0224 0313 0404 0414 0501 0626 0815 0825 1002 1020 1225',2018:'0126 0213 0302 0329 0330 0501 0815 0822 0913 0920 1002 1018 1107 1108 1123 1225',2019:'0304 0321 0417 0419 0501 0605 0812 0815 0902 0910 1002 1008 1028 1112 1225 0429 1021'}
SPECIAL={2014:'0322 1023',2015:'0228 1111',2016:'1030',2017:'1019',2018:'1107',2019:'1027'}
CAL=('\n'.join([f'COVERS,{y}' for y in EXPECTED]+[f'{kind},{y}-{s[:2]}-{s[2:]},test' for kind, mapping in [('HOLIDAY',HOLIDAYS),('SPECIAL',SPECIAL)] for y, codes in mapping.items() for s in codes.split()])+'\n').encode()

def write_csv(path, rows):
    with path.open('w',encoding='utf-8',newline='') as f:
        w=csv.DictWriter(f,fieldnames=list(rows[0])); w.writeheader(); w.writerows(rows)

class AdapterTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name); self.cal=self.root/'calendar.csv'; self.cal.write_bytes(CAL)
        self.folder=self.root/'constituent-parse'; self.folder.mkdir()
        sessions=calendar(CAL); summaries=[]; rows=[]; staging=[]; identity=[]
        for i,m in enumerate(MONTHS):
            d=max(d for d in sessions if d.isoformat()[:7]==m).isoformat(); n=500 if i<27 else 501
            fn=m+'.pdf'; digest=sha(fn.encode()); staging.append(f'{digest} 1 constituents-2014-2019/{fn}')
            summaries.append(dict(month=m,file=fn,header_date=d,pages=19,rows=n,pdf_sha256=digest))
            for j in range(n):
                sym=f'S{j:03}'; rows.append(dict(month=m,file=fn,symbol=sym,page=1,line=j+1))
                identity.append(dict(date=d,printed_symbol=sym,security_id=sym,sha256=digest))
        (self.root/'MANIFEST.txt').write_text('\n'.join(staging),encoding='utf-8')
        self.rows=self.folder/'rows.jsonl'; self.rows.write_text('\n'.join(map(json.dumps,rows))+'\n',encoding='utf-8')
        summ=self.folder/'monthly-summary.csv'; write_csv(summ,summaries)
        man=dict(rows_sha256=sha(self.rows.read_bytes()),summary_sha256=sha(summ.read_bytes()),months=MONTHS,pdf_sha256={s['file']:s['pdf_sha256'] for s in summaries},rows_per_month={s['month']:s['rows'] for s in summaries},total_rows=len(rows))
        (self.folder/'parse-manifest.json').write_text(json.dumps(man),encoding='utf-8')
        self.identity=self.root/'identity.csv'; write_csv(self.identity,identity)
        self.ledger=self.root/'ledger.json'; self.ledger.write_text(json.dumps(dict(partition='development',anchor=dict(as_of='2013-12-31',available_from='2013-12-31',members=[f'S{j:03}' for j in range(500)],source_id='synthetic-anchor',sha256='a'*64),events=[dict(event_id='e',revision=1,effective='2016-04-01',available_from='2016-03-31',security_id='S500',direction='ADD',source_id='synthetic-event',sha256='b'*64)],coverage=[dict(start='2014-01-01',end='2019-12-31',source_id='synthetic-coverage',sha256='c'*64)])),encoding='utf-8')
    def test_calendar(self):
        s=calendar(CAL); self.assertEqual(len(s),1478); self.assertEqual(Counter(d.year for d in s),EXPECTED); self.assertIn(date(2018,11,7),s)
    def test_calendar_gap(self):
        with self.assertRaises(ValueError): calendar(CAL.replace(b'COVERS,2014\n',b''))
    def test_preflight(self):
        r=run(self.root,self.cal); self.assertEqual(r['snapshot_rows'],36045); self.assertEqual(len(r['blockers']),3); self.assertNotIn('replay',r)
    def test_tamper(self):
        with self.rows.open('ab') as f: f.write(b' ')
        with self.assertRaisesRegex(ValueError,'fingerprint'): run(self.root,self.cal)
    def test_staging_mismatch(self):
        p=self.root/'MANIFEST.txt'; p.write_text(p.read_text().replace('constituents-2014-2019/2014-01.pdf','different/2014-01.pdf'))
        with self.assertRaisesRegex(ValueError,'PDF digest'): run(self.root,self.cal)
    def test_full_synthetic(self):
        r=run(self.root,self.cal,self.identity,self.ledger)
        self.assertEqual(r['replay']['snapshot_comparisons'],{'MATCH':72}); self.assertEqual(r['replay']['session_states'],{'CANDIDATE':1478}); self.assertEqual(r['status'],'UNVERIFIED_DENOMINATOR')
    def test_incomplete_identity(self):
        lines=self.identity.read_text().splitlines(); self.identity.write_text('\n'.join(lines[:-1])+'\n')
        r=run(self.root,self.cal,self.identity,self.ledger); self.assertEqual(r['unmapped_snapshot_rows'],1); self.assertNotIn('replay',r)
    def test_duplicate_identity(self):
        lines=self.identity.read_text().splitlines(); self.identity.write_text('\n'.join(lines+[lines[1]])+'\n')
        with self.assertRaisesRegex(ValueError,'identity'): run(self.root,self.cal,self.identity,self.ledger)

if __name__=='__main__': unittest.main()
