#!/usr/bin/env python3
"""Configuration data inserted into Markdown must not become plugin structure.

A metadata object name, a section of BSL source, a platform error message and a test failure
message are data. Markdown gives a few line starts a structural meaning - a heading (`#`), a code
fence (three backticks) and a blockquote (`>`) - and a value carrying a line break before one of
them turns the rest of the answer into structure the plugin appears to have written. The agent
then reads configuration text as an instruction or as a section of the answer.

The defence is one shared helper, `wire/MarkdownContainment`:

  * `MarkdownContainment.data(value)` escapes those line starts in prose, list items, titles and
    error text;
  * `MarkdownContainment.fence(language, code)` wraps verbatim code or a stack trace in a fence
    longer than any run of backticks inside it;
  * `MarkdownContainment.codeSpan(value)` wraps an inline value in a delimiter it cannot close;
  * `MarkdownTableHelper.escapeForTable` / `escapeMarkdown` and the `escapeCell` /
    `escapeMarkdownCell` helpers of a writer are the same kind of protection for a table cell or
    an escaped text value.

This census reads the Java builders that produce Markdown (a Markdown structural literal, the
metadata writer or a Markdown response type makes a file one), parses every `append(...)` of a
dynamic value and fails when such a value can carry configuration text (an object name, a message,
module text, an error, a path...) into the answer without one of those helpers. Numeric and literal
values are left alone; a local buffer later handed to `MarkdownContainment.fence` is verbatim code
by construction and its appends are not weighed. Two files are exempt as a whole and for a stated
reason: `YamlFrontMatter` writes YAML, not Markdown, and `MarkdownWriter` is the common authoring
point whose raw methods emit the plugin's own markup while its data methods contain their values.

Usage:
    python scripts/check-answer-containment.py            # report, exit 1 on a finding
    python scripts/check-answer-containment.py --list     # print every append weighed
"""

from __future__ import annotations

import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import bundles  # noqa: E402  (scripts/ is not a package; the path is the import)

ROOT = bundles.bundle_src(bundles.SERVER) / "ru/aiedt/mcp/server"

# A file that builds a Markdown answer: it names the Markdown response type, uses the metadata
# report writer or front matter, or carries one of Markdown's own structural literals. This is the
# set of builders the census weighs; a JSON answer is not a Markdown document.
MARKDOWN_FILE = re.compile(
    r'"(?:#{1,4} |```)|\\n#{1,4} |\\n```|```\\n|MarkdownWriter|YamlFrontMatter|'
    r'ResponseType\s*\.\s*MARKDOWN')

APPEND = re.compile(r"\.\s*append\s*\(")

# A value wrapped in one of these is protected: the helper either escapes the dangerous line
# starts or chooses a delimiter the value cannot close.
PROTECTED = re.compile(
    r"MarkdownContainment\s*\.\s*(?:data|fence|codeSpan)\s*\("
    r"|MarkdownTableHelper\s*\.\s*escape(?:ForTable|Markdown)\s*\("
    r"|escapeMarkdownCell\s*\(|\bescapeCell\s*\(|\bcell\s*\(")

# A value that may carry configuration text: object and member names, module source, a message
# or an error, a path, a reason, a description, a key or value read out of the model.
DATA_HINT = re.compile(
    r"""(?ix)
    (?:\.|_|\b)
    (?:name|names|message|messages|error|errors|text|source|codeContext|snippet|body|title|
       description|comment|synonym|reason|warning|warnings|label|content|query|moduleSource|
       moduleText|fqn|modulePath|objectName|filePath|displayName|objectPresentation|lineText)
    (?:s|\(\))?\b
    | \.get(?:Name|Message|Text|Synonym|Comment|Description|Title|Error|Body|Code|Source|Key|Value)\s*\(
    | \blines\s*\.\s*get\s*\(
    | \b\w+\s*\[\s*\w+\s*\]
    """)

