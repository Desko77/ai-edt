#!/usr/bin/env python3
"""The argument names the server accepts outside a schema are registered in one place, and only there.

A tool gets its arguments as a flat map, so a name it does not read and a name nobody sent look the
same from inside it. The router now answers that before the tool runs: a name that is neither in the
tool's schema, nor - for a facade - in the parameters of the operation the call names, is refused
for a writing tool and reported for a reading one. What keeps that from turning working calls away
is the short list of names the server understands without any schema declaring them, and that list
lives in exactly one place: `support/ArgumentVocabulary.java`, in three parts - the call's own
service fields, the spellings a reader accepts beside the declared one, and the arguments a tool
reads without advertising.

This census holds that list to the sources:

  * a name read from a call's argument map that no schema declares and the operation map does not
    record must be registered, or a call that works today is refused tomorrow;
  * a registered name must still be read somewhere, or be declared by a tool - an entry nothing
    reads is a licence granted to a name nobody uses, and licences outlive their reason;
  * the vocabulary must be the one place - the router asks it, the unread-argument check asks it,
    and neither keeps a list of its own.

The other direction - a name a tool declares and never reads - is `check-declared-arguments-are-read.py`,
which CI runs beside this one. Both halves are one promise: what a caller sends is either used or
named, never dropped.

Usage:
    python scripts/check-argument-vocabulary.py            # report, exit 1 on a finding
    python scripts/check-argument-vocabulary.py --self-test # prove the checks catch a wrong list
"""

from __future__ import annotations

import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import bundles  # noqa: E402  (scripts/ is not a package; the path is the import)

SERVER = bundles.bundle_src(bundles.SERVER) / "ru/aiedt/mcp/server"
OPS = SERVER / "toolkit/ops"
SUPPORT = SERVER / "support"
REGISTRY = SUPPORT / "ArgumentVocabulary.java"
TIMEOUT_ARGS = SUPPORT / "TimeoutArgs.java"
ROUTER = SERVER / "wire/McpRequestRouter.java"
UNREAD = SUPPORT / "UnreadArguments.java"
MAP = bundles.bundle_src(bundles.SERVER).parent / "schema/operation-parameters.tsv"

# The three lists the one place keeps. They are read out of the Java source because the runtime
# needs them compiled in: a resource would be a second copy of the same answer.
PARTS = ("SERVICE_FIELDS", "ALIASES", "UNANNOUNCED_ARGUMENTS")

DECLARATION = re.compile(
    r'\.(?:stringArray|string|boolean|integer|number|array|object)Property\(\s*"([A-Za-z0-9_]+)"')

# What counts as reading an argument, taken from check-operation-params.py: the extractors, and the
# small helpers of the same shape that read by name. `containsKey` is deliberately left out - it is
# as often a refusal ("this name is not one of mine") as a read, and the name census would then
# register a name the tool refuses.
HELPERS = ("required", "strictFlag", "strictInt", "parseInt", "optionalInt", "boolArg",
           "intArg", "isTrue", "parseNumericArgument", "objectArgumentProblem", "present",
           "coordinate", "whyAnArgumentIsRefused", "namedProfile")
READERS = r"\b(?:extract\w*|" + "|".join(HELPERS) + r")"
READ = re.compile(READERS + r'\(\s*(?:params|arguments)\s*,\s*(?://[^\n]*\n\s*)*"([A-Za-z0-9_]+)"')
GET = re.compile(r'\b(?:params|arguments)\.(?:get|getOrDefault)\(\s*"([A-Za-z0-9_]+)"\s*[,)]')

# A constant that carries an argument name - the road's `ARG_RUN_KEY = "runKey"` - is a read of that
# name. Only the ARG_ family is resolved: a file holds dozens of constants for the members of the
# answers tools return ("success", "error", "id"), and reading those from a map is not reading an
# argument from a call.
CONSTANT = re.compile(r'\b(?:static\s+final\s+String|final\s+String)\s+(ARG_\w+)\s*=\s*"([A-Za-z0-9_]+)"')
CONSTANT_READ = re.compile(r'\.(?:get|getOrDefault)\(\s*(ARG_\w+)\s*[,)]')


