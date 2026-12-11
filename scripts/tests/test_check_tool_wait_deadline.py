#!/usr/bin/env python3
"""The wait-deadline census is checked against samples, so it keeps catching what it was written for.

The defect it exists for is silent: a tool that waits past the response deadline is still working
while the client is gone, and nothing in the build says a word. So the samples here are the shapes
that were live or could return - an unregistered maximum above the ceiling, a background budget at
a different value than the one registered, a tool that reads its own timeout instead of using the
shared reader, an endpoint that sets the JDK server's literal 600, a reader that forgot to apply
the ceiling, a generic soft wait that does not fit - and each has to be named.

The other half matters as much: the shapes that must be left alone. A wait at or below the ceiling,
a registered background budget at its pinned value, a tool that reads through TimeoutArgs, and an
endpoint that takes both JDK properties from ResponseDeadline all pass.

Run: python3 scripts/tests/test_check_tool_wait_deadline.py
"""

import importlib.util
import pathlib
import sys
import tempfile
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SCRIPTS))

SPEC = importlib.util.spec_from_file_location(
    "check_tool_wait_deadline", SCRIPTS / "check-tool-wait-deadline.py")
CHECKER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECKER)

DEADLINE = """class ResponseDeadline
{
    public static final String MAX_RESPONSE_TIME_PROPERTY = "sun.net.httpserver.maxRspTime";
    public static final String MAX_REQUEST_TIME_PROPERTY = "sun.net.httpserver.maxReqTime";
    public static final int SERVER_DEADLINE_SECONDS = 600;
    public static final int HEADROOM_SECONDS = 30;
    public static final int MAX_WAIT_SECONDS = SERVER_DEADLINE_SECONDS - HEADROOM_SECONDS;
}
"""

ENDPOINT = """class McpHttpEndpoint
{
    private static void configureJdkHttpTimeouts()
    {
        System.setProperty(ResponseDeadline.MAX_REQUEST_TIME_PROPERTY,
            String.valueOf(ResponseDeadline.SERVER_DEADLINE_SECONDS));
        System.setProperty(ResponseDeadline.MAX_RESPONSE_TIME_PROPERTY,
            String.valueOf(ResponseDeadline.SERVER_DEADLINE_SECONDS));
    }
}
"""

TIMEOUT_ARGS = """class TimeoutArgs
{
    public static int readSeconds(int seconds)
    {
        return ResponseDeadline.capWaitSeconds(seconds);
    }
}
"""

PENDING_EXECUTOR = """class PendingExecutor
{
    public static final long DEFAULT_SOFT_TIMEOUT_MS = 30_000L;
}
"""

DEFAULTS = {
    "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/support/ResponseDeadline.java": DEADLINE,
    "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/McpHttpEndpoint.java": ENDPOINT,
    "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/support/TimeoutArgs.java": TIMEOUT_ARGS,
    "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/support/PendingExecutor.java": PENDING_EXECUTOR,
}


def weigh(files, changed=None, budgets=None, readers=None):
    """What the census makes of a tree made of the defaults plus (or with) the named files.

    The two registries are supplied by the test rather than read from the module: the tree is a
    sample, so a registration meant for a real file must not answer for a sampled one, and the
    register-drift checks are exercised on their own.
    """
    tree = dict(files)
    if changed:
        for name, text in changed.items():
            if text is None:
                tree.pop(name, None)
            else:
                tree[name] = text
    saved = (CHECKER.BACKGROUND_BUDGETS, CHECKER.DIRECT_TIMEOUT_READERS)
    CHECKER.BACKGROUND_BUDGETS = dict(budgets or {})
    CHECKER.DIRECT_TIMEOUT_READERS = dict(readers or {})
    try:
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            for name, text in tree.items():
                path = root / "mcp" / "bundles" / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding="utf-8")
            return CHECKER.scan(root)
    finally:
        CHECKER.BACKGROUND_BUDGETS, CHECKER.DIRECT_TIMEOUT_READERS = saved