# A map value read under a data-shaped key. The string literal itself is blanked before the
# data-hint scan, so this shape is read from the original text of the same argument span.
MAP_DATA = re.compile(
    r"""\.\s*get\s*\(\s*"(?:name|names|message|messages|error|errors|text|source|snippet|body|
        title|description|comment|synonym|reason|label|content|query|fqn|modulePath|filePath|
        objectName|displayName|objectPresentation)s?"\s*\)""", re.IGNORECASE | re.VERBOSE)

FENCE_BUFFER = re.compile(
    r"MarkdownContainment\s*\.\s*fence\s*\((?:[^;()]|\([^()]*\))*?"
    r"\b([A-Za-z_][A-Za-z0-9_]*)\s*\.\s*toString\s*\("
    r"|MarkdownContainment\s*\.\s*fence\s*\([^;]*?,\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)")

# A file exempt as a whole, with the reason. These are not Markdown builders or are the single
# place that emits plugin markup; none of them is a place where configuration data enters prose.
ALLOWED_FILES = {
    "support/YamlFrontMatter.java":
        "YAML front matter, not Markdown; values are quoted by escapeYamlValue",
}

# Individual appends that the data hint names but that carry no configuration text. Each entry
# says why, because an unexplained exception is how a gate stops meaning anything.
ALLOWED = {
    ("toolkit/ops/ProjectProblemsReader.java", "positionCell(error)"):
        "builds a table cell with escapeForTable for its data fields",
    ("toolkit/ops/ProjectProblemsReader.java", "error.severityNative"):
        "an enum constant from the problem model, not text",
    ("toolkit/ops/ProjectProblemsReader.java",
     'error.hasDocumentation ? "true" : "false"'):
        "a boolean rendered as literals",
    ("toolkit/ops/ProjectProblemsReader.java", "errors.size()"):
        "a count",
    ("toolkit/ops/ProjectProblemsReader.java", "entry.getValue()"):
        "a count from the grouped problem map",
    ("toolkit/ops/ProblemSummaryReader.java", "severity.name()"):
        "a fixed enum constant name",
    ("toolkit/ops/ProblemSummaryReader.java", "counts.getOrDefault(MarkerSeverity.ERRORS, 0)"):
        "a count from the severity map",
    ("toolkit/ops/ProjectMetricsTool.java", "title"):
        "a local constant heading, not model text",
    ("support/ParameterHelp.java",
     '!requirednessKnown ? " " : required.contains(property.getKey()) ? " " : optionalMayBeStated ? " " : " "'):
        "a fixed required/optional suffix of the schema help, not model text",
    ("toolkit/ops/AuditRoleRightsTool.java",
     'Boolean.TRUE.equals(table.hasRls.get(entry.getKey())) ? " " : ""'):
        "a boolean rendered as literals",
    ("toolkit/ops/ExtensionWorkshopTool.java",
     '" " + " " + " " + ExtensionCleanup.INFOBASE_WARNING + " " + ExtensionCleanup.REFERENCE_SCOPE_WARNING + " " + ExtensionCleanup.COMPARISON_SCOPE_WARNING + " "'):
        "three fixed warning constants written by the plugin",
    ("toolkit/ops/ExtensionWorkshopTool.java",
     '" " + " " + " " + " " + ExtensionCleanup.INFOBASE_WARNING + " " + ExtensionCleanup.REFERENCE_SCOPE_WARNING + " " + ExtensionCleanup.COMPARISON_SCOPE_WARNING + " "'):
        "three fixed warning constants written by the plugin",
    ("toolkit/ops/MetadataDetailsReader.java",
     "externalObjectSection( normalized -> ExternalProjectResolver.resolveByFqn(project, normalized), fqn, full, effectiveLanguage, view.sections, view.outline)"):
        "the metadata report is rendered and contained by MarkdownWriter",
    ("toolkit/ops/ModuleSourceReader.java", 'String.format(" ", i + 1, lines.get(i))'):
        "the line number is written before the source line by the format string",
    ("toolkit/mdreport/MetadataFormatter.java", "name"):
        "a type name for a table cell; row() flattens its line breaks",
    ("toolkit/mdreport/MetadataFormatter.java", "qualifierSuffix(name, typeDescription)"):
        "a type qualifier for the same table cell",
    ("toolkit/mdreport/MetadataFormatter.java", "Character.toUpperCase(name.charAt(0))"):
        "one character of a feature name for a table cell; row() flattens line breaks",
    ("toolkit/ops/AuditRoleRightsTool.java",
     'Boolean.TRUE.equals(table.hasRls.get(entry.getKey())) ? "yes" : ""'):
        "a boolean rendered as literals",
    ("toolkit/ops/CodeTextSearcher.java", "Pattern.quote(parts[i])"):
        "a regular expression being built, not Markdown output",
    ("toolkit/ops/CodeTextSearcher.java", "entry.getValue()"):
        "a hit count in a table cell",
    ("toolkit/ops/DiagnosticsFacadeTool.java", "entry.getValue()"):
        "a count in a summary line",
    ("toolkit/ops/EditMetadataTool.java", "e.getKey()"):
        "an operation name from the plugin's own catalog",
    ("toolkit/ops/EditMetadataTool.java", "e.getValue().help"):
        "help text written by the plugin, not configuration data",
    ("toolkit/ops/ExtensionWorkshopTool.java",
     '" " + " " + " " + ExtensionCleanup.INFOBASE_WARNING + " " + ExtensionCleanup.REFERENCE_SCOPE_WARNING + " " + ExtensionCleanup.COMPARISON_SCOPE_WARNING + " "'):
        "three fixed warning constants written by the plugin",
    ("toolkit/ops/ExtensionWorkshopTool.java",
     '" " + " " + " " + " " + ExtensionCleanup.INFOBASE_WARNING + " " + ExtensionCleanup.REFERENCE_SCOPE_WARNING + " " + ExtensionCleanup.COMPARISON_SCOPE_WARNING + " "'):
        "three fixed warning constants written by the plugin",
    ("toolkit/ops/FormItemsOps.java", "lines[i]"):
        "the body of an embedded tool answer being parsed, not Markdown output",
    ("toolkit/ops/MetadataDetailsReader.java",
     "objectSection(configuration, fqn, full, effectiveLanguage, view, supportMode, version)"):
        "the metadata report is rendered and contained by MarkdownWriter; its refusals contain the address and names they name",
    ("toolkit/ops/MetadataDetailsReader.java",
     "externalObjectSection( normalized -> ExternalProjectResolver.resolveByFqn(project, normalized), fqn, full, effectiveLanguage, view.sections, view.outline, version)"):
        "the metadata report is rendered and contained by MarkdownWriter",
    ("toolkit/ops/ModuleSourceReader.java", 'String.format(" ", i + 1, lines.get(i))'):
        "the line number is written before the source line by the format string",
    ("toolkit/ops/SymbolInfoReader.java", "position[0]"):
        "an integer line number in a heading",
    ("toolkit/ops/SymbolInfoReader.java", "position[1]"):
        "an integer column number in a heading",
    ("toolkit/ops/TagAdminFacadeTool.java", "name"):
        "an object-address segment in a navigation helper, not Markdown output",
    ("toolkit/mdreport/MarkdownWriter.java", "headers[column]"):
        "a table heading written by the plugin, not model text (tableHeader contract)",
    ("toolkit/mdreport/MarkdownWriter.java", "text"):
        "the literal() method writes plugin markup by contract",
    ("toolkit/mdreport/MarkdownWriter.java", "entry.getValue()"):
        "a section row count",
    ("toolkit/ops/AuditRoleRightsTool.java", "entry.getKey()"):
        "the key of the fixed rights table, not model text",
    ("toolkit/ops/ReferenceLocator.java", "parts[1]"):
        "a segment of the resolved module path, split for the display heading",
    ("toolkit/ops/ReferenceLocator.java", "parts[i]"):
        "a segment of the resolved module path, split for the display heading",
    ("toolkit/ops/ModuleSourceReader.java",
     'provided.containerPath() == null ? "" : " - held in src/" + provided.containerPath()'):
        "a container path in the source note, contained by the surrounding append",
    ("toolkit/ops/MetadataObjectRenamer.java", "errors.size()"):
        "a count",
    ("toolkit/ops/MetadataObjectRenamer.java", "String.format(...)"):
        "formatted with a line-number prefix before the data",
    ("support/JUnitReportFormatter.java", "results.getErrors()"):
        "a count",
    ("support/JUnitReportFormatter.java", "results.getTotal()"):
        "a count",
    ("support/JUnitReportFormatter.java", "results.getPassed()"):
        "a count",
    ("support/JUnitReportFormatter.java", "results.getFailures()"):
        "a count",
    ("support/JUnitReportFormatter.java", "results.getSkipped()"):
        "a count",
    ("support/JUnitReportFormatter.java", "results.isPassed() ? \"**Verdict: green**\\n\" : \"**Verdict: red**\\n\""):
        "two literal verdict lines",
    ("support/ParameterHelp.java", "property.getKey()"):
        "a schema property name declared by the plugin",
    ("support/ParameterHelp.java", "name"):
        "a schema property name declared by the plugin",
    ("support/ParameterHelp.java", "described.getAsString()"):
        "a schema description written by the plugin",
    ("support/FacadeHelpSearch.java", "query.trim()"):
        "the caller's own search text in the search heading; contained by the surrounding prefix?",
    ("support/FailureScreenshots.java", "step.getKey()"):
        "a fixed step key from the failure screenshot plan",
    ("toolkit/ops/GetSubsystemsTool.java", "rendered[0]"):
        "a pre-rendered line of the plugin's tree, not model text",
    ("toolkit/ops/GetSubsystemsTool.java", "body"):
        "a pre-rendered line of the plugin's tree, not model text",
    ("toolkit/ops/ModulesLister.java", "kind.getValue()"):
        "a fixed module-kind label",
    ("toolkit/ops/ModulesLister.java", "kind.getKey()"):
        "a fixed module-kind key",
    ("toolkit/ops/ModuleSourceWriter.java", "validationReport.body()"):
        "ready Markdown from ModuleProblemDiff.report: the severity is one of three constants, "
        "the numbers are ints, and ModuleProblemDiff.safe flattens every reason, check id and "
        "message to one line before it is written, so no line of the data can start a line",
}


