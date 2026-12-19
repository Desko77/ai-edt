#!/usr/bin/env python3
"""Check that no tool's wait can outlive the HTTP exchange that carries it.

The embedded server cuts an exchange off at a fixed deadline. A tool that waits past it is still
working while nobody is left to read the answer: the client gets a broken exchange, no result, and
no key to come back with. The deadline is therefore not a tool's private preference - it is the
budget every caller-supplied wait shares.

There is one copy of that number, in ``support/ResponseDeadline.java``, and this census reads it
from there instead of holding a second copy of its own. Two halves of the rule are checked:

* every numeric constant whose name promises a maximum of a timeout or a wait is weighed against
  the ceiling. A value above it is a wait the transport cannot keep, unless it is registered below
  as the budget of a BACKGROUND job - work that runs in a Pending entry while the call has already
  answered with its runKey. Those entries carry the exact value, so a budget that grows is a
  decision the census makes a reader take again;
* every file that reads a caller's ``timeoutSeconds`` without going through
  ``support/TimeoutArgs.java`` is named. That reader is the one door that applies the ceiling to a
  caller-supplied wait; a tool that opens its own door has to say why in the table below.

Usage:
    python3 scripts/check-tool-wait-deadline.py            # report, exit 1 on a violation
    python3 scripts/check-tool-wait-deadline.py --list     # every constant weighed, with its verdict
"""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import bundles  # noqa: E402  (scripts/ is not a package; the path is the import)

# The constants the census is built around. Their names are the contract with the sources: the
# deadline the server is given, and the cap every wait is cut to.
DEADLINE_FILE = "ResponseDeadline.java"
DEADLINE_FIELD = "SERVER_DEADLINE_SECONDS"
HEADROOM_FIELD = "HEADROOM_SECONDS"
CAP_FIELD = "MAX_WAIT_SECONDS"

# A constant's name promises a wait when it carries one of these words. A background job's budget
# is named a budget, not a wait, and is not weighed by its name.
WAIT_WORDS = ("TIMEOUT", "WAIT")

# Constants above the ceiling that bound a background job, not the wait of the call. The value is
# pinned: a budget that changes is a decision to make again, not a loose allowance.
BACKGROUND_BUDGETS = {
    ("ru.aiedt.mcp.server", "support/BmComparisonHelper.java", "MERGE_WAIT_LIMIT_MS"): (
        600, "a comparison merge runs in the generic Pending body of compare_three_way / "
             "compare_configurations, which answers Pending at the soft wait"),
    ("ru.aiedt.mcp.server", "toolkit/ops/DatabaseUpdater.java", "BEING_UPDATED_WAIT_MS"): (
        600, "the update runs as the Pending body of update_database, which answers at 120 s"),
    ("ru.aiedt.mcp.server", "toolkit/ops/DatabaseUpdater.java", "CONTENT_VERIFY_TIMEOUT_MS"): (
        600, "the Designer content read runs inside that same background update"),
    ("ru.aiedt.mcp.server", "toolkit/ops/BslCodeReviewTool.java", "MAX_TIMEOUT_SEC"): (
        1800, "the analyzer's own budget; the call answers Pending at the generic soft wait "
              "and the runKey collects the analysis"),
    ("ru.aiedt.mcp.server", "toolkit/ops/NaparnikTool.java", "TIMEOUT_MAX"): (
        1800, "the question's own budget in the NAPARNIK registry; the call waits waitSeconds, "
              "capped at 120 s"),
    ("ru.aiedt.mcp.server", "toolkit/ops/VanessaTool.java", "MAX_TIMEOUT_SEC"): (
        3600, "the run's observation deadline; the run is retained in the VANESSA registry and "
              "the call wait is cut to the ceiling"),
    ("ru.aiedt.mcp.server", "toolkit/ops/VanessaTool.java", "TEST_CLIENT_WAIT_CEILING_SEC"): (
        600, "the async-step ceiling handed to Vanessa inside the run, not a wait of the call"),
    ("ru.aiedt.mcp.server", "toolkit/ops/SyncControlTool.java", "RETRIEVE_MAX_TIMEOUT_MS"): (
        3600, "the pull's own work budget; the call wait is cut to the ceiling and answers "
              "Pending with the runKey"),
    # ReleaseSweep.installNow is the one install implementation. Its manual route goes through
    # ReleaseJobs.install, which runs it in a background Job (Job.schedule from ReleaseJobs.launch)
    # so the UI thread and any caller wait on nothing; the 15 minutes cover the artifact install
    # and waiting for the user to answer p2's trust prompt, as the owner decided. The older
    # self_upkeep action=install path calls the same method on the request thread, and shares this
    # budget; that path is a blocking tool call, not a background one.
    ("ru.aiedt.mcp.server", "upkeep/ReleaseSweep.java", "INSTALL_TIMEOUT_MILLIS"): (
        900, "install runs in the ReleaseJobs background Job (ReleaseJobs.install -> "
             "ReleaseSweep.installNow), which does not hold the protocol call; 15 minutes "
             "include waiting for the user to answer p2's trust prompt (owner decision); "
             "self_upkeep action=install calls the same method synchronously on the request "
             "thread"),
}

