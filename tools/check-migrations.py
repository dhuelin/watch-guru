#!/usr/bin/env python3
"""Check that every Flyway migration has a version of its own.

Two pull requests that are each green can still add a migration with the same
number: each was tested against the dev it started from, and the second merge
puts both files side by side. Flyway then refuses to start ("Found more than
one migration with version 41"), so dev's backend is down until somebody
renumbers. It happened twice on 29 December 2026 (#553, #560).

Without arguments: fails when two files in the migration folder share a
version, or a file does not follow Flyway's V<version>__<name>.sql shape.

With --base REF (a git ref such as origin/dev): also fails when this branch
adds a migration whose version is not above every version on REF. Run it
right before merging, against a freshly fetched base, because a check that
ran when the pull request was opened knows nothing of what merged since.

    python3 tools/check-migrations.py
    git fetch origin dev && python3 tools/check-migrations.py --base origin/dev
"""
import re
import subprocess
import sys
from collections import defaultdict
from pathlib import Path

FOLDER = "backend/src/main/resources/db/migration"
NAME = re.compile(r"^V(\d+(?:[._]\d+)*)__\w[\w.-]*\.sql$")
ROOT = Path(__file__).resolve().parent.parent


def version(name):
    match = NAME.match(name)
    if not match:
        return None
    parts = [int(part) for part in re.split(r"[._]", match.group(1))]
    while len(parts) > 1 and parts[-1] == 0:  # Flyway: 41.0 is 41
        parts.pop()
    return tuple(parts)


def shown(v):
    return ".".join(str(part) for part in v)


def git(*args):
    try:
        return subprocess.run(["git", *args], cwd=ROOT, check=True,
                              capture_output=True, text=True).stdout
    except subprocess.CalledProcessError as e:
        sys.exit(f"Migration versions: git {' '.join(args)} failed: {e.stderr.strip()}")


def main(argv):
    base = None
    if argv[:1] == ["--base"] and len(argv) == 2:
        base = argv[1]
    elif argv:
        print(__doc__)
        return 2

    problems = []
    by_version = defaultdict(list)
    for path in sorted((ROOT / FOLDER).iterdir()):
        if path.name.startswith("."):
            continue
        v = version(path.name)
        if v is None:
            problems.append(f"{path.name}: not a Flyway versioned migration name (V<version>__<name>.sql)")
            continue
        by_version[v].append(path.name)
    for v, names in sorted(by_version.items()):
        if len(names) > 1:
            problems.append(f"version {shown(v)} is used by {len(names)} files: {', '.join(names)}")

    if base:
        on_base = [line.rsplit("/", 1)[-1]
                   for line in git("ls-tree", "--name-only", f"{base}:{FOLDER}").splitlines()]
        base_versions = [v for v in map(version, on_base) if v is not None]
        highest = max(base_versions, default=())
        # New here = in the folder but not on the base. Simpler than a diff
        # from the merge base, and right for a branch reused after a squash
        # merge and for files not committed yet.
        new = sorted(name for names in by_version.values() for name in names if name not in on_base)
        next_free = highest[0] + 1 if highest else 1
        for name in new:
            v = version(name)
            if v <= highest:
                problems.append(f"{name} is new on this branch, but {base} already goes up to version "
                                f"{shown(highest)}: renumber it to {next_free}")
                next_free += 1

    if problems:
        print("Migration versions:")
        for problem in problems:
            print(f"  - {problem}")
        return 1
    against = f", all new ones above {base}'s" if base else ""
    print(f"Migration versions: {len(by_version)} migrations, each with its own version{against}.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
