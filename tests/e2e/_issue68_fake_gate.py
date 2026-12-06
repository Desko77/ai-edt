"""Isolated fake-RPC gate for the issue 68 deletion regression.

This does not open a socket, EDT, or an infobase. It drives the test method
through a scripted tool responder and proves that a malformed observation or a
preexisting fixture stops before any deletion.
"""

import importlib.util
import json
from pathlib import Path


ROOT = Path(__file__).with_name("run_e2e_tests.py")
SPEC = importlib.util.spec_from_file_location("issue68_e2e", ROOT)
E2E = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(E2E)

PROJECT = "AiEdtE2EScratch"
FIXTURE = "Issue68DryRun"
KIND = "Catalog"
FQN = f"{KIND}.{FIXTURE}"
FORBIDDEN = E2E.TestRunner.ISSUE68_MUTATING_OPERATIONS


def tool_result(text, is_error=False):
    result = {"content": [{"type": "text", "text": text}]}
    if is_error:
        result["isError"] = True
    return {"jsonrpc": "2.0", "id": 1, "result": result}


def listing(rows):
    lines = [
        f"## Configuration Metadata Overview: {PROJECT}",
        "",
        "**Applied filter:** catalogs",
        f"**Object count:** {len(rows)} objects",
        "",
    ]
    if not rows:
        lines.append("No matching metadata objects were found.")
    else:
        lines.extend([
            "| Object Name | Synonym | Comment | Kind | ObjectModule | ManagerModule |",
            "|------|---------|---------|------|--------------|---------------|",
        ])
        for name, kind in rows:
            lines.append(f"| {name} |  |  | {kind} | - | - |")
    return "\n".join(lines) + "\n"


def projects(names):
    lines = [
        "## Projects in This Workspace",
        "",
        f"**Project count:** {len(names)} projects in the workspace",
        "",
    ]
    if not names:
        lines.append("*The workspace has no projects.*")
    else:
        lines.extend([
            "| Name | State | Path | Open | Is EDT Project | Natures |",
            "|------|-------|------|------|-------------|--------|",
        ])
        for name in names:
            lines.append(f"| {name} | open | hidden | Yes | Yes | v8 |")
    return "\n".join(lines) + "\n"


def created_project():
    return tool_result(json.dumps({
        "success": True,
        "operation": "create_project",
        "projectName": PROJECT,
        "created": True,
        "version": "8.3.21",
    }))


def created_object():
    return tool_result(json.dumps({
        "success": True,
        "operation": "create_object",
        "objectType": KIND,
        "name": FIXTURE,
        "propertiesApplied": [],
        "dryRun": False,
        "message": f"{KIND}.{FIXTURE} created.",
    }))


class FakeRunner(E2E.TestRunner):
    def __init__(self, answers, record_scratch=False):
        super().__init__(E2E.Config(write_phase=True, scratch_project=PROJECT))
        self.answers = list(answers)
        self.calls = []
        self.results = []
        if not record_scratch:
            self.results.append(E2E.TestResult(
                name="create_project_really_creates", passed=True,
                response=created_project()))
        if record_scratch:
            self._test(
                "create_project_really_creates",
                self.test_create_project_really_creates)

    def _call(self, tool_name, args=None, timeout=120):
        self.calls.append((tool_name, dict(args or {})))
        if not self.answers:
            raise AssertionError(f"unexpected call {tool_name} {args}")
        return self.answers.pop(0)


def assert_stopped(label, answers, needle):
    runner = FakeRunner(answers)
    try:
        runner.test_dry_run_deletion_keeps_the_unique_fixture()
    except AssertionError as exc:
        text = str(exc)
        assert needle in text, f"{label}: expected {needle!r}, got {text!r}"
    else:
        raise AssertionError(f"{label}: malformed observation passed")
    reached = [
        args.get("operation") for tool, args in runner.calls
        if tool == "edit_metadata" and args.get("operation") in FORBIDDEN]
    assert not reached, f"{label}: deletion was reached: {runner.calls}"
    assert not runner.answers, f"{label}: scripted answers were not consumed"
    print(f"PASS stop {label}")