# Files that read a caller's timeout argument themselves. The shared reader is the only door that
# applies the ceiling, so each of these is a deliberate exception with its reason.
DIRECT_TIMEOUT_READERS = {
    ("ru.aiedt.mcp.server", "toolkit/ops/BslCodeReviewTool.java"):
        "reads timeoutSeconds as the analyzer's budget (max 1800 s), which runs in the Pending "
        "body; the call's wait is the generic soft wait",
    ("ru.aiedt.mcp.server", "toolkit/ops/NaparnikTool.java"):
        "reads timeoutSeconds as the question's budget (30-1800 s) in the NAPARNIK registry; the "
        "call waits waitSeconds, capped at 120 s",
    ("ru.aiedt.mcp.server", "toolkit/ops/VanessaTool.java"):
        "reads timeoutSeconds as the run's observation deadline; the call wait is cut to the "
        "ceiling by ResponseDeadline",
}

NUMBER = r"[0-9][0-9_]*[Ll]?"
EXPRESSION = re.compile(r"^%(n)s(?:\s*[*/+-]\s*%(n)s)*$" % {"n": NUMBER})

ASSIGNMENT = re.compile(r"\b([A-Z][A-Z0-9_]*)\s*=\s*([^;]+);")

DIRECT_READ = re.compile(
    r"JsonUtils\.extract(?:Int|Integer)Argument\s*\(\s*params\s*,\s*\"timeoutSeconds\"")

# Characters allowed in the little arithmetic a constant may carry (for example 10L * 60L * 1000L).
SAFE_ARITHMETIC = re.compile(r"^[0-9_+\-*/() Ll.]+$")


def java_files(root: pathlib.Path):
    """Every production Java source under every bundle's src on disk, one (bundle, path) each."""
    base = root / "mcp" / "bundles"
    if not base.is_dir():
        return
    for bundle in sorted(base.iterdir()):
        src = bundle / "src"
        if not src.is_dir():
            continue
        for dirpath, _dirs, files in os.walk(src):
            for name in sorted(files):
                if name.endswith(".java"):
                    yield bundle.name, src, pathlib.Path(dirpath) / name


def read(path: pathlib.Path) -> str:
    with open(path, encoding="utf-8", errors="replace") as handle:
        return handle.read()


def find_one(root: pathlib.Path, simple_name: str):
    """The single source file with this name, or None (and a violation of "one of it")."""
    found = [(bundle, src, path) for bundle, src, path in java_files(root)
             if path.name == simple_name]
    return found[0] if len(found) == 1 else None


def number(text: str):
    """The value of a plain integer expression of literals, or None when it is not one."""
    cleaned = text.strip()
    if not EXPRESSION.match(cleaned) or not SAFE_ARITHMETIC.match(cleaned):
        return None
    try:
        return int(eval(cleaned.replace("_", "").replace("L", "").replace("l", ""),
                        {"__builtins__": {}}, {}))
    except (SyntaxError, ZeroDivisionError, TypeError):
        return None


def bundle_relative(bundle: str, src: pathlib.Path, path: pathlib.Path) -> str:
    """A source's path under its bundle's package root, which is what the tables below name.

    The source root of a bundle is `mcp/bundles/<symbolic-name>/src` and the Java tree under it
    starts at the symbolic name spelled as a path. Dropping that prefix keeps a registered entry
    readable (`toolkit/ops/Probe.java`) without making it match a same-suffixed file of another
    bundle.
    """
    relative = path.relative_to(src).as_posix()
    prefix = bundle.replace(".", "/") + "/"
    return relative[len(prefix):] if relative.startswith(prefix) else relative


def seconds_of(name: str, value: int) -> int:
    """A constant's value in seconds: names ending in _MS or carrying MILLIS are milliseconds."""
    upper = name.upper()
    if upper.endswith("_MS") or "MILLIS" in upper:
        return value // 1000
    return value


