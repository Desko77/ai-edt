#!/usr/bin/env python3
"""Run the manual Tycho text-search benchmark from the B checkout.

Use a reserved, idle build slot, Java 17 and the normal local Tycho target/donor
setup. Pass the Maven executable as argv[1] and any Maven flags after it.
The script temporarily adds renamed copies of the real implementations to the
server test fragment, so all scenarios can use one Eclipse project in one JVM.
No benchmark or historical copy runs as part of the default test suite.
"""

from pathlib import Path
import subprocess
import sys

BASE = "5dbe1ca0b42a455fd1552ab9a00d7f5350b58e39"
LITERAL = "b15540650711cc670b79a6568d817297d5a7b82c"
PACKAGE = Path("src/ru/aiedt/mcp/server/toolkit/ops")
PRODUCTION = Path("mcp/bundles/ru.aiedt.mcp.server") / PACKAGE / "CodeTextSearcher.java"
TEST = Path("mcp/tests/ru.aiedt.mcp.server.tests") / PACKAGE


def main():
    if len(sys.argv) < 2:
        raise SystemExit("Usage: python scripts/benchmark-text-search.py MAVEN [MAVEN_FLAGS ...]")
    if not PRODUCTION.is_file() or not (TEST / "TextSearchBenchmark.java").is_file():
        raise SystemExit("Run from the root of the B checkout.")
    baseline = subprocess.check_output(["git", "show", f"{BASE}:{PRODUCTION.as_posix()}"])
    literal = subprocess.check_output(["git", "show", f"{LITERAL}:{PRODUCTION.as_posix()}"])
    candidate = PRODUCTION.read_bytes()
    cap = b"MAX_FILE_WORKERS = 4;"
    if candidate.count(cap) != 1:
        raise SystemExit("Current source is not the four-worker candidate.")
    variants = {
        "Baseline": baseline,
        "LiteralOnly": literal,
        "OneWorker": candidate.replace(cap, b"MAX_FILE_WORKERS = 1;"),
        "TwoWorkers": candidate.replace(cap, b"MAX_FILE_WORKERS = 2;"),
        "EightWorkers": candidate.replace(cap, b"MAX_FILE_WORKERS = 8;"),
    }
    created = []
    try:
        for suffix, source in variants.items():
            name = "CodeTextSearcher" + suffix
            path = TEST / (name + ".java")
            with path.open("xb") as output:
                created.append(path)
                output.write(source.replace(b"CodeTextSearcher", name.encode("ascii")))
        return subprocess.call([
            sys.argv[1], "-f", "mcp/pom.xml", "--batch-mode", "--no-transfer-progress",
            "verify", "-Dtest=TextSearchBenchmark", "-DfailIfNoTests=false", *sys.argv[2:],
        ])
    finally:
        for path in created:
            path.unlink()


if __name__ == "__main__":
    raise SystemExit(main())
