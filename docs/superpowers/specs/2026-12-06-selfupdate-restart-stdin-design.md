# Self-update restart request through curl stdin

Date: 2026-12-06

Status: approved narrow scope from task-20 revision 22. Baseline: `6f5d5c2b4b1c43ee4399ab3c98e94c98ddacb5d3`.

## Purpose and scope

Remove only the temporary `restart_edt_*.json` request artifact created by the single-session graceful-close path in `scripts/edt-selfupdate.ps1`. Send the unchanged shutdown JSON to curl standard input with `--data-binary @-`.

The change is limited to that request body transport and its synthetic regression tests. It does not change release-download storage, other temporary files, p2 state, installer behavior, or cleanup policy. Existing artifacts are not deleted.

## Preserved request contract

The request remains exactly:

```json
{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"restart_edt","arguments":{"action":"shutdown","delayMs":500}}}
```

The curl invocation preserves:

- `-sS`.
- `-m 15`.
- `-X POST`.
- the `http://localhost:$McpPort/mcp` target.
- `Content-Type: application/json`.
- `Accept: application/json, text/event-stream`.
- `--data-binary`, with `@-` replacing the temporary-file path.
- `2>&1` response capture.

The JSON is a single-quoted, ASCII-only PowerShell literal. PowerShell pipes that literal to curl, so no command-string evaluation, `Invoke-Expression`, or new encoding conversion is introduced. The pipeline supplies the request on standard input. Curl still owns the HTTP request.

## Preserved close semantics

The existing response predicate, diagnostics, wait timeout, and window-close fallback remain unchanged. A response containing `shutdown`, `"success"`, or `EDT will` still leads to the same `$proc.WaitForExit($CloseTimeoutSec * 1000)` call. An unavailable server or transport failure remains unconfirmed and falls through to the existing `CloseMainWindow` path. No exit code, retry, timeout, or force-termination behavior changes.

The `curl.exe` discovery and the fallback used when curl is absent remain unchanged. No request body file is allocated, written, read, or deleted.

## Implementation boundary

Edit only the graceful-close curl block in `scripts/edt-selfupdate.ps1` and the existing synthetic suite `scripts/tests/test_edt_selfupdate.ps1`, plus this record. Do not add a production helper or refactor adjacent installer code.

The test suite continues to parse the installer and lift selected AST fragments instead of executing its top level. It invokes the real curl-call statement with an inert PowerShell function named as the curl command. The fake records its argument array and pipeline input, then returns a chosen response. A separate fake process object records `WaitForExit` without accessing a real process.

RED must demonstrate the old file-based argument and absent stdin. GREEN must prove, on Windows PowerShell 5.1 and PowerShell 7:

1. one fake curl call with the exact original options, headers, target, timeout, and final `--data-binary @-` pair.
2. one pipeline item byte-for-byte equal as text to the original JSON literal.
3. no `$bodyFile`, `restart_edt_` request name, request `Set-Content`, or request-file deletion in the curl block.
4. unchanged accepted-response waiting behavior.
5. unchanged transport-failure behavior: no accepted shutdown and no process wait in the response predicate.

Run the full synthetic self-update suite with `-NoLogo -NoProfile -NonInteractive -File`, without an execution-policy bypass. Do not run the installer, real curl, network, EDT, 1C, shutdown, `Stop-Process`, p2, a build, a merge, or publication. The synthetic checks do not constitute live installer or shutdown acceptance.

## Verification record

RED ran at commit `6e523a2196d3b3483299f63b9ad83a9442a7b5d8`, whose parent is the approved baseline and whose installer therefore still used the temporary request file. Commands:

```powershell
& "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -NonInteractive -File scripts/tests/test_edt_selfupdate.ps1
pwsh.exe -NoLogo -NoProfile -NonInteractive -File scripts/tests/test_edt_selfupdate.ps1
```

Both runs exited 1. Each reported the same expected three failures out of 73 checks. The temporary artifact operations remained, curl did not receive `@-`, and stdin did not carry the JSON. The hosts were Windows PowerShell `5.1.26100.10068` and PowerShell `7.6.10`.

GREEN ran after replacing the file transport with the inline JSON pipeline. Both hosts exited 0 and reported `73 checks held`. The accepted-response case called fake `WaitForExit(120000)` for the test timeout of 120 seconds. The fake `curl: (7)` transport failure stayed unconfirmed and made no wait call.

An intermediate implementation stored the literal in `$shutdownJson`, while the test lifted only the curl-call statement. Its stdin check failed on both hosts because that variable was not assigned in the isolated test. The final implementation removes that unnecessary variable and pipes the literal directly. The recorded GREEN applies to that final shape.

## Residual limitations

The fake curl records PowerShell argument and pipeline objects, not a native process's raw stdin bytes or HTTP wire request. No real curl, server, installer, EDT process, shutdown, or transport was exercised. JSON text and invocation arguments are verified synthetically. Live wire equivalence and actual graceful close remain unaccepted.

No build, p2 operation, existing-artifact cleanup, merge, or external publication was performed. The RED/GREEN evidence covers only this synthetic suite on the two named local hosts.