def tool(body):
    """A tool-shaped source holding one wait constant."""
    return ("class Probe\n"
            "{\n"
            "    private static final int MAX_TIMEOUT_SEC = " + body + ";\n"
            "}\n")


class TheDeadlineComesFromOneFile(unittest.TestCase):
    def test_the_cap_is_the_deadline_less_the_headroom(self):
        values, violations, _weighed = weigh(DEFAULTS)
        self.assertEqual([], violations)
        self.assertEqual(600, values["deadline"])
        self.assertEqual(570, values["cap"])

    def test_a_headroom_that_consumes_the_deadline_is_refused(self):
        broken = DEADLINE.replace("HEADROOM_SECONDS = 30", "HEADROOM_SECONDS = 600")
        _values, violations, _weighed = weigh(DEFAULTS, {
            "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/support/ResponseDeadline.java": broken})
        self.assertTrue(any("headroom" in violation for violation in violations), violations)

    def test_a_cap_that_is_not_the_difference_is_refused(self):
        broken = DEADLINE.replace(
            "MAX_WAIT_SECONDS = SERVER_DEADLINE_SECONDS - HEADROOM_SECONDS",
            "MAX_WAIT_SECONDS = 600")
        _values, violations, _weighed = weigh(DEFAULTS, {
            "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/support/ResponseDeadline.java": broken})
        self.assertTrue(any("MAX_WAIT_SECONDS" in violation for violation in violations),
                        violations)


class TheEndpointTakesTheDeadlineFromThatFile(unittest.TestCase):
    def test_a_literal_deadline_in_the_endpoint_is_refused(self):
        literal = ENDPOINT.replace(
            "System.setProperty(ResponseDeadline.MAX_REQUEST_TIME_PROPERTY,\n"
            "            String.valueOf(ResponseDeadline.SERVER_DEADLINE_SECONDS));",
            'System.setProperty("sun.net.httpserver.maxReqTime", "600");')
        _values, violations, _weighed = weigh(DEFAULTS, {
            "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/McpHttpEndpoint.java": literal})
        self.assertTrue(any("maxReqTime" in violation for violation in violations), violations)

    def test_an_endpoint_without_the_response_property_is_refused(self):
        missing = ENDPOINT.replace("MAX_RESPONSE_TIME_PROPERTY", "SOMETHING_ELSE")
        _values, violations, _weighed = weigh(DEFAULTS, {
            "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/McpHttpEndpoint.java": missing})
        self.assertTrue(any("MAX_RESPONSE_TIME_PROPERTY" in violation for violation in violations),
                        violations)


class TheSharedReaderAppliesTheCeiling(unittest.TestCase):
    def test_a_reader_without_the_cap_is_refused(self):
        uncapped = TIMEOUT_ARGS.replace("return ResponseDeadline.capWaitSeconds(seconds);",
                                       "return seconds;")
        _values, violations, _weighed = weigh(DEFAULTS, {
            "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/support/TimeoutArgs.java": uncapped})
        self.assertTrue(any("TimeoutArgs.java" in violation for violation in violations),
                        violations)

    def test_the_generic_soft_wait_must_fit_inside_one_request(self):
        too_long = PENDING_EXECUTOR.replace("30_000L", "900_000L")
        _values, violations, _weighed = weigh(DEFAULTS, {
            "ru.aiedt.mcp.server/src/ru/aiedt/mcp/server/support/PendingExecutor.java": too_long})
        self.assertTrue(any("soft wait" in violation for violation in violations), violations)