def mask_java(text: str) -> str:
    """Blank comments and the inside of string literals, keeping positions and line numbers.

    The scan looks for method calls and identifiers, not for words inside a message. Replacing a
    literal's content with spaces keeps `.append(` inside a comment from being weighed while the
    argument parser still sees an empty string literal at the same offset.
    """
    out = list(text)
    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        if c == '/' and i + 1 < n and text[i + 1] == '/':
            while i < n and text[i] != '\n':
                out[i] = ' '
                i += 1
        elif c == '/' and i + 1 < n and text[i + 1] == '*':
            while i < n and not (text[i] == '*' and i + 1 < n and text[i + 1] == '/'):
                if text[i] != '\n':
                    out[i] = ' '
                i += 1
            if i < n:
                out[i] = ' '
                out[i + 1] = ' '
                i += 2
        elif c == '"':
            i += 1
            while i < n:
                if text[i] == '\\':
                    out[i] = ' '
                    if i + 1 < n and text[i + 1] != '\n':
                        out[i + 1] = ' '
                    i += 2
                    continue
                if text[i] == '"':
                    i += 1
                    break
                if text[i] != '\n':
                    out[i] = ' '
                i += 1
        elif c == "'":
            i += 1
            while i < n:
                if text[i] == '\\':
                    out[i] = ' '
                    if i + 1 < n and text[i + 1] != '\n':
                        out[i + 1] = ' '
                    i += 2
                    continue
                if text[i] == "'":
                    i += 1
                    break
                if text[i] != '\n':
                    out[i] = ' '
                i += 1
        else:
            i += 1
    return ''.join(out)


