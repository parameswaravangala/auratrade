"""Validate inert code-change proposals against an independently supplied allowlist."""
import hashlib
import json
import re
from source_scope import proposal_path
from pathlib import PurePosixPath
from planner import unique_object

def validate_change(raw, commit, allowed):
    if not re.fullmatch(r"[0-9a-f]{40}",commit) or not isinstance(raw,str) or len(raw)>100000:
        raise ValueError("invalid proposal")
    data=json.loads(raw,object_pairs_hook=unique_object)
    if not isinstance(data,dict) or set(data)!={"commit","files"} or data["commit"]!=commit:
        raise ValueError("invalid provenance")
    files=data["files"]
    if not isinstance(files,list) or not 1<=len(files)<=5:
        raise ValueError("invalid file count")
    seen=set()
    for entry in files:
        if not isinstance(entry,dict) or set(entry)!={"path","before_sha256","content"}:
            raise ValueError("invalid file schema")
        path=entry["path"]
        if not isinstance(path,str) or not proposal_path(path) or path in seen or path not in allowed:
            raise ValueError("path not authorized")
        if not isinstance(entry["before_sha256"],str) or not re.fullmatch(r"[0-9a-f]{64}",entry["before_sha256"]) or entry["before_sha256"]!=allowed[path]:
            raise ValueError("base mismatch")
        body=entry["content"]
        if not isinstance(body,str) or not body.strip() or len(body)>20000 or "\x00" in body:
            raise ValueError("invalid content")
        if path.endswith(".py"):
            compile(body,path,"exec")
        seen.add(path)
    canonical=json.dumps(data,sort_keys=True,separators=(",",":"))
    return {"state":"CHANGE_PROPOSAL_ONLY","authorized":False,"sha256":hashlib.sha256(canonical.encode()).hexdigest(),"proposal":data}