def java_sources() -> list[pathlib.Path]:
    """Every production source file of the server bundle."""
    return sorted(SERVER.rglob("*.java"))


def literals_in(text: str, marker: str) -> set[str]:
    """The string literals of one Java field declaration, from its name to the terminating `;`."""
    start = text.index(marker)
    end = text.index(";", start)
    return set(re.findall(r'"([A-Za-z0-9_]+)"', text[start:end]))


def canonical_timeout() -> str:
    """The one name TimeoutArgs documents, resolved from its own source."""
    text = TIMEOUT_ARGS.read_text(encoding="utf-8")
    found = re.search(r'String\s+CANONICAL\s*=\s*"([A-Za-z0-9_]+)"', text)
    return found.group(1) if found else "timeoutSeconds"


def registered() -> dict[str, set[str]]:
    """The three registered sets, each by its field name; the timeout constant resolved."""
    text = REGISTRY.read_text(encoding="utf-8")
    parts: dict[str, set[str]] = {}
    for name in PARTS:
        found = literals_in(text, name)
        if "TimeoutArgs.CANONICAL" in text[text.index(name):text.index(";", text.index(name))]:
            found.add(canonical_timeout())
        parts[name] = found
    return parts


def declared_names() -> set[str]:
    """Every argument name any tool schema declares, anywhere in the tree."""
    found: set[str] = set()
    for path in java_sources():
        found.update(DECLARATION.findall(path.read_text(encoding="utf-8")))
    return found


def recorded_names() -> set[str]:
    """Every argument the operation map records for some facade operation."""
    found: set[str] = set()
    for line in MAP.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        for cell in line.split("\t")[2:]:
            for entry in cell.split(","):
                entry = entry.strip()
                if entry and ":" in entry:
                    found.add(entry.split(":")[0])
    return found


def read_names() -> set[str]:
    """Every name read from a call's argument map anywhere in the tree, constants resolved."""
    found: set[str] = set()
    for path in java_sources():
        text = path.read_text(encoding="utf-8")
        found.update(READ.findall(text))
        found.update(GET.findall(text))
        constants = dict(CONSTANT.findall(text))
        for identifier in CONSTANT_READ.findall(text):
            if identifier in constants:
                found.add(constants[identifier])
    return found


def message_of_declaration(path: pathlib.Path) -> set[str]:
    """The names one source file declares in its own schema."""
    return set(DECLARATION.findall(path.read_text(encoding="utf-8")))


def findings(registered_parts: dict[str, set[str]], declared: set[str], recorded: set[str],
             reads: set[str], declared_per_file: list[tuple[str, set[str], set[str]]]) -> list[str]:
    """What is wrong with the vocabulary, as sentences.

    The pieces are arguments rather than reads on purpose: a self-test hands in a deliberately wrong
    vocabulary and has to see them catch it.

    Args:
        registered_parts: the three registered sets.
        declared: every name any schema declares.
        recorded: every name the operation map records.
        reads: every name read from a call's argument map.
        declared_per_file: (file name, names declared there, names read there), for the one check
            that needs a single tool rather than the whole tree.

    Returns:
        One sentence per finding, in a fixed order.
    """
    problems: list[str] = []
    known = set().union(*registered_parts.values()) if registered_parts else set()

    for name in sorted(reads):
        if name in declared or name in recorded or name in known:
            continue
        problems.append(f"read from the call's arguments but declared by no tool and not registered: "
                        f"{name}")

    for part in PARTS:
        for name in sorted(registered_parts.get(part, set())):
            if name in declared or name in reads:
                continue
            problems.append(f"{part} registers a name that is neither declared nor read: {name}")

    for file_name, declared_here, reads_here in declared_per_file:
        for name in sorted(reads_here - declared_here - known):
            if name in recorded:
                continue
            problems.append(f"{file_name} reads a name it does not declare: {name}")

    return problems