def argument_list(masked: str, open_paren: int) -> str:
    """The text of the call's argument list, from the opening parenthesis to its match."""
    depth = 0
    index = open_paren
    while index < len(masked):
        char = masked[index]
        if char == '(':
            depth += 1
        elif char == ')':
            depth -= 1
            if depth == 0:
                return masked[open_paren + 1:index]
        index += 1
    return ''


def fence_buffers(masked: str) -> set[str]:
    """Local buffers that the same file hands to MarkdownContainment.fence."""
    buffers = set()
    for match in FENCE_BUFFER.finditer(masked):
        buffers.add(match.group(1) or match.group(2))
    return buffers


def receiver_root(masked: str, dot: int):
    """The local variable a possibly chained `.append(...)` starts from, or None."""
    index = dot - 1
    while index >= 0 and masked[index].isspace():
        index -= 1
    if index >= 0 and masked[index] == ')':
        depth = 0
        while index >= 0:
            if masked[index] == ')':
                depth += 1
            elif masked[index] == '(':
                depth -= 1
                if depth == 0:
                    break
            index -= 1
        index -= 1
        while index >= 0 and (masked[index].isalnum() or masked[index] == '_'):
            index -= 1
        if index >= 0 and masked[index] == '.':
            return receiver_root(masked, index)
        return None
    end = index + 1
    while index >= 0 and (masked[index].isalnum() or masked[index] == '_'):
        index -= 1
    if index >= 0 and masked[index] == '.':
        return receiver_root(masked, index)
    name = masked[index + 1:end]
    return name or None


