#!/usr/bin/env python3
"""The answer-containment census is checked against samples of the defect it exists for.

A metadata name or module text inserted into Markdown as a bare append can open a heading, a
code fence or a blockquote in the answer. The census must name that append, and must leave alone
the three shapes that are genuinely contained: the shared helper, a fenced code buffer, and an
ordinary literal or numeric value.
"""

import importlib.util
import pathlib
import sys
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SCRIPTS))

SPEC = importlib.util.spec_from_file_location(
    "check_answer_containment", SCRIPTS / "check-answer-containment.py")
CHECKER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECKER)


def sample(body):
    """A Markdown-building method with one statement in its body."""
    return (
        "class Sample\n"
        "{\n"
        "    String render(String name, String title, int count)\n"
        "    {\n"
        '        StringBuilder out = new StringBuilder("## Report\\n\\n");\n'
        "        " + body + "\n"
        "        return out.toString();\n"
        "    }\n"
        "}\n"
    )


def findings(body):
    path = pathlib.Path("Sample.java")
    return CHECKER.findings_in_text(path, sample(body))


class AnUnprotectedAppendIsNamed(unittest.TestCase):
    def test_a_name_appended_to_markdown_is_a_finding(self):
        found = findings("out.append(name);")
        self.assertEqual(1, len(found))
        self.assertEqual(6, found[0][0])
        self.assertEqual("name", found[0][2])

    def test_a_data_concatenation_is_a_finding(self):
        found = findings('out.append("## " + title + "\\n");')
        self.assertEqual(1, len(found))
        self.assertIn("title", found[0][2])

    def test_an_error_message_is_a_finding(self):
        found = findings("out.append(error);")
        self.assertEqual(1, len(found))


class ContainedShapesPass(unittest.TestCase):
    def test_the_shared_data_helper_is_protected(self):
        self.assertEqual([], findings("out.append(MarkdownContainment.data(name));"))

    def test_the_table_helper_is_protected(self):
        self.assertEqual([], findings("out.append(MarkdownTableHelper.escapeForTable(name));"))

    def test_a_fenced_buffer_is_protected(self):
        source = sample(
            "StringBuilder code = new StringBuilder();\n"
            "        code.append(name).append('\\n');\n"
            "        out.append(MarkdownContainment.fence(\"bsl\", code.toString()));")
        self.assertEqual([], CHECKER.findings_in_text(pathlib.Path("Sample.java"), source))

    def test_a_literal_or_a_count_is_not_data(self):
        self.assertEqual([], findings('out.append("plain text");'))
        self.assertEqual([], findings("out.append(count);"))


class TheCensusReadsOnlyMarkdownBuilders(unittest.TestCase):
    def test_a_json_builder_without_markdown_literals_is_not_a_markdown_file(self):
        source = "class Sample { void fill(StringBuilder out, String name) { out.append(name); } }"
        self.assertIsNone(CHECKER.MARKDOWN_FILE.search(source))

    def test_a_markdown_heading_literal_marks_the_file(self):
        self.assertIsNotNone(CHECKER.MARKDOWN_FILE.search('String s = "## Report\\n";'))


if __name__ == "__main__":
    unittest.main()