def read_deadline(root: pathlib.Path):
    """The deadline, the headroom and the cap, all read from ResponseDeadline.java.

    Returns (values, violations). `values` is a dict with the three numbers the file declares, or
    None when the contract of the file itself is broken.
    """
    found = find_one(root, DEADLINE_FILE)
    if found is None:
        return None, ["%s: expected exactly one copy of the deadline, found none or several"
                      % DEADLINE_FILE]
    _bundle, _src, path = found
    text = read(path)
    deadline = re.search(r"\b%s\s*=\s*([0-9_]+)\s*;" % DEADLINE_FIELD, text)
    headroom = re.search(r"\b%s\s*=\s*([0-9_]+)\s*;" % HEADROOM_FIELD, text)
    if deadline is None or headroom is None:
        return None, ["%s: %s and %s have to be declared as plain numbers"
                      % (DEADLINE_FILE, DEADLINE_FIELD, HEADROOM_FIELD)]
    declared_deadline = int(deadline.group(1))
    declared_headroom = int(headroom.group(1))
    sum_matches = re.search(
        r"\b%s\s*=\s*%s\s*-\s*%s\s*;"
        % (CAP_FIELD, DEADLINE_FIELD, HEADROOM_FIELD), text)
    violations = []
    if not sum_matches:
        violations.append("%s: %s has to be %s minus %s, so the two numbers cannot drift apart"
                          % (DEADLINE_FILE, CAP_FIELD, DEADLINE_FIELD, HEADROOM_FIELD))
    cap = declared_deadline - declared_headroom
    if not 0 < declared_headroom < declared_deadline:
        violations.append("%s: the headroom (%d) has to be inside the deadline (%d)"
                          % (DEADLINE_FILE, declared_headroom, declared_deadline))
    return {"deadline": declared_deadline, "headroom": declared_headroom, "cap": cap}, violations


def endpoint_violations(root: pathlib.Path):
    """The JDK server has to be told the deadline from the one place that holds it."""
    found = find_one(root, "McpHttpEndpoint.java")
    if found is None:
        return ["McpHttpEndpoint.java: expected exactly one copy of the endpoint"]
    text = read(found[2])
    violations = []
    for prop in ("MAX_REQUEST_TIME_PROPERTY", "MAX_RESPONSE_TIME_PROPERTY"):
        if "ResponseDeadline." + prop not in text:
            violations.append("McpHttpEndpoint.java: the server is not given %s" % prop)
        elif "ResponseDeadline.SERVER_DEADLINE_SECONDS" not in text:
            violations.append("McpHttpEndpoint.java: the deadline is not read from "
                              "ResponseDeadline.SERVER_DEADLINE_SECONDS")
    for literal in ("sun.net.httpserver.maxReqTime", "sun.net.httpserver.maxRspTime"):
        if '"%s"' % literal in text:
            violations.append("McpHttpEndpoint.java: a literal %s is a second copy of the deadline"
                              % literal)
    return violations


def reader_violations(root: pathlib.Path):
    """TimeoutArgs has to apply the shared ceiling, and the deadlines' property names live with it."""
    violations = []
    found = find_one(root, "ResponseDeadline.java")
    if found is not None:
        text = read(found[2])
        for literal in ("sun.net.httpserver.maxReqTime", "sun.net.httpserver.maxRspTime"):
            if '"%s"' % literal not in text:
                violations.append("ResponseDeadline.java: %s is not declared" % literal)
    args = find_one(root, "TimeoutArgs.java")
    if args is None:
        violations.append("TimeoutArgs.java: expected exactly one shared timeout reader")
    else:
        text = read(args[2])
        if "ResponseDeadline.capWaitSeconds" not in text:
            violations.append("TimeoutArgs.java: the reader does not cut a wait to "
                              "ResponseDeadline.MAX_WAIT_SECONDS")
    return violations


def soft_wait_violations(root: pathlib.Path):
    """The generic Pending flow waits a fixed soft time; it has to fit inside one request."""
    found = find_one(root, "PendingExecutor.java")
    if found is None:
        return ["PendingExecutor.java: expected exactly one copy of the Pending runner"]
    text = read(found[2])
    match = re.search(r"\bDEFAULT_SOFT_TIMEOUT_MS\s*=\s*([0-9_]+)[Ll]?\s*;", text)
    if match is None:
        return ["PendingExecutor.java: DEFAULT_SOFT_TIMEOUT_MS is not a plain number"]
    value = int(match.group(1))
    values, violations = read_deadline(root)
    if values is None:
        return violations
    if value >= values["cap"] * 1000:
        violations.append("PendingExecutor.java: the generic soft wait (%d ms) does not end "
                          "before the ceiling (%d s)" % (value, values["cap"]))
    return violations


