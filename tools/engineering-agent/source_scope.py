"""Proposal-only source scope; application execution requires a separate trusted build profile."""
import re
from pathlib import PurePosixPath

def proposal_path(path):
    if not isinstance(path,str) or len(path)>240 or not re.fullmatch(r"[A-Za-z0-9_./-]+",path):
        return False
    parts=path.split("/")
    if any(p in ("",".","..") or p.startswith(".") for p in parts):
        return False
    if re.fullmatch(r"tools/engineering-agent/[A-Za-z0-9_-]+\.py",path):
        return True  # legacy isolated Python evaluation scope
    if any(p.lower() in {"infra","security","migrations","migration","node_modules","target","dist","build","tools"} for p in parts):
        return False
    if "src" not in parts[:-1]:
        return False
    return PurePosixPath(path).suffix in {".java",".ts",".tsx",".js",".jsx",".css",".scss",".html"}