class AWaitConstantIsWeighed(unittest.TestCase):
    def test_a_constant_above_the_ceiling_is_refused(self):
        _values, violations, _weighed = weigh(DEFAULTS, {
            "probe.bundle/src/toolkit/ops/Probe.java": tool("1800")})
        self.assertTrue(any("MAX_TIMEOUT_SEC" in violation for violation in violations),
                        violations)

    def test_a_constant_at_the_ceiling_passes(self):
        _values, violations, weighed = weigh(DEFAULTS, {
            "probe.bundle/src/toolkit/ops/Probe.java": tool("570")})
        self.assertEqual([], violations)
        self.assertEqual(570, [item[3] for item in weighed
                               if item[2] == "MAX_TIMEOUT_SEC"][0])

    def test_milliseconds_are_read_as_milliseconds(self):
        text = ("class Probe\n{\n"
                "    private static final long WAIT_CEILING_MS = 900_000L;\n}\n")
        _values, violations, _weighed = weigh(DEFAULTS, {
            "probe.bundle/src/toolkit/ops/Probe.java": text})
        self.assertTrue(any("WAIT_CEILING_MS" in violation for violation in violations),
                        violations)

    def test_a_registered_background_budget_is_accepted_at_its_value(self):
        budgets = {("probe.bundle", "toolkit/ops/Probe.java", "MAX_TIMEOUT_SEC"):
                   (1800, "a probe whose work runs in the background")}
        _values, violations, _weighed = weigh(DEFAULTS, {
            "probe.bundle/src/toolkit/ops/Probe.java": tool("1800")}, budgets=budgets)
        self.assertEqual([], violations)

    def test_a_background_budget_that_grew_is_refused(self):
        budgets = {("probe.bundle", "toolkit/ops/Probe.java", "MAX_TIMEOUT_SEC"):
                   (1800, "a probe whose work runs in the background")}
        _values, violations, _weighed = weigh(DEFAULTS, {
            "probe.bundle/src/toolkit/ops/Probe.java": tool("2400")}, budgets=budgets)
        self.assertTrue(any("pins 1800" in violation for violation in violations), violations)

    def test_a_registered_budget_that_is_gone_is_refused(self):
        budgets = {("probe.bundle", "toolkit/ops/Probe.java", "MAX_TIMEOUT_SEC"):
                   (1800, "a probe whose work runs in the background")}
        _values, violations, _weighed = weigh(DEFAULTS, budgets=budgets)
        self.assertTrue(any("no longer weighs" in violation for violation in violations),
                        violations)


class ACallerTimeoutIsReadThroughTheSharedReader(unittest.TestCase):
    DIRECT = ("class Probe\n{\n"
              "    int read(java.util.Map<String, String> params)\n"
              "    {\n"
              "        return ru.aiedt.mcp.server.wire.JsonUtils.extractIntArgument(\n"
              "            params, \"timeoutSeconds\", 60);\n"
              "    }\n"
              "}\n")

    SHARED = ("class Probe\n{\n"
              "    int read(java.util.Map<String, String> params)\n"
              "    {\n"
              "        return ru.aiedt.mcp.server.support.TimeoutArgs.readSeconds(\n"
              "            params, 60, 1, 0);\n"
              "    }\n"
              "}\n")

    def test_an_unregistered_direct_read_is_refused(self):
        _values, violations, _weighed = weigh(DEFAULTS, {
            "probe.bundle/src/toolkit/ops/Probe.java": self.DIRECT})
        self.assertTrue(any("reads timeoutSeconds itself" in violation
                            for violation in violations), violations)

    def test_a_registered_direct_read_is_left_alone(self):
        readers = {("probe.bundle", "toolkit/ops/Probe.java"): "a probe with its own budget"}
        _values, violations, _weighed = weigh(DEFAULTS, {
            "probe.bundle/src/toolkit/ops/Probe.java": self.DIRECT}, readers=readers)
        self.assertEqual([], violations)

    def test_a_read_through_the_shared_reader_passes(self):
        _values, violations, _weighed = weigh(DEFAULTS, {
            "probe.bundle/src/toolkit/ops/Probe.java": self.SHARED})
        self.assertEqual([], violations)

    def test_a_registered_reader_that_is_gone_is_refused(self):
        readers = {("probe.bundle", "toolkit/ops/Probe.java"): "a probe with its own budget"}
        _values, violations, _weighed = weigh(DEFAULTS, readers=readers)
        self.assertTrue(any("no longer reads one" in violation for violation in violations),
                        violations)


if __name__ == "__main__":
    unittest.main(verbosity=2)
