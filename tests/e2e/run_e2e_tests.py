#!/usr/bin/env python3
"""
AI-EDT - End-to-End Test Suite

Tests all MCP tools by sending HTTP requests to a running MCP server.
Requires a running EDT instance with the MCP plugin and a loaded test configuration.

Usage:
    python run_e2e_tests.py [--host HOST] [--port PORT] [--project PROJECT]

Environment variables:
    MCP_HOST    - MCP server host (default: localhost)
    MCP_PORT    - MCP server port (default: 12250)
    MCP_PROJECT - EDT project name (default: AiEdtProbe)
"""

import argparse
import base64
import json
import os
import re
import sys
import tempfile
import time
import urllib.request
import urllib.error
import zlib
from dataclasses import dataclass, field
from typing import Any


# ──────────────────────────────────────────────────────────────────────────────
# Configuration
# ──────────────────────────────────────────────────────────────────────────────

@dataclass
class Config:
    host: str = "localhost"
    port: int = 12250
    project: str = "AiEdtProbe"
    # The write phase creates projects and edits forms, so it never runs by
    # accident: a suite pointed at somebody's working session must stay
    # read-only unless the caller says otherwise.
    write_phase: bool = False
    scratch_project: str = "AiEdtE2EScratch"

    @property
    def scratch_external_project(self) -> str:
        """Container project for the external-object checks.

        Derived rather than configurable: it always has to be created next to the
        scratch project and deleted with it, so a second knob would only let the
        two drift apart.
        """
        return self.scratch_project + "Ext"

    @property
    def base_url(self) -> str:
        return f"http://{self.host}:{self.port}"

    @property
    def mcp_url(self) -> str:
        return f"{self.base_url}/mcp"

    @property
    def health_url(self) -> str:
        return f"{self.base_url}/health"


# ──────────────────────────────────────────────────────────────────────────────
# JSON-RPC client
# ──────────────────────────────────────────────────────────────────────────────

_request_id = 0


def next_id() -> int:
    global _request_id
    _request_id += 1
    return _request_id


