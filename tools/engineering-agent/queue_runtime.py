"""Durable, single-host engineering work queue; Python 3.11+."""
import argparse
import json
import sqlite3
import time
import uuid
from contextlib import contextmanager

SCHEMA = """
CREATE TABLE IF NOT EXISTS jobs (
 id TEXT PRIMARY KEY, description TEXT NOT NULL, priority INTEGER NOT NULL,
 status TEXT NOT NULL DEFAULT 'queued', attempts INTEGER NOT NULL DEFAULT 0,
 max_attempts INTEGER NOT NULL DEFAULT 3, available_at REAL NOT NULL,
 lease_token TEXT, lease_until REAL, evidence TEXT, last_error TEXT,
 CHECK(status IN ('queued','running','done','dead'))
);
CREATE TABLE IF NOT EXISTS events (
 seq INTEGER PRIMARY KEY AUTOINCREMENT, job_id TEXT NOT NULL REFERENCES jobs(id),
 kind TEXT NOT NULL, at REAL NOT NULL, detail TEXT NOT NULL
);
"""

class Queue:
    def __init__(self, path):
        self.db = sqlite3.connect(path, timeout=30, isolation_level=None)
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA foreign_keys=ON")
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA synchronous=FULL")
        self.db.executescript(SCHEMA)

    @contextmanager
    def transaction(self):
        self.db.execute("BEGIN IMMEDIATE")
        try:
            yield
            self.db.execute("COMMIT")
        except BaseException:
            self.db.execute("ROLLBACK")
            raise

    def event(self, job, kind, detail, now):
        self.db.execute("INSERT INTO events(job_id,kind,at,detail) VALUES(?,?,?,?)",
                        (job,kind,now,detail))

    def enqueue(self, job, description, priority=0, max_attempts=3, now=None):
        now = time.time() if now is None else now
        if not job.strip() or not description.strip() or max_attempts < 1:
            raise ValueError("invalid job")
        with self.transaction():
            existing = self.db.execute("SELECT * FROM jobs WHERE id=?", (job,)).fetchone()
            if existing:
                if (existing["description"],existing["priority"],existing["max_attempts"]) != (description,priority,max_attempts):
                    raise ValueError("job ID reused with different configuration")
                return False
            self.db.execute("INSERT INTO jobs(id,description,priority,max_attempts,available_at) VALUES(?,?,?,?,?)",
                            (job,description,priority,max_attempts,now))
            self.event(job,"queued",description,now)
            return True

    def claim(self, lease_seconds=300, now=None):
        if lease_seconds <= 0:
            raise ValueError("lease must be positive")
        now = time.time() if now is None else now
        with self.transaction():
            expired = self.db.execute("SELECT * FROM jobs WHERE status='running' AND lease_until<=?", (now,)).fetchall()
            for job in expired:
                state = "dead" if job["attempts"] >= job["max_attempts"] else "queued"
                self.db.execute("UPDATE jobs SET status=?,lease_token=NULL,lease_until=NULL,available_at=?,last_error=? WHERE id=?",
                                (state,now,"lease expired",job["id"]))
                self.event(job["id"],state,"lease expired; reconcile external side effects before retry",now)
            job = self.db.execute("SELECT * FROM jobs WHERE status='queued' AND available_at<=? ORDER BY priority DESC,available_at,id LIMIT 1", (now,)).fetchone()
            if job is None:
                return None
            token = uuid.uuid4().hex
            self.db.execute("UPDATE jobs SET status='running',attempts=attempts+1,lease_token=?,lease_until=? WHERE id=?",
                            (token,now+lease_seconds,job["id"]))
            self.event(job["id"],"claimed",token,now)
            return dict(self.db.execute("SELECT * FROM jobs WHERE id=?", (job["id"],)).fetchone())

    def heartbeat(self, job, token, lease_seconds=300, now=None):
        now = time.time() if now is None else now
        if lease_seconds <= 0:
            raise ValueError("lease must be positive")
        with self.transaction():
            self._owned(job,token,now)
            self.db.execute("UPDATE jobs SET lease_until=? WHERE id=?", (now+lease_seconds,job))
            self.event(job,"heartbeat","lease renewed",now)

    def _owned(self, job, token, now):
        row = self.db.execute("SELECT * FROM jobs WHERE id=? AND status='running' AND lease_token=? AND lease_until>?",
                              (job,token,now)).fetchone()
        if row is None:
            raise ValueError("stale or invalid lease")
        return row

    def finish(self, job, token, evidence=None, error=None, now=None):
        now = time.time() if now is None else now
        if bool(evidence and evidence.strip()) == bool(error and error.strip()):
            raise ValueError("supply exactly one nonblank evidence or error")
        with self.transaction():
            row = self._owned(job,token,now)
            if evidence:
                state, available = "done", now
            else:
                state = "dead" if row["attempts"] >= row["max_attempts"] else "queued"
                available = now + min(3600, 30 * 2 ** min(row["attempts"]-1, 7))
            self.db.execute("UPDATE jobs SET status=?,available_at=?,lease_token=NULL,lease_until=NULL,evidence=?,last_error=? WHERE id=?",
                            (state,available,evidence,error,job))
            self.event(job,state,evidence or error,now)

    def status(self):
        return [dict(r) for r in self.db.execute("SELECT id,description,status,attempts,max_attempts,available_at,lease_until,evidence,last_error FROM jobs ORDER BY priority DESC,id")]

    def close(self):
        self.db.close()

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--db", required=True)
    sub = p.add_subparsers(dest="cmd", required=True)
    add = sub.add_parser("enqueue")
    add.add_argument("id")
    add.add_argument("description")
    add.add_argument("--priority",type=int,default=0)
    sub.add_parser("claim")
    sub.add_parser("status")
    renew = sub.add_parser("heartbeat")
    renew.add_argument("id")
    renew.add_argument("token")
    finish = sub.add_parser("finish")
    finish.add_argument("id")
    finish.add_argument("token")
    group = finish.add_mutually_exclusive_group(required=True)
    group.add_argument("--evidence")
    group.add_argument("--error")
    a = p.parse_args()
    q = Queue(a.db)
    try:
        if a.cmd == "enqueue":
            out = q.enqueue(a.id,a.description,a.priority)
        elif a.cmd == "claim":
            out = q.claim()
        elif a.cmd == "status":
            out = q.status()
        elif a.cmd == "heartbeat":
            out = q.heartbeat(a.id,a.token)
        else:
            out = q.finish(a.id,a.token,a.evidence,a.error)
        print(json.dumps(out))
    finally:
        q.close()

if __name__ == "__main__":
    main()