def one_place_findings() -> list[str]:
    """Whether the router and the unread-argument check both ask the vocabulary."""
    problems: list[str] = []
    unread = UNREAD.read_text(encoding="utf-8")
    if "SERVICE_KEYS" in unread:
        problems.append("UnreadArguments keeps a list of its own; the vocabulary is the one place")
    if "ArgumentVocabulary" not in unread:
        problems.append("UnreadArguments does not ask the vocabulary")
    router = ROUTER.read_text(encoding="utf-8")
    if "ArgumentVocabulary.read(" not in router:
        problems.append("the router does not read the call's names against the vocabulary")
    if "ToolAnnotations.writes(" not in router:
        problems.append("the router does not ask the catalogue whether the tool writes")
    return problems


def self_test() -> int:
    """Proves the checks catch a deliberately wrong vocabulary.

    A check that cannot fail is a check that guarantees nothing, and a census over a tree it agrees
    with proves only that both halves were written by the same person.

    Returns:
        0 when every wrong case is caught, 1 when one slips through.
    """
    clean = {"SERVICE_FIELDS": {"dryRun"}, "ALIASES": {"waitSeconds"},
             "UNANNOUNCED_ARGUMENTS": set()}
    declared = {"limit", "dryRun"}
    recorded = {"objectType"}
    reads = {"limit", "dryRun", "waitSeconds"}
    caught = findings(clean, declared, recorded, reads, [])
    if caught:
        print("FAIL: a clean vocabulary was reported as wrong:")
        for problem in caught:
            print(f"  {problem}")
        return 1

    unregistered = findings(clean, declared, recorded, reads | {"untoldName"}, [])
    if not any("untoldName" in problem for problem in unregistered):
        print("FAIL: a name read from the call, declared by no tool and left unregistered, passed")
        return 1

    dead = findings({"SERVICE_FIELDS": {"dryRun", "nobodyReadsThis"}, "ALIASES": set(),
                     "UNANNOUNCED_ARGUMENTS": set()}, declared, recorded, reads, [])
    if not any("nobodyReadsThis" in problem for problem in dead):
        print("FAIL: a registered name nothing reads passed")
        return 1

    per_file = findings(clean, declared, recorded, reads,
                        [("TwoArgumentTool.java", {"limit"}, {"limit", "limt"})])
    if not any("limt" in problem for problem in per_file):
        print("FAIL: a tool reading a name it does not declare passed")
        return 1

    print("self-test: a clean vocabulary passes, an unregistered read, a dead entry and a "
          "per-tool undeclared read are each caught")
    return 0


def main() -> int:
    if "--self-test" in sys.argv:
        return self_test()

    parts = registered()
    declared = declared_names()
    recorded = recorded_names()
    reads = read_names()
    per_file = [(path.name, message_of_declaration(path), set(READ.findall(
        path.read_text(encoding="utf-8"))))
        for path in sorted(OPS.glob("*.java"))]

    problems = findings(parts, declared, recorded, reads, per_file) + one_place_findings()

    print(f"service fields: {len(parts['SERVICE_FIELDS'])}")  # noqa: E501
    print(f"aliases: {len(parts['ALIASES'])}")
    print(f"unannounced arguments: {len(parts['UNANNOUNCED_ARGUMENTS'])}")
    print(f"registered names: {sum(len(names) for names in parts.values())}")
    print(f"names read from a call: {len(reads)}; declared by some tool: {len(declared)}; "
          f"recorded per operation: {len(recorded)}")
    if not problems:
        print("every name a call may carry is declared, recorded for its operation, or registered")
        return 0

    print(f"\n{len(problems)} argument-vocabulary finding(s):\n")
    for problem in problems:
        print(f"  {problem}")
    print("\nRegister it in support/ArgumentVocabulary.java, declare it in the schema that reads "
          "it, or record it for the operation - a name outside those is refused before a writing "
          "tool runs and named in a reading tool's answer.")
    return 1


if __name__ == "__main__":
    sys.exit(main())