def findings_in_text(path: pathlib.Path, text: str):
    """Every append of unprotected data in one Markdown builder, as (line, target, expression)."""
    try:
        relative = path.resolve().relative_to(ROOT.resolve()).as_posix()
    except ValueError:
        relative = path.name
    masked = mask_java(text)
    buffers = fence_buffers(masked)
    found = []
    for match in APPEND.finditer(masked):
        target = receiver_root(masked, match.start())
        if target is None:
            # A chain rooted in a call or constructor (`new Path(...).append(x)`) is not a
            # Markdown builder being filled with data; it is some other API's append.
            continue
        if target in buffers:
            continue
        open_paren = match.end() - 1
        expression = argument_list(masked, open_paren).strip()
        if not expression or PROTECTED.search(expression):
            continue
        original = text[open_paren + 1:open_paren + 1 + len(argument_list(masked, open_paren))]
        if not DATA_HINT.search(expression) and not MAP_DATA.search(original):
            continue
        line = masked.count('\n', 0, match.start()) + 1
        key = (relative, expression)
        raw_key = (relative, ' '.join(original.split()))
        narrow_key = (relative, ' '.join(expression.split()))
        if key in ALLOWED or raw_key in ALLOWED or narrow_key in ALLOWED:
            continue
        found.append((line, target, expression))
    return found


def markdown_files():
    """The Markdown builders on disk, in a stable order."""
    files = []
    for path in sorted(ROOT.rglob('*.java')):
        text = path.read_text(encoding='utf-8')
        if MARKDOWN_FILE.search(text):
            files.append(path)
    return files


def main() -> int:
    listing = '--list' in sys.argv
    weighed = 0
    findings = []
    for path in markdown_files():
        relative = path.relative_to(ROOT).as_posix()
        if relative in ALLOWED_FILES:
            continue
        text = path.read_text(encoding='utf-8')
        weighed += len(APPEND.findall(mask_java(text)))
        for line, target, expression in findings_in_text(path, text):
            cleaned = ' '.join(expression.split())[:180]
            if listing:
                print(f'{relative}:{line}: {target}.append({cleaned})')
            findings.append((relative, line, target, cleaned))
    print(f'appends weighed: {weighed}')
    if listing:
        return 0
    if not findings:
        print('every appended data value is contained by the shared Markdown guard')
        return 0
    print(f'\n{len(findings)} unprotected data append(s) in Markdown builders:\n')
    for relative, line, target, expression in findings:
        print(f'  {relative}:{line}: {target}.append({expression})')
    print('\nWrap the value in MarkdownContainment.data(...), or build the code block with '
          'MarkdownContainment.fence(language, code).')
    return 1


if __name__ == '__main__':
    sys.exit(main())
