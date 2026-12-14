import unittest
from copy import deepcopy
from replay import replay

H='a'*64

def ref(**k): return dict(source_id='synthetic',sha256=H,**k)

def fixture():
    return dict(partition='development',sessions=['2014-01-02','2014-01-03','2014-01-06','2014-01-07'],
        anchor=ref(as_of='2013-12-31',available_from='2014-01-02',members=['A','B']),events=[],snapshots=[],
        coverage=[ref(start='2014-01-02',end='2014-01-07')])

def event(id,rev,eff,avail,sec,direction):
    return ref(event_id=id,revision=rev,effective=eff,available_from=avail,security_id=sec,direction=direction)

class ReplayTests(unittest.TestCase):
    def test_candidate_never_certified(self):
        r=replay(fixture()); self.assertEqual(r['candidate_member_sessions'],8); self.assertEqual(r['status'],'UNVERIFIED_DENOMINATOR')
    def test_no_availability_no_candidate(self):
        f=fixture(); f['anchor']['available_from']=None; self.assertEqual(replay(f)['session_states'],{'UNKNOWN':4})
    def test_no_coverage_even_with_matching_snapshot(self):
        f=fixture(); f['coverage']=[]; f['snapshots']=[ref(as_of='2014-01-07',members=['A','B'])]; self.assertEqual(replay(f)['session_states'],{'UNKNOWN':4})
    def test_amended_pair(self):
        f=fixture(); f['events']=[event('x',1,'2014-01-07','2014-01-02','A','REMOVE'),event('x',2,'2014-01-03','2014-01-03','A','REMOVE'),event('y',1,'2014-01-07','2014-01-02','C','ADD'),event('y',2,'2014-01-03','2014-01-03','C','ADD')]; f['snapshots']=[ref(as_of='2014-01-07',members=['B','C'])]; r=replay(f); self.assertEqual(r['session_states'],{'CANDIDATE':4}); self.assertEqual(r['snapshot_comparisons'],{'MATCH':1})
    def test_same_month_reversal(self):
        f=fixture(); f['events']=[event('a',1,'2014-01-03','2014-01-02','C','ADD'),event('b',1,'2014-01-06','2014-01-03','C','REMOVE')]; r=replay(f); self.assertEqual([x['candidate_members'] for x in r['daily']],[2,3,2,2])
    def test_late_event(self):
        f=fixture(); f['events']=[event('a',1,'2014-01-03','2014-01-06','C','ADD')]; self.assertEqual(replay(f)['daily'][1]['status'],'UNKNOWN')
    def test_snapshot_conflict_persists(self):
        f=fixture(); f['snapshots']=[ref(as_of='2014-01-03',members=['A','C'])]; self.assertEqual(replay(f)['session_states'],{'CANDIDATE':1,'CONFLICT':3})
    def test_duplicate_event(self):
        f=fixture(); f['events']=[event('a',1,'2014-01-03','2014-01-02','C','ADD'),event('a',1,'2014-01-03','2014-01-02','C','ADD')]; self.assertRaises(ValueError,replay,f)
    def test_restricted_refused(self):
        f=fixture(); f['sessions'].append('2020-01-01'); self.assertRaises(ValueError,replay,f)
    def test_source_gaps_not_spliced(self):
        f=fixture(); f['observed_sources']=['UPSTOX','NSE_RAW']; f['observed_keys']=[dict(date='2014-01-02',security_id='A',source='UPSTOX'),dict(date='2014-01-02',security_id='B',source='NSE_RAW')]; r=replay(f)
        self.assertEqual(r['candidate_gap_by_source']['UPSTOX']['missing'],7); self.assertEqual(r['candidate_gap_by_source']['NSE_RAW']['missing'],7)
    def test_duplicate_keys_not_unique(self):
        f=fixture(); b=dict(date='2014-01-02',security_id='A',source='UPSTOX'); f['observed_keys']=[b,b]; self.assertEqual(replay(f)['candidate_gap_by_source']['UPSTOX']['duplicate'],1)
    def test_order_independent(self):
        f=fixture(); f['events']=[event('a',1,'2014-01-03','2014-01-02','C','ADD'),event('b',1,'2014-01-06','2014-01-03','C','REMOVE')]; g=deepcopy(f); g['events'].reverse(); self.assertEqual(replay(f),replay(g))

if __name__=='__main__': unittest.main()
