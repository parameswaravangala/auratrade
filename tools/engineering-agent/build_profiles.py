"""Trusted build commands; never accept commands from model or queue payload."""
from pathlib import PurePosixPath

PROFILES={
    "java-maven": (("mvn","-B","-o","verify"),),
    "java-gradle": (("gradle","--offline","--no-daemon","check"),),
    "frontend-npm": (("npm","run","build"),("npm","test","--","--watch=false")),
}
def commands(profile, root):
    if profile not in PROFILES or not isinstance(root,str):
        raise ValueError("unsupported build profile")
    p=PurePosixPath(root)
    if p.is_absolute() or ".." in p.parts or "\\" in root or any(ord(c)<32 for c in root):
        raise ValueError("invalid project root")
    return {"profile":profile,"root":str(p),"commands":[list(c) for c in PROFILES[profile]],
            "network":"disabled","requires_preloaded_dependencies":True,
            "state":"BUILD_PROFILE_ONLY","authorized":False}