def assert_real_scratch_gate():
    runner = FakeRunner([
        tool_result(""),
        tool_result(projects([])),
        created_project(),
        tool_result(projects([PROJECT])),
        tool_result(projects([PROJECT])),
        tool_result(listing([])),
        created_object(),
        tool_result(listing([(FIXTURE, KIND)])),
        tool_result(json.dumps({
            "success": True, "action": "preview", "objectFqn": FQN})),
        tool_result(listing([(FIXTURE, KIND)])),
        tool_result(json.dumps({
            "success": True, "action": "preview", "objectFqn": FQN})),
        tool_result(listing([(FIXTURE, KIND)])),
        tool_result(json.dumps({
            "success": True, "action": "preview", "objectFqn": FQN})),
        tool_result(listing([(FIXTURE, KIND)])),
        tool_result(json.dumps({
            "success": True, "action": "executed", "objectFqn": FQN})),
        tool_result(listing([])),
    ], record_scratch=True)
    created = next(result for result in runner.results
                   if result.name == "create_project_really_creates")
    assert created.passed and created.response["result"]["content"][0]["text"]
    runner.test_dry_run_deletion_keeps_the_unique_fixture()
    deletions = [
        args for tool, args in runner.calls
        if tool == "edit_metadata" and args.get("operation") in FORBIDDEN]
    assert len(deletions) == 4, runner.calls
    assert not runner.answers
    print("PASS real scratch gate")


def assert_happy():
    runner = FakeRunner([
        tool_result(projects([PROJECT])),
        tool_result(listing([])),
        created_object(),
        tool_result(listing([(FIXTURE, KIND)])),
        tool_result(json.dumps({
            "success": True, "action": "preview", "objectFqn": FQN})),
        tool_result(listing([(FIXTURE, KIND)])),
        tool_result(json.dumps({
            "success": True, "action": "preview", "objectFqn": FQN})),
        tool_result(listing([(FIXTURE, KIND)])),
        tool_result(json.dumps({
            "success": True, "action": "preview", "objectFqn": FQN})),
        tool_result(listing([(FIXTURE, KIND)])),
        tool_result(json.dumps({
            "success": True, "action": "executed", "objectFqn": FQN})),
        tool_result(listing([])),
    ])
    runner.test_dry_run_deletion_keeps_the_unique_fixture()
    deletions = [
        args for tool, args in runner.calls
        if tool == "edit_metadata" and args.get("operation") in FORBIDDEN]
    assert [args["operation"] for args in deletions] == [
        "remove_object", "remove_object", "delete_metadata_object",
        "delete_metadata_object"], deletions
    assert all(args["objectFqn"] == FQN for args in deletions)
    assert "dryRun" not in deletions[0], deletions[0]
    assert all(args.get("confirm") is True and args.get("dryRun") is True
               for args in deletions[1:-1])
    assert deletions[-1].get("confirm") is True
    assert "dryRun" not in deletions[-1]
    assert not runner.answers
    print("PASS happy path")
    assert_real_scratch_gate()


def main():
    project_listing = tool_result(projects([PROJECT]))
    absent = tool_result(listing([]))
    present = tool_result(listing([(FIXTURE, KIND)]))
    assert_stopped("preexisting fixture", [project_listing, present], "already exists")
    assert_stopped("rpc error", [
        project_listing, {"error": {"code": -1, "message": "transport"}},
    ], "got error")
    assert_stopped("mcp isError", [
        project_listing, tool_result("**Error:** unreadable", is_error=True),
    ], "MCP")
    assert_stopped("empty lookup", [project_listing, tool_result("")], "empty")
    assert_stopped("missing result", [project_listing, {"jsonrpc": "2.0", "id": 1}], "Missing 'result'")
    assert_stopped("error listing", [
        project_listing, tool_result("**Error:** workspace unavailable"),
    ], "reported an error")
    assert_stopped("truncated listing", [
        project_listing,
        tool_result("**Object count:** 2 objects (displaying 1)\n"),
    ], "truncated")
    assert_stopped("create failure", [
        project_listing, absent,
        tool_result(json.dumps({"success": False, "error": "create failed"})),
    ], "not success:true")
    assert_stopped("create already exists", [
        project_listing, absent,
        tool_result(json.dumps({
            "success": True, "operation": "create_object", "objectType": KIND,
            "name": FIXTURE, "dryRun": False, "alreadyExists": True,
        })),
    ], "already existed")
    assert_stopped("create dry run", [
        project_listing, absent,
        tool_result(json.dumps({
            "success": True, "operation": "create_object", "objectType": KIND,
            "name": FIXTURE, "dryRun": True,
        })),
    ], "success shape")
    assert_happy()


if __name__ == "__main__":
    main()
