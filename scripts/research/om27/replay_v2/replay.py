"""Offline OM-27 membership evidence reconciliation. Aggregate diagnostics only.
No authority, signing, data export, database access, or scientific acceptance.
"""
import argparse
import json
import re
from collections import Counter, defaultdict
from datetime import date
from pathlib import Path

START, END = date(2014,1,1), date(2019,12,31)
HEX = re.compile(r'[0-9a-f]{64}')


def day(s):
    d = date.fromisoformat(s)
    if d.isoformat() != s or d > END:
        raise ValueError('invalid or outside development date')
    return d


def source(r):
    if not r.get('source_id') or not HEX.fullmatch(r.get('sha256','')):
        raise ValueError('missing evidence reference')


def members(r):
    a = r['members']
    if not isinstance(a,list) or not a or any(not isinstance(x,str) or not x for x in a) or len(set(a)) != len(a):
        raise ValueError('invalid member set')
    return set(a)


def replay(doc):
    if doc.get('partition') != 'development':
        raise ValueError('development input required')
    sessions = [day(s) for s in doc['sessions']]
    if not sessions or sessions != sorted(set(sessions)) or sessions[0] < START:
        raise ValueError('invalid calendar')
    dates = set(sessions)
    anchor = doc['anchor']; source(anchor)
    asof = day(anchor['as_of']); avail = day(anchor['available_from']) if anchor.get('available_from') else None
    if asof >= sessions[0] or (avail and avail < asof):
        raise ValueError('invalid pre-window anchor')
    initial = members(anchor)
    groups = defaultdict(list)
    for e in doc['events']:
        source(e)
        effective = day(e['effective']); known = day(e['available_from']) if e.get('available_from') else None
        if effective not in dates or e['direction'] not in ('ADD','REMOVE') or not e.get('security_id') or not e.get('event_id'):
            raise ValueError('invalid event')
        if type(e['revision']) is not int or e['revision'] < 1:
            raise ValueError('invalid revision')
        groups[e['event_id']].append((e['revision'],effective,known,e['security_id'],e['direction']))
    for revisions in groups.values():
        revisions.sort(key=lambda r:r[0]); nums=[r[0] for r in revisions]
        if nums != list(range(1,len(nums)+1)) or len({r[3:] for r in revisions}) != 1:
            raise ValueError('invalid revision chain')
        known = [r[2] for r in revisions if r[2] is not None]
        if known != sorted(known):
            raise ValueError('nonmonotonic revision availability')
    snapshots = {}
    for s in doc['snapshots']:
        source(s); d = day(s['as_of'])
        if d not in dates or d in snapshots: raise ValueError('invalid snapshot')
        snapshots[d] = members(s)
    # Coverage assertions are independently supplied input evidence, never inferred
    # from endpoint agreement. This program does not authenticate these assertions.
    coverage=set()
    for c in doc.get('coverage',[]):
        source(c); lo,hi=day(c['start']),day(c['end'])
        if lo>hi: raise ValueError('invalid coverage interval')
        coverage.update(d for d in sessions if lo<=d<=hi)
    counts=Counter(); annual=defaultdict(Counter); snap=Counter(); expected=0
    diagnostics=[]
    observed=defaultdict(Counter)
    for b in doc.get('observed_keys',[]):
        d=day(b['date']); security=b['security_id']; src=b['source']
        if d not in dates or not security or not src: raise ValueError('invalid observed key')
        observed[src][(d,security)]+=1
    declared_sources=doc.get('observed_sources',[])
    if len(set(declared_sources)) != len(declared_sources) or any(not isinstance(x,str) or not x for x in declared_sources):
        raise ValueError('invalid source list')
    for src in declared_sources: observed[src]
    gaps={src:Counter() for src in observed}
    coverage_prefix=True; earlier_snapshot_conflict=False
    for d in sessions:
        active=set(initial); reasons=set(); applicable=defaultdict(list)
        if avail is None or avail>d: reasons.add('ANCHOR_AVAILABILITY_UNKNOWN')
        coverage_prefix = coverage_prefix and d in coverage
        if not coverage_prefix: reasons.add('EVENT_COVERAGE_UNKNOWN')
        for revs in groups.values():
            known=[r for r in revs if r[2] is not None and r[2]<=d]
            latest=known[-1] if known else None
            # Unknown or late evidence that could affect the state makes the
            # retrospective diagnostic uncertain; never apply it as a feature.
            if any(r[1]<=d and (r[2] is None or r[2]>d) and (latest is None or r[0]>latest[0]) for r in revs):
                reasons.add('LATE_OR_UNKNOWN_EVENT')
            if latest and latest[1]<=d: applicable[latest[1]].append(latest)
        for eff, batch in sorted(applicable.items()):
            keys=[r[3] for r in batch]
            if len(set(keys))!=len(keys): reasons.add('EVENT_CONFLICT'); continue
            for _,_,_,security,direction in batch:
                if (direction=='ADD') == (security in active):
                    reasons.add('EVENT_CONFLICT'); continue
                if direction=='ADD': active.add(security)
                else: active.remove(security)
        if d in snapshots:
            match=active==snapshots[d]; snap['MATCH' if match else 'MISMATCH']+=1
            if not match: reasons.add('SNAPSHOT_CONFLICT')
        # A conflicting earlier snapshot remains unresolved; never silently reset.
        if earlier_snapshot_conflict: reasons.add('EARLIER_SNAPSHOT_CONFLICT')
        earlier_snapshot_conflict = earlier_snapshot_conflict or 'SNAPSHOT_CONFLICT' in reasons
        status='CONFLICT' if any('CONFLICT' in r for r in reasons) else 'UNKNOWN' if reasons else 'CANDIDATE'
        counts[status]+=1; annual[d.year][status]+=1
        if status=='CANDIDATE':
            expected+=len(active)
            for src, keys in observed.items():
                g=gaps[src]
                g['candidate_expected']+=len(active)
                for security in active:
                    n=keys[d,security]
                    g['unique_observed' if n==1 else 'duplicate' if n>1 else 'missing']+=1
        diagnostics.append({'date':d.isoformat(),'status':status,'candidate_members':len(active),'reasons':sorted(reasons)})
    return {'status':'UNVERIFIED_DENOMINATOR','sessions':len(sessions),'session_states':dict(counts),
            'annual':dict(annual),'snapshot_comparisons':dict(snap),'candidate_member_sessions':expected,
            'candidate_gap_by_source':{src:dict(g) for src,g in sorted(gaps.items())},
            'daily':diagnostics,'limitations':['Membership only; historical ISIN/series and trade eligibility not certified.',
            'Coverage and source references are input claims, not authenticated. No scientific acceptance.']}


def main():
    p=argparse.ArgumentParser(description=__doc__); p.add_argument('input',type=Path); args=p.parse_args()
    print(json.dumps(replay(json.loads(args.input.read_text(encoding='utf-8'))),sort_keys=True,indent=2))

if __name__=='__main__': main()