def send_jsonrpc(url: str, method: str, params: dict | None = None,
                 session_id: str | None = None, timeout: int = 120) -> dict:
    """Send a JSON-RPC 2.0 request and return parsed response."""
    payload = {
        "jsonrpc": "2.0",
        "id": next_id(),
        "method": method,
    }
    if params is not None:
        payload["params"] = params

    data = json.dumps(payload).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    if session_id:
        headers["MCP-Session-Id"] = session_id

    req = urllib.request.Request(url, data=data, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            body = resp.read().decode("utf-8")
            return json.loads(body)
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8") if e.fp else ""
        return {"error": {"code": e.code, "message": f"HTTP {e.code}: {body}"}}
    except urllib.error.URLError as e:
        return {"error": {"code": -1, "message": str(e.reason)}}


def call_tool(url: str, tool_name: str, arguments: dict | None = None,
              session_id: str | None = None, timeout: int = 120) -> dict:
    """Call an MCP tool via tools/call."""
    params = {"name": tool_name}
    if arguments:
        params["arguments"] = arguments
    return send_jsonrpc(url, "tools/call", params, session_id, timeout)


# ──────────────────────────────────────────────────────────────────────────────
# PNG inspection
#
# A picture that is named like a form and is a blank surface is not a pass. The
# resource name says which surface the capture came from; only the pixels say
# whether there was anything on it, so the blob is decoded and read.
# ──────────────────────────────────────────────────────────────────────────────

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"

# Points sampled across each row, and what a picture has to show.
#
# Every row is sampled, up to this many columns of it. A square grid of rows and
# columns would be cheaper and wrong for the frame this check exists for: a strip
# along one edge is either stepped over entirely - and a blank surface passes -
# or lands on as a whole sampled row, which reads as one per cent of the picture
# when it is one row in 480. With every row sampled, the strip is neither missed
# nor overweighted, and its share is the share of the picture.
#
# A blank surface answers one colour, or one colour with that strip. Eight
# distinct colours is far below what any drawn form shows - a background, a
# frame, field fills, captions, a tab strip and antialiased text - and far above
# a two-tone surface. The share rule is what refuses the 1242x907 frame that made
# this check exist: 99.89 per cent black with one row of pixels at its top.
PNG_SAMPLE_COLUMNS = 96
MIN_PICTURE_COLOURS = 8
MAX_ONE_COLOUR_SHARE = 0.99


@dataclass
class PictureVariety:
    """What a sampled picture holds: how many colours, and how much of it one covers."""

    distinct: int
    dominant_share: float
    width: int
    height: int

    def is_picture(self) -> bool:
        """Whether these pixels carry a picture rather than a blank surface.

        Two rules, because the two failures differ: a flat frame has one colour,
        and a frame from a region that was mostly off the display has one colour
        plus a strip. Squeezing that strip into one per cent of the samples is what
        the second rule refuses.
        """
        return (self.distinct >= MIN_PICTURE_COLOURS
                and self.dominant_share <= MAX_ONE_COLOUR_SHARE)


def picture_variety(png: bytes, columns: int = PNG_SAMPLE_COLUMNS) -> PictureVariety:
    """Samples a PNG row by row and reports its colours.

    Decoded here rather than with an image library because the suite runs on the
    EDT machine with the standard library only. SWT writes 8-bit RGB or RGBA, and
    those are the only colour types accepted: a guess at another depth would
    report colours the picture does not have.
    """
    width, height, channels, rows = decode_png(png)
    if width <= 0 or height <= 0:
        raise ValueError(f"a PNG with no pixels: {width}x{height}")

    across = min(width, columns)
    counts: dict[tuple[int, int, int], int] = {}
    sampled = 0

    for row in rows:
        for column in range(across):
            x = 0 if across == 1 else column * (width - 1) // (across - 1)
            at = x * channels
            colour = (row[at], row[at + 1], row[at + 2])
            counts[colour] = counts.get(colour, 0) + 1
            sampled += 1

    dominant = max(counts.values()) if counts else 0
    return PictureVariety(distinct=len(counts), dominant_share=dominant / sampled,
                          width=width, height=height)


def decode_png(png: bytes) -> tuple[int, int, int, list[bytes]]:
    """Decodes an 8-bit, non-interlaced PNG into its unfiltered scanlines.

    Returns ``(width, height, channels, rows)``, one ``bytes`` per scanline. The
    filters are undone row by row because each one may refer to the row above.
    """
    if not png.startswith(PNG_SIGNATURE):
        raise ValueError("not a PNG: the signature is missing")

    width = height = channels = None
    compressed = bytearray()
    at = len(PNG_SIGNATURE)
    while at + 8 <= len(png):
        length = int.from_bytes(png[at:at + 4], "big")
        chunk_type = png[at + 4:at + 8]
        data = png[at + 8:at + 8 + length]
        at += 12 + length  # length, type, data, CRC
        if chunk_type == b"IHDR":
            width = int.from_bytes(data[0:4], "big")
            height = int.from_bytes(data[4:8], "big")
            depth, colour_type, _, _, interlace = data[8], data[9], data[10], data[11], data[12]
            if depth != 8:
                raise ValueError(f"PNG bit depth {depth} is not 8, which is all this decode reads")
            if interlace != 0:
                raise ValueError("an interlaced PNG is not decoded here")
            channels = {0: 1, 2: 3, 4: 2, 6: 4}.get(colour_type)
            if channels is None or colour_type not in (2, 6):
                raise ValueError(
                    f"PNG colour type {colour_type} is not RGB or RGBA, so its colours "
                    "cannot be read without decoding a palette this suite does not need")
        elif chunk_type == b"IDAT":
            compressed += data
        elif chunk_type == b"IEND":
            break

    if width is None or channels is None:
        raise ValueError("PNG holds no IHDR chunk")

    raw = zlib.decompress(bytes(compressed))
    stride = width * channels
    rows: list[bytes] = []
    previous = bytearray(stride)
    at = 0
    for _ in range(height):
        filter_type = raw[at]
        at += 1
        line = bytearray(raw[at:at + stride])
        at += stride
        unfilter_line(filter_type, line, previous, channels)
        rows.append(bytes(line))
        previous = line
    return width, height, channels, rows


def unfilter_line(filter_type: int, line: bytearray, previous: bytearray, channels: int) -> None:
    """Undoes one PNG scanline filter in place.

    ``None`` is copied as it is, which is what SWT's own writer produces and the
    quick path; the other four are the definitions of the format, and are here so
    a picture written by anything else is still read rather than reported blank.
    """
    if filter_type == 0:
        return
    if filter_type == 1:  # Sub
        for index in range(channels, len(line)):
            line[index] = (line[index] + line[index - channels]) & 0xFF
    elif filter_type == 2:  # Up
        for index in range(len(line)):
            line[index] = (line[index] + previous[index]) & 0xFF
    elif filter_type == 3:  # Average
        for index in range(len(line)):
            left = line[index - channels] if index >= channels else 0
            line[index] = (line[index] + ((left + previous[index]) >> 1)) & 0xFF
    elif filter_type == 4:  # Paeth
        for index in range(len(line)):
            left = line[index - channels] if index >= channels else 0
            up = previous[index]
            up_left = previous[index - channels] if index >= channels else 0
            line[index] = (line[index] + _paeth(left, up, up_left)) & 0xFF
    else:
        raise ValueError(f"PNG filter type {filter_type} is not one of 0-4")


def _paeth(left: int, up: int, up_left: int) -> int:
    """The predictor PNG's Paeth filter uses: whichever neighbour is closest."""
    estimate = left + up - up_left
    to_left = abs(estimate - left)
    to_up = abs(estimate - up)
    to_up_left = abs(estimate - up_left)
    if to_left <= to_up and to_left <= to_up_left:
        return left
    if to_up <= to_up_left:
        return up
    return up_left


# ──────────────────────────────────────────────────────────────────────────────
# Test result tracking
# ──────────────────────────────────────────────────────────────────────────────

@dataclass
class TestResult:
    name: str
    passed: bool
    duration_ms: float = 0
    message: str = ""
    response: dict = field(default_factory=dict)
    skipped: bool = False


class SkipTest(Exception):
    """Raised when a check has no data to run against.

    A check that finds nothing to assert on must not report a pass: the two are
    indistinguishable in a summary, and "green" then means "we never looked".
    Every skip carries the reason and is printed and counted separately.
    """


class TestRunner:
    def __init__(self, config: Config):
        self.config = config
        self.results: list[TestResult] = []
        self.session_id: str | None = None

    def run_all(self) -> bool:
        """Run all tests and return True if all passed."""
        print(f"\n{'='*70}")
        print(f"  AI-EDT E2E Tests")
        print(f"  Server: {self.config.mcp_url}")
        print(f"  Project: {self.config.project}")
        print(f"{'='*70}\n")

        # Phase 1: Health & Protocol
        self._section("Protocol Tests")
        self._test("health_check", self.test_health_check)
        self._test("initialize", self.test_initialize)
        self._test("tools_list", self.test_tools_list)
        self._test("invalid_method", self.test_invalid_method)
        self._test("invalid_jsonrpc", self.test_invalid_jsonrpc)
        self._test("tool_not_found", self.test_tool_not_found)

        # Phase 2: Tools (no project needed)
        self._section("Standalone Tools")
        self._test("get_edt_version", self.test_get_edt_version)
        self._test("list_projects", self.test_list_projects)
        self._test("get_platform_documentation", self.test_get_platform_documentation)
        self._test("get_check_description", self.test_get_check_description)

        # Phase 3: Tools requiring a project
        self._section("Project Tools")
        self._test("get_configuration_properties", self.test_get_configuration_properties)
        self._test("get_metadata_objects", self.test_get_metadata_objects)
        self._test("get_metadata_objects_catalogs", self.test_get_metadata_objects_catalogs)
        self._test("get_metadata_details", self.test_get_metadata_details)
        self._test("get_problem_summary", self.test_get_problem_summary)
        self._test("get_project_errors", self.test_get_project_errors)
        self._test("get_tags", self.test_get_tags)
        self._test("get_bookmarks", self.test_get_bookmarks)
        self._test("get_tasks", self.test_get_tasks)

        # Phase 4: BSL code tools
        self._section("BSL Code Tools")
        self._test("list_modules", self.test_list_modules)
        self._test("get_module_structure", self.test_get_module_structure)
        self._test("read_module_source", self.test_read_module_source)
        self._test("read_method_source", self.test_read_method_source)
        self._test("search_in_code", self.test_search_in_code)
        self._test("search_in_code_count", self.test_search_in_code_count)

        # Phase 5: Advanced tools
        self._section("Advanced Tools")
        self._test("find_references", self.test_find_references)
        self._test("get_applications", self.test_get_applications)
        self._test("get_form_screenshot", self.test_get_form_screenshot)

        # Phase 6: The paths that reach the infobase and the disk. Off by default -
        # these create a project, edit a form and build a binary. Every check here
        # exists because the headless suite cannot see it: it runs without an
        # infobase, so an operation that reports success while producing nothing
        # looks identical to one that worked.
        if self.config.write_phase:
            self._section("Infobase & Write Path")
            self._test("create_project_really_creates", self.test_create_project_really_creates)
            self._test("dry_run_deletion_keeps_the_unique_fixture",
                       self.test_dry_run_deletion_keeps_the_unique_fixture)
            self._test("confirmed_dry_run_preserves_the_unique_fixture",
                       self.test_confirmed_dry_run_preserves_the_unique_fixture)
            self._test("table_defaults_are_infobase_safe", self.test_table_defaults_are_infobase_safe)
            self._test("external_object_project_really_creates",
                       self.test_external_object_project_really_creates)
            self._test("export_object_reports_the_file_it_wrote",
                       self.test_export_object_reports_the_file_it_wrote)
            self._test("export_object_refuses_a_missing_object",
                       self.test_export_object_refuses_a_missing_object)
            self._test("import_external_object_refuses_a_non_binary",
                       self.test_import_external_object_refuses_a_non_binary)
            self._test("unpack_refuses_a_missing_source", self.test_unpack_refuses_a_missing_source)
            self._test("marker_corrections_resolves_a_reported_check",
                       self.test_marker_corrections_resolves_a_reported_check)
            self._test("scratch_projects_removed", self.test_scratch_projects_removed)
        else:
            print("\n--- Infobase & Write Path (skipped: pass --write to run) ---")

        # Summary
        self._print_summary()
        return all(r.passed for r in self.results)

    def _section(self, title: str):
        print(f"\n--- {title} ---")

    def _test(self, name: str, fn):
        start = time.time()
        try:
            returned = fn()
            duration_ms = (time.time() - start) * 1000
            result = TestResult(
                name=name, passed=True, duration_ms=duration_ms,
                response=returned if isinstance(returned, dict) else {})
            self.results.append(result)
            print(f"  PASS  {name} ({duration_ms:.0f}ms)")
        except SkipTest as e:
            duration_ms = (time.time() - start) * 1000
            result = TestResult(name=name, passed=True, duration_ms=duration_ms,
                                message=str(e), skipped=True)
            self.results.append(result)
            print(f"  SKIP  {name} ({duration_ms:.0f}ms): {e}")
        except AssertionError as e:
            duration_ms = (time.time() - start) * 1000
            result = TestResult(name=name, passed=False, duration_ms=duration_ms,
                                message=str(e))
            self.results.append(result)
            print(f"  FAIL  {name} ({duration_ms:.0f}ms): {e}")
        except Exception as e:
            duration_ms = (time.time() - start) * 1000
            result = TestResult(name=name, passed=False, duration_ms=duration_ms,
                                message=f"Exception: {e}")
            self.results.append(result)
            print(f"  ERROR {name} ({duration_ms:.0f}ms): {e}")

    def _print_summary(self):
        skipped = sum(1 for r in self.results if r.skipped)
        passed = sum(1 for r in self.results if r.passed and not r.skipped)
        failed = sum(1 for r in self.results if not r.passed)
        total = len(self.results)
        total_time = sum(r.duration_ms for r in self.results)

        print(f"\n{'='*70}")
        print(f"  Results: {passed}/{total} passed, {failed} failed, {skipped} skipped ")
        print(f"  Total time: {total_time/1000:.1f}s")
        print(f"{'='*70}")

        if skipped > 0:
            # Printed on its own: a skip means a path was NOT covered this run, and
            # burying that in the pass count is how a suite starts lying.
            print(f"\n  Skipped (no data to assert on):")
            for r in self.results:
                if r.skipped:
                    print(f"    - {r.name}: {r.message}")

        if failed > 0:
            print(f"\n  Failed tests:")
            for r in self.results:
                if not r.passed:
                    print(f"    - {r.name}: {r.message}")
            print()

    # ──────────────────────────────────────────────────────────────────────
    # Helpers
    # ──────────────────────────────────────────────────────────────────────

    def _assert_success(self, resp: dict, msg: str = ""):
        """Assert JSON-RPC response has result (no error)."""
        assert "error" not in resp or resp.get("error") is None, \
            f"Expected success but got error: {resp.get('error')} {msg}"
        assert "result" in resp, f"Missing 'result' in response {msg}"

    def _assert_error(self, resp: dict, code: int | None = None, msg: str = ""):
        """Assert JSON-RPC response is an error."""
        assert "error" in resp and resp["error"] is not None, \
            f"Expected error but got success {msg}"
        if code is not None:
            assert resp["error"]["code"] == code, \
                f"Expected error code {code}, got {resp['error']['code']} {msg}"

    def _call(self, tool_name: str, args: dict | None = None, timeout: int = 120) -> dict:
        return call_tool(self.config.mcp_url, tool_name, args, self.session_id, timeout)

    def _call_until_done(self, tool_name: str, args: dict | None = None, timeout: int = 120,
                         tries: int = 6, wait_s: int = 10) -> dict:
        """Calls a tool that may answer `Pending` and waits for the real answer.

        Thick-client work runs in the background and the first reply can be a
        placeholder. Asserting on that placeholder would test the queue, not the
        operation, so the same call is repeated - which is how the server's own
        resume contract works - until a final payload arrives.
        """
        resp = self._call(tool_name, args, timeout)
        for _ in range(tries - 1):
            squeezed = "".join(self._get_result_text(resp).split())
            if '"status":"Pending"' not in squeezed:
                return resp
            time.sleep(wait_s)
            resp = self._call(tool_name, args, timeout)
        return resp

    def _get_result_text(self, resp: dict) -> str:
        """Extract text content from tool call result."""
        result = resp.get("result", {})
        content = result.get("content", [])
        if content and content[0].get("type") == "text":
            return content[0].get("text", "")
        if content and content[0].get("type") == "resource":
            res = content[0].get("resource", {})
            return res.get("text", "")
        return ""

    def _get_structured_content(self, resp: dict) -> Any:
        """Extract structuredContent from tool call result."""
        return resp.get("result", {}).get("structuredContent")

    def _payload(self, resp: dict) -> str:
        """Everything the server said, whichever channel it used.

        Some tools answer with the JSON in the text content, others put it in
        structuredContent and leave the text as "Done". Reading only the text
        makes an assertion pass against the word "Done" while testing nothing -
        which is exactly how the first version of the write phase went green
        without reaching the code it named.
        """
        parts = [self._get_result_text(resp)]
        structured = self._get_structured_content(resp)
        if structured is not None:
            parts.append(json.dumps(structured, ensure_ascii=False))
        return "\n".join(p for p in parts if p)

    @staticmethod
    def _squeeze(text: str) -> str:
        """Whitespace-free copy, so `"success": true` and `"success":true` match alike."""
        return "".join(text.split())

    def _assert_refused(self, resp: dict, msg: str) -> str:
        """The operation must NOT claim success. Returns the payload for further checks."""
        payload = self._payload(resp)
        assert payload, f"{msg}: the server said nothing at all"
        assert '"success":true' not in self._squeeze(payload), f"{msg}: {payload[:400]}"
        return payload

    def _assert_did(self, resp: dict, msg: str) -> str:
        """The operation must claim success; returns its payload.

        Kept for the older write-phase checks. It rejects an explicit failure, but
        an empty or missing payload is not a positive observation. The deletion
        regression does not use it for that reason.
        """
        payload = self._payload(resp)
        squeezed = self._squeeze(payload)
        assert '"success":false' not in squeezed and not squeezed.startswith("Error:"), \
            f"{msg}: {payload[:400]}"
        return payload

    def _scratch_dir(self) -> str:
        """A real directory for binaries this run writes. Created on demand."""
        path = os.path.join(tempfile.gettempdir(), "aiedt-e2e")
        os.makedirs(path, exist_ok=True)
        return path

    # ──────────────────────────────────────────────────────────────────────
    # Protocol Tests
    # ──────────────────────────────────────────────────────────────────────

    def test_health_check(self):
        req = urllib.request.Request(self.config.health_url)
        with urllib.request.urlopen(req, timeout=10) as resp:
            body = json.loads(resp.read().decode("utf-8"))
            assert body.get("status") == "ok", f"Health check failed: {body}"

    def test_initialize(self):
        resp = send_jsonrpc(self.config.mcp_url, "initialize", {
            "protocolVersion": "2025-11-25",
            "capabilities": {},
            "clientInfo": {"name": "e2e-test", "version": "1.0.0"}
        })
        self._assert_success(resp)
        result = resp["result"]
        assert "protocolVersion" in result, "Missing protocolVersion"
        assert "serverInfo" in result, "Missing serverInfo"

        # Try to extract session ID from headers or use a dummy
        self.session_id = "e2e-test-session"

    def test_tools_list(self):
        resp = send_jsonrpc(self.config.mcp_url, "tools/list",
                            session_id=self.session_id)
        self._assert_success(resp)
        tools = resp["result"].get("tools", [])
        assert len(tools) > 0, "No tools registered"
        names = [t["name"] for t in tools]
        # What tools/list advertises is the canonical surface, not everything that
        # answers: a tool a facade absorbed stays callable but is deliberately not
        # listed. Asserting a hidden alias here failed against a correct server.
        for tool in ["get_edt_version", "project_admin", "get_metadata_objects"]:
            assert tool in names, f"Missing tool: {tool}"
        # And the other half of that contract: absorbed names still answer.
        absorbed = self._call("list_projects", {})
        self._assert_success(absorbed, "an absorbed alias must stay callable")

    def test_invalid_method(self):
        resp = send_jsonrpc(self.config.mcp_url, "nonexistent/method",
                            session_id=self.session_id)
        self._assert_error(resp, McpConstants.ERROR_METHOD_NOT_FOUND)

    def test_invalid_jsonrpc(self):
        """Send a request with wrong JSON-RPC version."""
        payload = json.dumps({
            "jsonrpc": "1.0",
            "id": next_id(),
            "method": "initialize"
        }).encode("utf-8")
        headers = {"Content-Type": "application/json"}
        req = urllib.request.Request(self.config.mcp_url, data=payload,
                                    headers=headers, method="POST")
        with urllib.request.urlopen(req, timeout=10) as resp:
            body = json.loads(resp.read().decode("utf-8"))
            assert "error" in body, "Expected error for invalid JSON-RPC version"

    def test_tool_not_found(self):
        resp = self._call("nonexistent_tool_xyz")
        self._assert_error(resp, McpConstants.ERROR_METHOD_NOT_FOUND)

    # ──────────────────────────────────────────────────────────────────────
    # Standalone Tools
    # ──────────────────────────────────────────────────────────────────────

    def test_get_edt_version(self):
        resp = self._call("get_edt_version")
        self._assert_success(resp)
        text = self._get_result_text(resp)
        assert len(text) > 0, "Empty EDT version"

    def test_list_projects(self):
        resp = self._call("list_projects")
        self._assert_success(resp)

    def test_get_platform_documentation(self):
        resp = self._call("get_platform_documentation", {
            "typeName": "Array"
        })
        self._assert_success(resp)

    def test_get_check_description(self):
        resp = self._call("get_check_description", {
            "checkId": "begin-transaction"
        })
        self._assert_success(resp)

    # ──────────────────────────────────────────────────────────────────────
    # Project Tools
    # ──────────────────────────────────────────────────────────────────────

    def test_get_configuration_properties(self):
        resp = self._call("get_configuration_properties", {
            "projectName": self.config.project
        })
        self._assert_success(resp)

    def test_get_metadata_objects(self):
        resp = self._call("get_metadata_objects", {
            "projectName": self.config.project
        })
        self._assert_success(resp)

    def test_get_metadata_objects_catalogs(self):
        resp = self._call("get_metadata_objects", {
            "projectName": self.config.project,
            "metadataType": "catalogs"
        })
        self._assert_success(resp)

    def test_get_metadata_details(self):
        resp = self._call("get_metadata_details", {
            "projectName": self.config.project,
            "objectFqns": ["Catalog.ProbeItems"]
        })
        self._assert_success(resp)

    def test_get_problem_summary(self):
        resp = self._call("get_problem_summary", {
            "projectName": self.config.project
        })
        self._assert_success(resp)

    def test_get_project_errors(self):
        resp = self._call("get_project_errors", {
            "projectName": self.config.project
        })
        self._assert_success(resp)

    def test_get_tags(self):
        resp = self._call("get_tags", {
            "projectName": self.config.project
        })
        self._assert_success(resp)

    def test_get_bookmarks(self):
        resp = self._call("get_bookmarks")
        self._assert_success(resp)

    def test_get_tasks(self):
        resp = self._call("get_tasks", {
            "projectName": self.config.project
        })
        self._assert_success(resp)

    # ──────────────────────────────────────────────────────────────────────
    # BSL Code Tools
    # ──────────────────────────────────────────────────────────────────────

    def test_list_modules(self):
        resp = self._call("list_modules", {
            "projectName": self.config.project
        })
        self._assert_success(resp)

    def test_get_module_structure(self):
        resp = self._call("get_module_structure", {
            "projectName": self.config.project,
            "modulePath": "CommonModules/ProbeApi/Module.bsl"
        })
        self._assert_success(resp)

    def test_read_module_source(self):
        resp = self._call("read_module_source", {
            "projectName": self.config.project,
            "modulePath": "CommonModules/ProbeApi/Module.bsl"
        })
        self._assert_success(resp)

    def test_read_method_source(self):
        resp = self._call("read_method_source", {
            "projectName": self.config.project,
            "modulePath": "CommonModules/ProbeApi/Module.bsl",
            "methodName": "ПосчитатьИтог"
        })
        # A Cyrillic method name on purpose: name matching that works on latin
        # identifiers can still miss every real 1C one.
        self._assert_success(resp)

    def test_search_in_code(self):
        resp = self._call("search_in_code", {
            "projectName": self.config.project,
            "query": "Запрос"
        })
        self._assert_success(resp)

    def test_search_in_code_count(self):
        resp = self._call("search_in_code", {
            "projectName": self.config.project,
            "query": "Запрос",
            "outputMode": "count"
        })
        self._assert_success(resp)

    # ──────────────────────────────────────────────────────────────────────
    # Advanced Tools
    # ──────────────────────────────────────────────────────────────────────

    def test_find_references(self):
        resp = self._call("find_references", {
            "projectName": self.config.project,
            "objectFqn": "CommonModule.ProbeApi"
        })
        self._assert_success(resp)

    def test_get_applications(self):
        resp = self._call("get_applications", {
            "projectName": self.config.project
        })
        self._assert_success(resp)

    def test_get_form_screenshot(self):
        """A form picture that holds pixels, or the documented refusal that names the options.

        The tool does not switch EDT's render mode to take one screenshot: the mode
        is fixed when EDT starts, and flipping it under a running IDE relayouts
        every open form for the rest of the session. So the outcome depends on how
        the stand was started - with `-DnativeFormBufferedLayoutRender=true` it
        hands back a PNG whose resource name says the picture came from the
        offscreen buffer; on a default Windows install the picture is a copy of the
        visible designer and the name says `windowCapture`; with native rendering
        off it is a print of the SWT-drawn canvas. A picture that is refused - the
        editor minimized, another tab in front, EDT not drawing the form on the
        surface, the screen copy coming back empty - has to name the two VM
        options that give EDT a buffer. Either is a pass; a resource name on a
        blank surface, a picture that does not say where it came from, or a
        refusal that does not name the options is not.

        The name is not evidence. A capture answered `success:true` with a
        `-windowCapture.png` resource that was 99.89 per cent black and one row of
        pixels at its top, so the blob is decoded here and its pixels are read: at
        least MIN_PICTURE_COLOURS distinct colours over every row of the picture,
        sampled PNG_SAMPLE_COLUMNS times across, and no single colour covering more
        than MAX_ONE_COLOUR_SHARE of those points. `picture_variety` and
        `decode_png` are the whole check and are exercised without a server by
        scripts/tests/test_e2e_png_variety.py.
        """
        resp = self._call("get_form_screenshot", {
            "projectName": self.config.project,
            "formPath": "CommonForm.ProbeForm"
        }, timeout=180)
        self._assert_success(resp)

        content = resp.get("result", {}).get("content", [])
        if content and content[0].get("type") == "resource":
            resource = content[0].get("resource", {})
            uri = resource.get("uri", "")
            assert re.search(r"-(bufferedNative|canvas|windowCapture)\.png$", uri), (
                "the picture resource name has to say which surface it came from, got "
                f"{uri!r}")
            blob = resource.get("blob", "")
            assert blob, (
                f"the picture resource {uri!r} carries no PNG blob, so there are no pixels to "
                "check and the capture cannot be told apart from an empty answer")
            variety = picture_variety(base64.b64decode(blob))
            assert variety.is_picture(), (
                "the resource is named like a form picture and its pixels are a blank surface: "
                f"{variety.distinct} distinct colours over {PNG_SAMPLE_COLUMNS} points of every "
                f"row, the most common one covering {variety.dominant_share:.2%} of the points of "
                f"a {variety.width}x{variety.height} picture. A surface that came back empty has to "
                "be refused by the tool, not named as a form")
            return resp

        payload = self._payload(resp)
        squeezed = self._squeeze(payload)
        assert "-DnativeFormBufferedLayoutRender=true" in payload, (
            "the refusal has to name the VM option that gives EDT an offscreen buffer, got "
            f"{payload[:400]}")
        assert "-Djava.io.tmpdir=" in payload, (
            "the refusal has to name the buffer directory option and its trailing separator, "
            f"got {payload[:400]}")
        assert "1cedt.ini" in payload, (
            f"the refusal has to name the launcher ini the options go in, got {payload[:400]}")
        assert '"success":true' not in squeezed, (
            "a refusal must not claim success, got " + payload[:400])
        return resp


# ──────────────────────────────────────────────────────────────────────────────
# MCP error codes (mirrored from Java)
# ──────────────────────────────────────────────────────────────────────────────

    # ──────────────────────────────────────────────────────────────────────
    # Infobase and write-path tests
    #
    # These assert the postcondition, not the reply. Every one of them covers a
    # case where the server answered success and produced nothing - the failure
    # this project keeps rediscovering, and the one a headless run cannot catch.
    # ──────────────────────────────────────────────────────────────────────

    def test_create_project_really_creates(self):
        """A created project has to exist afterwards, not just be reported."""
        self._call("delete_project", {"projectName": self.config.scratch_project,
                                      "confirm": True}, timeout=180)
        # Same trap as the external project below: a leftover of the same name makes
        # create answer alreadyExists, and the listing would then confirm a project
        # this run never created.
        listed_before = self._get_result_text(self._call("list_projects", {}, timeout=120))
        assert self.config.scratch_project not in listed_before, (
            f"'{self.config.scratch_project}' is still in the workspace after delete_project, so a "
            "create cannot be told apart from what was already there - remove it and re-run")
        resp = self._call("create_project", {"projectName": self.config.scratch_project,
                                             "version": "8.3.21"}, timeout=300)
        self._assert_success(resp, "create_project")
        assert '"alreadyExists":true' not in self._squeeze(self._payload(resp)), \
            "create_project found the project already there, so nothing was created"
        listed = self._get_result_text(self._call("list_projects", {}, timeout=120))
        assert self.config.scratch_project in listed, \
            "create_project reported success but the project is not in the workspace"
        # _test continues after a failure and otherwise stores no response. A bound
        # method rejects setattr, so the real runner records this returned object.
        return resp

    # Adapted from the E2E regression in
    # https://github.com/Desko77/ai-edt/pull/70 by smartybit. Only the scenario is
    # transplanted: the production deletion fix is already integrated and is not
    # copied from that pull request. CommandGroup is not a create_object type in
    # this baseline, so the uniquely named fixture is a Catalog the scratch project
    # can actually create. Presence and absence come only from a separate metadata
    # lookup; a deletion response is never evidence about the model.
    #
    # run_all continues after a failed scratch-project creation, and _assert_did
    # only rejects an explicit failure. This regression therefore proves its own
    # project and fixture before any deletion call. A malformed observation raises
    # here, so it cannot pass the mutating gate.
    ISSUE68_FIXTURE = "Issue68DryRun"
    ISSUE68_KIND = "Catalog"
    ISSUE68_MUTATING_OPERATIONS = frozenset({
        "remove_object", "delete_metadata_object"})

    @staticmethod
    def _positive_json_object(resp: dict, msg: str) -> dict:
        """Return one successful tool JSON object, or refuse the observation.

        A transport error, an MCP isError, an empty body, a missing result, and a
        tool payload that is not one JSON object are all refusals. None of them is
        rewritten into a success.

        The payload is taken from where the tool put it. A JSON-response tool sends
        it in structuredContent and leaves only a one-line summary in the text
        block, while plain-text mode - and a tool that answers with text at all -
        sends the same JSON as the text. Both are the server's own answer, so both
        are read, the structured one first because it is the authoritative shape;
        reading the summary where the payload lives would test the line, not the
        answer.
        """
        if not isinstance(resp, dict):
            raise AssertionError(f"{msg}: response is not an object")
        error = resp.get("error", None)
        if error is not None:
            raise AssertionError(f"{msg}: JSON-RPC error {error}")
        result = resp.get("result")
        if not isinstance(result, dict):
            raise AssertionError(f"{msg}: response has no result object")
        if result.get("isError") is True:
            raise AssertionError(f"{msg}: MCP tool result is an error")
        payload = result.get("structuredContent")
        if payload is None:
            content = result.get("content")
            if not isinstance(content, list) or not content:
                raise AssertionError(f"{msg}: tool result has no content")
            text = content[0].get("text", "") if isinstance(content[0], dict) else ""
            if not isinstance(text, str) or not text.strip():
                raise AssertionError(f"{msg}: tool result text is empty")
            try:
                payload = json.loads(text)
            except json.JSONDecodeError as exc:
                raise AssertionError(f"{msg}: tool result is not JSON") from exc
        if not isinstance(payload, dict):
            raise AssertionError(f"{msg}: tool result JSON is not one object")
        if payload.get("success") is not True:
            raise AssertionError(f"{msg}: tool result is not success:true")
        if "error" in payload and payload.get("error") not in (None, ""):
            raise AssertionError(f"{msg}: successful payload still carries an error")
        return payload

    @staticmethod
    def _require_created_object(payload: dict, kind: str, name: str) -> None:
        """Require the real create_object success shape from ObjectOps.

        The production answer is success plus operation, objectType, name, and
        dryRun:false. alreadyExists or a dry run is not a create this run observed.
        """
        expected = {
            "operation": "create_object",
            "objectType": kind,
            "name": name,
            "dryRun": False,
        }
        mismatches = {
            key: payload.get(key) for key, value in expected.items()
            if payload.get(key) != value}
        if mismatches:
            raise AssertionError(
                "create_object did not return the observed success shape: "
                f"{mismatches}")
        if payload.get("alreadyExists") is True:
            raise AssertionError(
                "the deletion fixture already existed, so this run did not create it")

    @staticmethod
    def _project_listing_names(text: str) -> set[str]:
        """Read project names from one complete list_projects table.

        An empty body, an error line, a missing count, or a table whose rows do
        not match that count is not an observation of absence.
        """
        if not isinstance(text, str) or not text.strip():
            raise ValueError("project listing is empty")
        if "**Error:**" in text:
            raise ValueError("project listing reported an error")
        count_matches = re.findall(
            r"(?m)^\*\*Project count:\*\* (\d+) projects in the workspace$", text)
        if len(count_matches) != 1:
            raise ValueError("project listing has no single explicit project count")
        total = int(count_matches[0])
        if total == 0:
            if "*The workspace has no projects.*" not in text:
                raise ValueError("empty project listing does not say the workspace is empty")
            return set()
        rows = re.findall(r"(?m)^\| ([^|\n]+) \| [^|\n]* \| [^|\n]* \| [^|\n]* \| [^|\n]* \| [^|\n]* \|$", text)
        names = []
        for name in rows:
            if name.strip("- ") == "" or name.strip() == "Name":
                continue
            names.append(name.strip())
        if len(names) != total:
            raise ValueError("project listing count does not match its displayed rows")
        return set(names)

    def _require_scratch_created_by_this_run(self) -> None:
        """Stop this test unless this run positively created the scratch project.

        The suite continues after a failed create_project, so a later write test
        cannot inherit that result. This check is local: it reads the recorded
        result and confirms the same project through a fresh listing.
        """
        project = self.config.scratch_project
        created = next((
            result for result in self.results
            if result.name == "create_project_really_creates"), None)
        if created is None or not created.passed or created.skipped:
            raise AssertionError(
                f"scratch project '{project}' was not positively created by this run")
        response = created.response
        self._assert_success(response, "recorded create_project")
        payload = self._positive_json_object(response, "recorded create_project")
        if (payload.get("operation") != "create_project"
                or payload.get("projectName") != project
                or payload.get("created") is not True
                or payload.get("alreadyExists") is True):
            raise AssertionError(
                f"recorded create_project did not create '{project}' in this run")
        listing = self._get_result_text(self._call("list_projects", {}, timeout=120))
        if project not in self._project_listing_names(listing):
            raise AssertionError(
                f"scratch project '{project}' is not visible after its recorded creation")

    @staticmethod
    def _metadata_lookup_rows(text: str) -> tuple[int, list[tuple[str, str]]]:
        """Parse one independent metadata listing into its declared count and rows.

        The listing is markdown, nameFilter is a substring, and a capped answer says
        it is displaying fewer rows than it counted. None of those shapes may be
        treated as an exact observation: a malformed count, a truncated table, or a
        row that is not a real object row raises instead of returning a guess.
        """
        count_matches = re.findall(
            r"(?m)^\*\*Object count:\*\* (\d+) objects(?: \(displaying (\d+)\))?$",
            text)
        if len(count_matches) != 1:
            raise ValueError("metadata lookup has no single explicit object count")
        total_text, displayed_text = count_matches[0]
        total = int(total_text)
        if displayed_text:
            raise ValueError("metadata lookup is truncated and cannot prove exact membership")
        if "No matching metadata objects were found." in text:
            if total != 0:
                raise ValueError("empty metadata lookup disagrees with its object count")
            return total, []
        rows = re.findall(r"(?m)^\| ([^|\n]+) \| [^|\n]* \| [^|\n]* \| ([^|\n]+) \|", text)
        objects = []
        for name, kind in rows:
            if name.strip("- ") == "" or name.strip() == "Object Name":
                continue
            objects.append((name.strip(), kind.strip()))
        if len(objects) != total:
            raise ValueError("metadata lookup count does not match its displayed rows")
        return total, objects

    def _lookup_unique_fixture(self, name: str, kind: str,
                               metadata_type: str = "catalogs") -> bool:
        """Ask get_metadata_objects whether this exact object exists. Nothing else counts.

        ``metadata_type`` is the collection the object would be listed under, which
        differs from the kind column only in spelling.
        """
        resp = self._call(
            "get_metadata_objects",
            {"projectName": self.config.scratch_project, "metadataType": metadata_type,
             "nameFilter": name, "limit": 1000},
            timeout=180)
        self._assert_success(resp, f"metadata lookup for {kind}.{name}")
        if resp.get("result", {}).get("isError") is True:
            raise AssertionError(f"metadata lookup for {kind}.{name} is an MCP error")
        listing = self._get_result_text(resp)
        if not listing.strip():
            raise AssertionError(f"metadata lookup for {kind}.{name} is empty")
        if listing.lstrip().startswith("**Error:**") or listing.lstrip().startswith("Error:"):
            raise AssertionError(f"metadata lookup for {kind}.{name} reported an error")
        try:
            _total, rows = self._metadata_lookup_rows(listing)
        except ValueError as exc:
            raise AssertionError(
                f"metadata lookup for {kind}.{name} is not an exact observation: {exc}") from exc
        matches = [row for row in rows if row == (name, kind)]
        if len(matches) > 1:
            raise AssertionError(f"fixture '{kind}.{name}' is not unique in the metadata lookup")
        return len(matches) == 1

    def _assert_deletion_preview(self, operation: str, arguments: dict) -> None:
        """A dry deletion must answer preview and must not claim execution."""
        payload = self._positive_json_object(
            self._call("edit_metadata", arguments, timeout=180),
            f"{operation} dry deletion")
        assert payload.get("action") == "preview", \
            f"{operation} did not stay a preview: {payload}"
        assert payload.get("action") != "executed", \
            f"{operation} claimed execution during a dry deletion: {payload}"

    def test_dry_run_deletion_keeps_the_unique_fixture(self):
        """Explicit dry-run wins over confirmation, then only the unique fixture is deleted.

        The first observation is exact fixture absence in this run's scratch project.
        Only a positively observed create may be followed by a deletion. The default
        call and both facade operation names are checked with confirm plus dryRun.
        Each non-mutating call is followed by its own metadata lookup. The final
        confirm omits dryRun and names only Catalog.Issue68DryRun.
        """
        name = self.ISSUE68_FIXTURE
        kind = self.ISSUE68_KIND
        object_fqn = f"{kind}.{name}"
        project = self.config.scratch_project
        self._require_scratch_created_by_this_run()
        if self._lookup_unique_fixture(name, kind):
            raise AssertionError(
                f"fixture '{object_fqn}' already exists; refusing every deletion")

        created = self._positive_json_object(
            self._call("edit_metadata",
                       {"projectName": project, "operation": "create_object",
                        "objectType": kind, "name": name}, timeout=180),
            "create unique deletion fixture")
        self._require_created_object(created, kind, name)
        if not self._lookup_unique_fixture(name, kind):
            raise AssertionError(
                "the created fixture is not visible to an independent metadata lookup")

        self._assert_deletion_preview("default remove_object", {
            "projectName": project, "operation": "remove_object", "objectFqn": object_fqn})
        assert self._lookup_unique_fixture(name, kind), \
            "the default preview deleted the fixture"

        for operation in ("remove_object", "delete_metadata_object"):
            self._assert_deletion_preview(f"confirm+dryRun {operation}", {
                "projectName": project, "operation": operation, "objectFqn": object_fqn,
                "confirm": True, "dryRun": True})
            assert self._lookup_unique_fixture(name, kind), \
                f"confirm+dryRun through {operation} deleted the fixture"

        deleted = self._positive_json_object(
            self._call("edit_metadata",
                       {"projectName": project, "operation": "delete_metadata_object",
                        "objectFqn": object_fqn, "confirm": True}, timeout=180),
            "confirm deletion of the unique fixture")
        assert deleted.get("action") == "executed", \
            f"confirmed deletion did not report execution: {deleted}"
        assert deleted.get("objectFqn") == object_fqn, \
            f"confirmed deletion did not name only {object_fqn}: {deleted}"
        if self._lookup_unique_fixture(name, kind):
            raise AssertionError(
                "confirmed deletion left the unique fixture visible to an independent lookup")

    # Carried over from the E2E regression in
    # https://github.com/Desko77/ai-edt/pull/70 by smartybit. The defect it was
    # written for is fixed and released; the scenario is kept because confirm and
    # dryRun have to be told apart for both facade operation names, and only a
    # separate lookup can say which one actually happened. The fixture is a
    # CommandGroup, the kind the original test used, and no other write-phase check
    # creates one - so neither the fixture nor its deletion can be confused with
    # theirs.
    CONFIRMED_DRY_RUN_FIXTURE = "PreviewCommandGroup"
    CONFIRMED_DRY_RUN_KIND = "CommandGroup"
    CONFIRMED_DRY_RUN_COLLECTION = "commandGroups"

    def _require_dry_run_fixture(self, present: bool, message: str) -> None:
        """Read the model once and require the exact fixture state the message claims."""
        if self._lookup_unique_fixture(
                self.CONFIRMED_DRY_RUN_FIXTURE, self.CONFIRMED_DRY_RUN_KIND,
                self.CONFIRMED_DRY_RUN_COLLECTION) != present:
            raise AssertionError(message)

    def test_confirmed_dry_run_preserves_the_unique_fixture(self):
        """Explicit dryRun wins over confirm, and only a confirmed call deletes.

        Both facade operation names are asked to preview with confirm+dryRun, and
        remove_object is also asked to preview without flags. After each answer a
        separate get_metadata_objects call decides whether the fixture is still
        there - its own reply is never read as evidence about the model. The last
        call omits dryRun, so it applies the deletion, and the lookup has to agree.

        No fixture cleanup of its own: if this fails midway the object stays inside
        the scratch project, and test_scratch_projects_removed deletes that project
        at the end of the phase.
        """
        name = self.CONFIRMED_DRY_RUN_FIXTURE
        kind = self.CONFIRMED_DRY_RUN_KIND
        object_fqn = f"{kind}.{name}"
        project = self.config.scratch_project
        self._require_scratch_created_by_this_run()
        if self._lookup_unique_fixture(name, kind, self.CONFIRMED_DRY_RUN_COLLECTION):
            raise AssertionError(
                f"fixture '{object_fqn}' already exists; refusing every deletion")

        created = self._positive_json_object(
            self._call("edit_metadata",
                       {"projectName": project, "operation": "create_object",
                        "objectType": kind, "name": name}, timeout=180),
            "create the confirmed dry-run fixture")
        self._require_created_object(created, kind, name)
        self._require_dry_run_fixture(
            True, "the created fixture is not visible to an independent metadata lookup")

        for operation, flags in (("remove_object", {}),
                                 ("remove_object", {"confirm": True, "dryRun": True}),
                                 ("delete_metadata_object", {"confirm": True, "dryRun": True})):
            self._assert_deletion_preview(
                f"{operation} named {object_fqn} with {flags or 'no flags'}",
                {"projectName": project, "operation": operation, "objectFqn": object_fqn,
                 **flags})
            # Its own call, after the preview answered: the reply cannot stand in for
            # the model, and a lookup issued before the call would prove nothing.
            self._require_dry_run_fixture(
                True, f"{operation} with {flags or 'no flags'} deleted the fixture")

        deleted = self._positive_json_object(
            self._call("edit_metadata",
                       {"projectName": project, "operation": "remove_object",
                        "objectFqn": object_fqn, "confirm": True}, timeout=180),
            "confirmed deletion of the dry-run fixture")
        assert deleted.get("action") == "executed", \
            f"confirmed deletion did not report execution: {deleted}"
        assert deleted.get("objectFqn") == object_fqn, \
            f"confirmed deletion did not name {object_fqn}: {deleted}"
        self._require_dry_run_fixture(
            False, "confirmed deletion left the fixture visible to an independent lookup")

    def test_table_defaults_are_infobase_safe(self):
        """A generated table must not carry values the infobase rejects.

        These passed EDT validation and broke both the infobase import and the
        .epf build, so validation being clean proves nothing here - the values
        themselves are what has to be checked.
        """
        owner = f"Catalog.{self.config.scratch_project}Item"
        # Each step is checked on its own. Asserting only the end state makes a
        # failure anywhere upstream read as "add_table lied", which sends the next
        # person to the wrong place.
        made = self._get_result_text(
            self._call("edit_metadata", {"projectName": self.config.scratch_project,
                                         "operation": "create_object", "objectType": "Catalog",
                                         "name": f"{self.config.scratch_project}Item"}, timeout=180))
        assert '"success": false' not in made, f"create_object failed: {made[:300]}"
        formed = self._get_result_text(
            self._call("edit_metadata", {"projectName": self.config.scratch_project,
                                         "operation": "create_form", "ownerFqn": owner,
                                         "formName": "ФормаЭлемента"}, timeout=240))
        assert '"success": false' not in formed, f"create_form failed: {formed[:300]}"
        form_fqn = f"{owner}.Form.ФормаЭлемента.Form"
        added = self._get_result_text(
            self._call("edit_metadata", {"projectName": self.config.scratch_project,
                                         "operation": "add_table", "formFqn": form_fqn,
                                         "name": "E2ETable"}, timeout=180))
        assert '"success": false' not in added, f"add_table failed: {added[:300]}"
        # get_form_structure addresses a form by path, not by the BM FQN add_table takes.
        form_path = f"{owner}.Forms.ФормаЭлемента"
        # The shape lives in structuredContent; the text content is just "Done".
        structure = json.dumps(self._get_structured_content(
            self._call("get_form_structure", {"projectName": self.config.scratch_project,
                                              "formPath": form_path}, timeout=180)),
            ensure_ascii=False)
        assert structure, "get_form_structure returned nothing"
        assert "E2ETable" in structure, "add_table reported success but the table is not on the form"
        for rejected in ("rowSelectionMode>Auto", "autoMaxCardHeight",
                         "showCommandBarNeedDereferenced"):
            assert rejected not in structure, \
                f"the table carries {rejected}, which the infobase refuses on import"

    def test_external_object_project_really_creates(self):
        """The container for the binary tests, and a postcondition in its own right.

        Creation used to take the project handle when the manager refused, and a
        handle exists whether or not anything was created - so it answered success
        with no project behind it.
        """
        ext = self.config.scratch_external_project
        self._call("delete_project", {"projectName": ext, "confirm": True}, timeout=180)
        # A project left behind by an interrupted run would make create answer
        # alreadyExists, and the listing below would then confirm a project this run
        # never made - the check would pass without creating anything.
        listed_before = self._get_result_text(self._call("list_projects", {}, timeout=120))
        assert ext not in listed_before, (
            f"'{ext}' is still in the workspace after delete_project, so a create cannot be "
            "distinguished from what was already there - remove it and re-run")
        resp = self._call("external_object_workshop",
                          {"operation": "create", "kind": "ExternalDataProcessor", "name": ext,
                           "parentProjectName": self.config.scratch_project}, timeout=600)
        payload = self._assert_did(resp, "external_object_workshop create")
        assert '"alreadyExists":true' not in self._squeeze(payload), (
            f"create found the project already there, so nothing was created: {payload[:400]}")
        listed = self._get_result_text(self._call("list_projects", {}, timeout=120))
        assert ext in listed, \
            "the workshop reported a created project that is not in the workspace"

    # A build needs a platform runtime and, for a project with a base configuration,
    # an infobase behind it. Where the workspace has neither, the operation is
    # unavailable rather than broken, and the check says so instead of turning the
    # environment into a red test. Matched on the server's own tags, not on the
    # message: the message comes from the platform in whatever language the IDE
    # runs in, and matching translated prose is how a check quietly stops firing.
    # Any other failure stays a failure - that is what this check is here for.
    BUILD_UNAVAILABLE = ("runtimeNotFound", "noInfobase")

    def test_export_object_reports_the_file_it_wrote(self):
        """Success must mean a non-empty binary, and failure must leave nothing.

        The dump call returns nothing, so the tool used to report success straight
        after it. The runner sits on the same machine as the server, so the file on
        disk is what gets asserted - not the reply. Both directions are checked
        because in a workspace without a platform only the failing one is reachable,
        and "reported failure, wrote nothing" is the half that regressed.
        """
        out = os.path.join(self._scratch_dir(), "aiedt-e2e-export.epf")
        if os.path.exists(out):
            os.remove(out)
        # objectName is omitted on purpose: a fresh workshop project holds exactly
        # one root object, and the tool resolves it. Passing a parameter name the
        # operation does not take is what made the earlier version test nothing.
        resp = self._call_until_done("config_io",
                                     {"operation": "export_object",
                                      "projectName": self.config.scratch_external_project,
                                      "outputPath": out}, timeout=600)
        payload = self._payload(resp)
        unavailable = [tag for tag in self.BUILD_UNAVAILABLE if f'"{tag}"' in payload]
        if unavailable:
            # The refusal itself is still asserted: a build that could not run must
            # not leave a partial file where the next step would pick it up.
            assert not os.path.exists(out), \
                "export_object reported a failed build and still left a file behind"
            raise SkipTest(f"this workspace cannot build a binary ({unavailable[0]}), so only the "
                           "failure path was covered")
        self._assert_did(resp, "export_object")
        assert os.path.isfile(out), "export_object reported success but wrote no file"
        assert os.path.getsize(out) > 0, "export_object reported success but the file is empty"
        os.remove(out)

    def test_export_object_refuses_a_missing_object(self):
        """Building a binary from an object that does not exist must fail as such.

        The reason matters: this workspace refuses a build for environmental
        reasons too, and a check that accepts any refusal would pass without ever
        exercising object resolution.
        """
        out = os.path.join(self._scratch_dir(), "aiedt-e2e-nothing.epf")
        if os.path.exists(out):
            os.remove(out)
        resp = self._call_until_done("config_io",
                                     {"operation": "export_object",
                                      "projectName": self.config.scratch_external_project,
                                      "objectName": "NoSuchObjectE2E", "outputPath": out},
                                     timeout=600)
        payload = self._assert_refused(
            resp, "export_object reported success for an object that does not exist")
        assert "objectResolutionFailed" in payload, (
            "export_object refused, but not because the object is missing - so object resolution "
            f"was never reached: {payload[:400]}")
        assert not os.path.exists(out), "export_object refused and still left a file behind"

    def test_import_external_object_refuses_a_non_binary(self):
        """An import that imports nothing has to say so.

        The input is a real file with the right extension and the wrong content, so
        the call gets past every argument check and into the import itself.
        """
        bogus = os.path.join(self._scratch_dir(), "aiedt-e2e-not-a-binary.epf")
        with open(bogus, "w", encoding="utf-8") as handle:
            handle.write("this is text, not a 1C external data processor\n")
        resp = self._call_until_done("external_object_workshop",
                                     {"operation": "import_external_object",
                                      "targetProjectName": self.config.scratch_external_project,
                                      "inputPath": bogus}, timeout=600)
        payload = self._assert_refused(
            resp, "import_external_object reported success without importing anything")
        for wrong_gate in ("notExternalProject", "inputMissing"):
            assert wrong_gate not in payload, (
                f"the import stopped at {wrong_gate}, so this run did not reach the import "
                f"itself: {payload[:400]}")
        # Two refusals are both correct and both mean the import ran: the restorer
        # threw, or it returned normally and added nothing - which is the case the
        # before/after snapshot was added to catch, and it carries a tag instead of
        # that message.
        reached_the_import = ("import external object failed" in payload
                              or "outputMissing" in payload)
        assert reached_the_import, f"the refusal did not come from the import: {payload[:400]}"
        os.remove(bogus)

    def test_unpack_refuses_a_missing_source(self):
        """No source binary means a refusal, not an empty conversion reported as done."""
        resp = self._call_until_done("unpack_external_binary",
                                     {"projectName": self.config.project,
                                      "sourcePath": os.path.join(self._scratch_dir(),
                                                                 "aiedt-e2e-missing.epf"),
                                      "targetPath": self._scratch_dir()}, timeout=600)
        payload = self._assert_refused(resp, "unpack reported success against a missing source")
        assert "inputMissing" in payload, (
            f"unpack refused for some other reason than the missing source: {payload[:400]}")

    def test_marker_corrections_resolves_a_reported_check(self):
        """A check id printed by the error report has to resolve to its findings.

        A marker carries a short local uid while the report prints the symbolic id.
        Comparing the two directly matched nothing, which is invisible from the
        outside: the tool answers "no finding" either way. So the id is taken from
        the report itself, and "no finding" for it is then a failure.
        """
        # scope=project, because the default scope covers only what this session has
        # touched - which for a fresh session is nothing, and an empty report would
        # skip this check every single run.
        report = self._get_result_text(
            self._call("diagnostics", {"operation": "get_project_errors",
                                       "projectName": self.config.project,
                                       "compact": True, "scope": "project"}, timeout=300))
        printed = re.findall(r"^\|\s*`([^`]+)`\s*\|", report, re.MULTILINE)
        # Xtext parser diagnostics are not EDT checks and carry no corrections, so
        # they are not what this reconciliation is about.
        check_ids = [c for c in printed if re.fullmatch(r"[a-z0-9]+(?:-[a-z0-9]+)+", c)]
        if not check_ids:
            raise SkipTest(f"'{self.config.project}' reports no EDT check findings (only "
                           f"{len(printed)} non-check diagnostics), so there is no id to resolve - "
                           "point --project at a project that has some")
        check_id = check_ids[0]
        resp = self._call("marker_corrections",
                          {"projectName": self.config.project, "operation": "list",
                           "checkId": check_id}, timeout=180)
        payload = self._payload(resp)
        assert payload and "Unknown tool" not in payload, (
            "marker_corrections is not on this server - the write phase has to run against a "
            "build made from the same commit, not an older installed plugin")
        assert "Unknown operation" not in payload, "the list operation was not recognised"
        assert "No finding of check" not in payload, (
            f"the error report lists '{check_id}' but marker_corrections finds no marker for it - "
            f"the short uid and the symbolic id are not being reconciled: {payload[:400]}")

    def test_scratch_projects_removed(self):
        """Leave the workspace as it was found."""
        for name in (self.config.scratch_external_project, self.config.scratch_project):
            self._assert_success(
                self._call("delete_project", {"projectName": name, "confirm": True}, timeout=180),
                f"delete_project {name}")



class McpConstants:
    ERROR_PARSE = -32700
    ERROR_INVALID_REQUEST = -32600
    ERROR_METHOD_NOT_FOUND = -32601
    ERROR_INVALID_PARAMS = -32602
    ERROR_INTERNAL = -32603


# Fix typo compatibility
AssertionError = AssertionError if 'AssertionError' in dir() else AssertionError


# ──────────────────────────────────────────────────────────────────────────────
# Main
# ──────────────────────────────────────────────────────────────────────────────

def wait_for_server(url: str, timeout_sec: int = 300) -> bool:
    """Wait for the MCP server to become available."""
    print(f"Waiting for MCP server at {url} ...")
    start = time.time()
    while time.time() - start < timeout_sec:
        try:
            req = urllib.request.Request(url)
            with urllib.request.urlopen(req, timeout=5) as resp:
                if resp.status == 200:
                    print(f"  Server available after {time.time()-start:.0f}s")
                    return True
        except Exception:
            pass
        time.sleep(2)
    print(f"  Timeout after {timeout_sec}s")
    return False


def main():
    parser = argparse.ArgumentParser(description="AI-EDT E2E Tests")
    parser.add_argument("--host", default=os.environ.get("MCP_HOST", "localhost"),
                        help="MCP server host")
    parser.add_argument("--port", type=int,
                        default=int(os.environ.get("MCP_PORT", "12250")),
                        help="MCP server port")
    parser.add_argument("--project", default=os.environ.get("MCP_PROJECT", "AiEdtProbe"),
                        help="EDT project name for testing")
    parser.add_argument("--wait", type=int, default=0,
                        help="Seconds to wait for server to become available (0=no wait)")
    parser.add_argument("--junit-xml", default=None,
                        help="Write JUnit XML report to file")
    parser.add_argument("--write", action="store_true",
                        default=os.environ.get("E2E_WRITE", "") not in ("", "0", "false"),
                        help="Also run the infobase and write-path phase. It creates and deletes "
                             "a scratch project and edits a form, so it is off by default.")
    parser.add_argument("--scratch-project", default=os.environ.get("E2E_SCRATCH_PROJECT",
                                                                    "AiEdtE2EScratch"),
                        help="Name of the throwaway project the write phase creates")
    args = parser.parse_args()

    config = Config(host=args.host, port=args.port, project=args.project,
                    write_phase=args.write, scratch_project=args.scratch_project)

    if args.wait > 0:
        if not wait_for_server(config.health_url, args.wait):
            print("FATAL: Server did not become available in time")
            sys.exit(2)

    runner = TestRunner(config)
    success = runner.run_all()

    # Optional JUnit XML output for CI
    if args.junit_xml:
        write_junit_xml(runner.results, args.junit_xml)

    sys.exit(0 if success else 1)


def write_junit_xml(results: list[TestResult], path: str):
    """Write JUnit-compatible XML report."""
    from xml.etree.ElementTree import Element, SubElement, ElementTree

    suite = Element("testsuite", {
        "name": "EDT-MCP-E2E",
        "tests": str(len(results)),
        "failures": str(sum(1 for r in results if not r.passed)),
        "skipped": str(sum(1 for r in results if r.skipped)),
        "time": f"{sum(r.duration_ms for r in results)/1000:.3f}"
    })

    for r in results:
        tc = SubElement(suite, "testcase", {
            "name": r.name,
            "classname": "e2e",
            "time": f"{r.duration_ms/1000:.3f}"
        })
        if r.skipped:
            SubElement(tc, "skipped", {"message": r.message})
        elif not r.passed:
            fail = SubElement(tc, "failure", {"message": r.message})
            fail.text = r.message

    tree = ElementTree(suite)
    tree.write(path, encoding="unicode", xml_declaration=True)
    print(f"JUnit XML report written to {path}")


if __name__ == "__main__":
    main()
