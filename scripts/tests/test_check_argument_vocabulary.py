#!/usr/bin/env python3
"""The vocabulary gate has to be able to fail.

A census that walks a tree it agrees with proves only that both halves were written by one hand. These
cases hand the checks a deliberately wrong vocabulary - an unregistered read, a licence nothing uses,
a tool reading a name it never declares - and require each to be named. The last case is the other
way round: a vocabulary that is right must pass, or the gate would be noise and be switched off.
"""

import importlib.util
import pathlib
import sys
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SCRIPTS))

SPEC = importlib.util.spec_from_file_location(
    "check_argument_vocabulary", SCRIPTS / "check-argument-vocabulary.py")
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)

CLEAN = {"SERVICE_FIELDS": {"dryRun"}, "ALIASES": {"waitSeconds"},
         "UNANNOUNCED_ARGUMENTS": set()}
DECLARED = {"limit", "dryRun"}
RECORDED = {"objectType"}
READS = {"limit", "dryRun", "waitSeconds"}


def findings(registered=None, declared=None, recorded=None, reads=None, per_file=None):
    return MODULE.findings(registered if registered is not None else CLEAN,
                           declared if declared is not None else DECLARED,
                           recorded if recorded is not None else RECORDED,
                           reads if reads is not None else READS,
                           per_file if per_file is not None else [])


class TheVocabularyGateCatchesAWrongList(unittest.TestCase):
    def test_a_clean_vocabulary_passes(self):
        self.assertEqual([], findings())

    def test_a_name_read_from_the_call_and_left_unregistered_is_a_finding(self):
        self.assertTrue(any("untoldName" in problem
                            for problem in findings(reads=READS | {"untoldName"})),
                        "a name a tool reads and no schema declares must be registered")

    def test_a_name_declared_by_a_tool_needs_no_registration(self):
        self.assertEqual([], findings(reads=READS | {"objectFqn"}, declared=DECLARED | {"objectFqn"}))

    def test_a_name_recorded_for_an_operation_needs_no_registration(self):
        self.assertEqual([], findings(reads=READS | {"maxResults"},
                                      recorded=RECORDED | {"maxResults"}))

    def test_a_registered_name_nothing_reads_is_a_finding(self):
        parts = {"SERVICE_FIELDS": {"dryRun", "nobodyReadsThis"}, "ALIASES": set(),
                 "UNANNOUNCED_ARGUMENTS": set()}
        self.assertTrue(any("nobodyReadsThis" in problem for problem in findings(registered=parts)),
                        "a licence for a name nobody uses outlives its reason")

    def test_a_tool_reading_a_name_it_does_not_declare_is_a_finding(self):
        per_file = [("TwoArgumentTool.java", {"limit"}, {"limit", "limt"})]
        self.assertTrue(any("limt" in problem for problem in findings(per_file=per_file)),
                        "the per-tool direction is what keeps a facade from hiding its handler")


class TheVocabularyIsParsedFromTheOnePlace(unittest.TestCase):
    def test_the_three_parts_are_found(self):
        parts = MODULE.registered()
        self.assertEqual(set(MODULE.PARTS), set(parts))
        for name in MODULE.PARTS:
            self.assertTrue(parts[name], f"{name} has to list at least one name")

    def test_the_timeout_constant_is_resolved_from_its_own_source(self):
        self.assertEqual("timeoutSeconds", MODULE.canonical_timeout())
        self.assertIn("timeoutSeconds", MODULE.registered()["ALIASES"],
                      "a name named by a constant is still a registered name")

    def test_the_tree_registers_what_it_reads(self):
        # The gate on the tree as it stands: a finding here is the defect, not a test problem.
        parts = MODULE.registered()
        per_file = [(path.name, MODULE.message_of_declaration(path),
                     set(MODULE.READ.findall(path.read_text(encoding="utf-8"))))
                    for path in sorted(MODULE.OPS.glob("*.java"))]
        self.assertEqual([], MODULE.findings(parts, MODULE.declared_names(),
                                             MODULE.recorded_names(), MODULE.read_names(), per_file))
        self.assertEqual([], MODULE.one_place_findings())


if __name__ == "__main__":
    unittest.main()
