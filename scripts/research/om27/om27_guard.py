"""Shared guard for OM-27 research scripts.

Every output file must sit in a git-ignored location, must not be tracked, must not be (or be reached
through) a symbolic link, and must not overwrite an input folder. Checks run before anything is written.
"""

import os
import subprocess

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))


class GuardError(Exception):
    pass


def _git(args: list[str]) -> subprocess.CompletedProcess:
    try:
        return subprocess.run(["git", "-C", REPO, *args], capture_output=True, text=True, check=False)
    except FileNotFoundError as exc:
        raise GuardError("git is required to verify that output is git-ignored") from exc


def _relative(absolute: str) -> str:
    return os.path.relpath(absolute, REPO).replace(os.sep, "/")


def assert_git_ignored(path: str) -> None:
    """Refuse an output folder that git would not ignore."""
    absolute = os.path.abspath(path)
    if _git(["check-ignore", "-q", "--", _relative(absolute)]).returncode != 0:
        raise GuardError(f"output path is not git-ignored, refusing to write: {absolute}")


def assert_safe_file(path: str, inputs: tuple[str, ...] = ()) -> None:
    """Refuse one output file: ignored, untracked, no links, not an input."""
    absolute = os.path.abspath(path)
    if os.path.islink(absolute):
        raise GuardError(f"output path is a symbolic link, refusing to write: {absolute}")
    parent = os.path.dirname(absolute)
    if os.path.normcase(os.path.realpath(parent)) != os.path.normcase(parent):
        raise GuardError(f"output folder resolves through a link, refusing to write: {absolute}")
    real = os.path.normcase(os.path.realpath(absolute))
    for root in inputs:
        r = os.path.normcase(os.path.realpath(root))
        if real == r or real.startswith(r + os.sep):
            raise GuardError(f"output would overwrite an input folder: {absolute}")
    rel = _relative(absolute)
    if os.path.exists(absolute) and _git(["ls-files", "--error-unmatch", "--", rel]).returncode == 0:
        raise GuardError(f"output path is tracked by git, refusing to write: {absolute}")
    if _git(["check-ignore", "-q", "--", rel]).returncode != 0:
        raise GuardError(f"output file is not git-ignored, refusing to write: {absolute}")
