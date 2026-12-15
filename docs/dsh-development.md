# Development in DeepSeek Harness

This runbook covers AI-EDT development in DSH. It does not change the plugin, authorize a release,
or migrate an EDT workspace or information base.

## Start a session

1. Read [AGENTS.md](<../AGENTS.md>) and the gitignored local entry point when available.
2. Check the working directory, Git branch, HEAD, index and uncommitted changes.
3. Read the current local handoff. Follow its source links rather than an older session summary.
4. Search Hindsight for the task, then verify relevant claims against code and primary evidence.
5. Read the native Team board before creating or claiming work.

A repository can have a release checkout, an integration worktree and an uncommitted candidate at
once. Do not infer the current candidate from the root branch or move it during onboarding.

## Instructions and memory

| Source | Purpose |
|---|---|
| [AGENTS.md](<../AGENTS.md>) | Agent-neutral project rules and startup procedure |
| [CLAUDE.md](<../CLAUDE.md>) | Existing shared development guide |
| Gitignored local entry point | Machine coordinates, current handoff and legacy source locations |
| Hindsight | Verified project knowledge and rationale, not a task queue |
| Native Team board | Current tasks, owners, dependencies and acceptance criteria |
| Local migration evidence | Historical cards, findings and source indexes, not a second execution queue |

The installed DSH instruction loader reads both local instruction filenames; this was also
observed in the session reminders. The explicit startup reads keep the runbook usable with other
clients. Do not duplicate the complete tool catalog or rewrite old evidence to match a new status.

Hindsight can have raw knowledge without generated pages. Diagnose the resolved bank before
creating another bank or changing routing. Save only verified, durable project facts. Do not send
session transcripts, raw worker reports, credentials or customer artifacts to memory. Check the
actual retention configuration instead of assuming conversations are saved automatically.

## Work and review

- Use native Team tasks for all new execution. Keep legacy task IDs and evidence references in the
  task description. An old "waiting" card can coexist with a newer accepted local artifact.
- Separate implementation, local acceptance, integration, live acceptance and publication.
- Assign one writer per file. Worktrees isolate Git files, not EDT, p2 profiles or databases.
- Check admitted resources before delegation. Record the actual worker route and author families.
- Select a reviewer outside all author families. Review the exact final diff and relevant checks.
- Use one bounded verification cycle with at most three fixes. Report unresolved findings rather
  than adding unbounded review rounds. Preserve previously rejected or interrupted results.
- A read-only prompt is not a security boundary. If a task requires tool-free review, use a verified
  tool-free transport with explicit inputs; ordinary native delegation does not establish that property.
- Do not reuse an old denied route, copy its restricted inputs elsewhere or remove guards to make
  a worker run. A different harness does not retroactively authorize the operation.

## Build and checks

The Java build procedure remains in [AGENTS.md](<../AGENTS.md>) and [CLAUDE.md](<../CLAUDE.md>).
Use JDK 17 and Maven 3.9.9 for the current Tycho setup. Run Maven from the checkout root with
`-f mcp/pom.xml`; never keep a shell inside an output directory during `clean`. Quote each Maven
`-D` argument in PowerShell. Do not use `-DskipTests` for acceptance.

Before editing the target for a local donor, preserve its exact pre-build bytes and verify no
concurrent build owns it. Restore only that temporary change, not an entire source tree. Do not
blindly discard pre-existing target edits. A donor from a different EDT generation can introduce
incompatible bundles; use the machine runbook.

Run the applicable census checks from the current
[Build workflow](<../.github/workflows/build.yml>) as well as Maven. Protocol, API and E2E workflows
have separate prerequisites. Do not start a stand merely to turn a gate green.

`BUILD SUCCESS`, a successful reactor and fresh reports from each expected test module are required.
After a reactor failure, later skipped modules can retain old Surefire XML. Their aggregate is not
the test count of that run. A previous green receipt is historical evidence, not a new test run.

## Live EDT and MCP

With the installed Workbench integration, project MCP files are discovered but not enabled
automatically. In the existing authenticated GUI, choose the project, select the intended servers
from its MCP file and save. The saved project selection controls mounting on the next agent step.
Opening the project panel can update the private discovery registry; it is not a read-only probe.
For an explicit local configuration request, the installed Workbench store API is also available:
use `importJsonSource`, `getProject`, `saveProject` with the expected revision, and `resolveProject`.
Preserve unrelated selections and settings. This uses the same validation and atomic persistence as
the GUI; do not hand-edit the private JSON or invent authentication cookies. HTTP API access still
requires its documented authentication. Do not add global profile connections for a project-only
setup. No `dsh.json` is required by this installed route.

Do not copy credentials or unrelated global servers into this repository. Keep machine endpoints
ignored. The global skill directory already exposes the EDT skill in DSH; a second copied skill or
filesystem junction is unnecessary for onboarding.

Distinguish these checks:

1. An HTTP health response proves only that endpoint responded at that time.
2. MCP initialization and discovery prove the protocol connection and advertised catalog.
3. A native DSH MCP call proves DSH actually exposed and invoked the configured tool.
4. Behavioral acceptance requires the approved task-specific scenarios.

A stopped or unreachable endpoint is not proof that a capability is absent. Do not replace EDT MCP
with direct writes to BSL, metadata or forms. Read-only diagnosis does not grant permission to
restart EDT or change a database.

Before a build or stand operation, read the shared resource ledger and identify the actual AIDT
coordinator. Native Team membership does not list every external Claude session. No reply, an old
ACK or an expired start window is not new permission. Respect protected user stands and the narrow
scope of any permanent development-stand authorization.

## Delivery

Keep the existing branch policy, paired README updates, release documentation, skill/rule parity,
CI gates and explicit publication boundary. Update the DSH-visible local skill as well as legacy
copies when its real location differs. Never overwrite intentionally different skill/server names.

Migration notes and local readiness are not a product release. Do not commit private evidence,
customer names, local paths, crash dumps or MCP credentials. Review staged paths explicitly; do not
use broad add/force-add to publish the migration directory.
