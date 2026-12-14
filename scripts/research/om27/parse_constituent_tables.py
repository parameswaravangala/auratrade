import re, sys, glob, os, json
from collections import Counter
src = sys.argv[1]
row = re.compile(r'^\s*([A-Z0-9][A-Z0-9&.\-]*)\s+(.+?)\s+(\d[\d,]*\.\d+|\d[\d,]*)\s+(\d[\d,]*)\s+(\d+\.\d+)\s*$')
out = {}
for path in sorted(glob.glob(os.path.join(src, '*.txt'))):
    name = os.path.basename(path)[:-4]
    rows, suspects, dates = [], [], []
    with open(path, encoding='utf-8', errors='replace') as fh:
        for line in fh:
            s = line.rstrip('\n')
            m = row.match(s)
            if m:
                rows.append((m.group(1), m.group(3), m.group(4), m.group(5)))
                continue
            if re.search(r'(January|February|March|April|May|June|July|August|September|October|November|December) \d{1,2}, \d{4}', s):
                dates.append(s.strip())
            elif re.match(r'^\s*[A-Z0-9&.\-]+\s+\S', s) and re.search(r'\d+\.\d+\s*$', s):
                suspects.append(s.strip())
    syms = [r[0] for r in rows]
    dup = [k for k, v in Counter(syms).items() if v > 1]
    wsum = sum(float(r[3]) for r in rows)
    out[name] = dict(rows=len(rows), unique=len(set(syms)), dup=dup, weight_sum=round(wsum, 2),
                     date=dates[0] if dates else None, suspects=suspects[:5], nsuspect=len(suspects),
                     symbols=syms)
json.dump(out, open(os.path.join(src, '..', 'parsed.json'), 'w'), indent=1)
for k in sorted(out):
    v = out[k]
    print(f"{k:28s} rows={v['rows']:4d} uniq={v['unique']:4d} wsum={v['weight_sum']:7.2f} suspect={v['nsuspect']} dup={v['dup'][:3]} date={v['date']}")