def weighed_constants(root: pathlib.Path):
    """Every constant whose name promises a wait, as (bundle, path, name, seconds, line)."""
    weighed = []
    for bundle, src, path in java_files(root):
        text = read(path)
        rel = bundle_relative(bundle, src, path)
        for line_number, line in enumerate(text.splitlines(), start=1):
            match = ASSIGNMENT.search(line)
            if match is None:
                continue
            name, raw = match.group(1), match.group(2)
            if not any(word in name for word in WAIT_WORDS):
                continue
            value = number(raw)
            if value is None:
                continue
            weighed.append((bundle, rel, name, seconds_of(name, value), line_number))
    return weighed


def budget_violations(root: pathlib.Path, cap: int):
    """A wait constant above the ceiling has to be a registered background budget, at its value."""
    violations = []
    seen = set()
    for bundle, rel, name, seconds, line in weighed_constants(root):
        if seconds <= cap:
            continue
        key = (bundle, rel, name)
        seen.add(key)
        registered = BACKGROUND_BUDGETS.get(key)
        if registered is None:
            violations.append("%s/%s:%d %s = %d s is above the ceiling of %d s and is not a "
                              "registered background budget"
                              % (bundle, rel, line, name, seconds, cap))
        elif registered[0] != seconds:
            violations.append("%s/%s:%d %s = %d s, but the register pins %d s - a budget that "
                              "grows is a decision to make again"
                              % (bundle, rel, line, name, seconds, registered[0]))
    for key in sorted(set(BACKGROUND_BUDGETS) - seen):
        violations.append("%s/%s %s is registered as a background budget but no longer weighs "
                          "above the ceiling; remove the entry"
                          % (key[0], key[1], key[2]))
    return violations


def direct_reader_violations(root: pathlib.Path):
    """A caller's timeout read outside TimeoutArgs has to be a registered, explained exception."""
    violations = []
    seen = set()
    for bundle, src, path in java_files(root):
        text = read(path)
        if not DIRECT_READ.search(text):
            continue
        rel = bundle_relative(bundle, src, path)
        key = (bundle, rel)
        seen.add(key)
        if key not in DIRECT_TIMEOUT_READERS:
            violations.append("%s/%s reads timeoutSeconds itself; read it through TimeoutArgs "
                              "or register the exception with its reason" % (bundle, rel))
    for key in sorted(set(DIRECT_TIMEOUT_READERS) - seen):
        violations.append("%s/%s is registered as a direct timeout reader but no longer reads "
                          "one; remove the entry" % key)
    return violations


def scan(root: pathlib.Path):
    """Everything the census found: violations, the numbers it read, and what it weighed."""
    values, violations = read_deadline(root)
    weighed = weighed_constants(root)
    if values is not None:
        violations += endpoint_violations(root)
        violations += reader_violations(root)
        violations += soft_wait_violations(root)
        violations += budget_violations(root, values["cap"])
        violations += direct_reader_violations(root)
    return values, violations, weighed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--list", action="store_true",
                        help="print every wait constant weighed, with its verdict")
    args = parser.parse_args()

    values, violations, weighed = scan(bundles.REPO_ROOT)
    if values is None:
        print("the wait deadline cannot be read:")  # noqa: T201
        for violation in violations:
            print("  " + violation)  # noqa: T201
        return 1

    if args.list:
        for bundle, rel, name, seconds, line in sorted(weighed):
            above = seconds > values["cap"]
            registered = (bundle, rel, name) in BACKGROUND_BUDGETS
            verdict = "background" if above and registered else ("TOO LONG" if above else "ok")
            print("%-11s %s/%s:%d %s = %d s" % (verdict, bundle, rel, line, name, seconds))
        print()

    print("tool waits: the server allows %d s per exchange; a call may wait at most %d s"
          % (values["deadline"], values["cap"]))
    print("  %d wait/timeout constants weighed" % len(weighed))
    declared = len(BACKGROUND_BUDGETS)
    if declared:
        print("  %d are background budgets, registered with their value and reason:" % declared)
        for key in sorted(BACKGROUND_BUDGETS):
            budget, reason = BACKGROUND_BUDGETS[key]
            print("    %s/%s %s = %d s - %s" % (key[0], key[1], key[2], budget, reason))
    if DIRECT_TIMEOUT_READERS:
        print("  %d files read timeoutSeconds themselves, each with its reason:" % len(
            DIRECT_TIMEOUT_READERS))
        for key in sorted(DIRECT_TIMEOUT_READERS):
            print("    %s/%s - %s" % (key[0], key[1], DIRECT_TIMEOUT_READERS[key]))
    if violations:
        print()
        for violation in violations:
            print("  " + violation)
        print()
        print("A wait allowed to reach the deadline leaves nothing for the answer it waited for.")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
