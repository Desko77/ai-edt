# Ephemeral login adapter (author-sourced, 1C side)

The 1C half of the controlled ephemeral login adapter for Vanessa-free TestManager runs.
Authored for this repository; no part of it is taken from any third-party data processor.
License: AGPL-3.0-or-later, same as the repository.

## What it is

A standalone external data processor that acts as the whole TestManager role of one ephemeral
login run. It is NOT the configured Vanessa Automation processor, it loads none of Vanessa's
settings, and it writes nothing to profile or settings storage. The tested client profile
stays entirely in memory: one `ТестируемоеПриложение` object created from the launch contract
and dropped when the run ends.

Provenance of the approach: the platform documents a standalone external processor form using
the testing API under `/TESTMANAGER` independently of any test runner (ITS
`its-metod8dev-5011-hdoc`, "Тестирование" chapter). That example is a reference for
architectural possibility only - no code is copied from it, and it proves neither login
readiness nor that the `/Execute` launch mode of a foreign processor is safe. This adapter
keeps its own contract instead.

## Layout

`edt/` is a complete EDT external-object DT project (import it into a workspace as-is):

- `edt/.project`, `edt/.settings/`, `edt/DT-INF/PROJECT.PMF` - project descriptor, UTF-8
  encoding, V8ExternalObjectsNature, runtime 8.3.27, standalone (no base project).
- `edt/src/ExternalDataProcessors/EphemeralLogin/EphemeralLogin.mdo` - the root object with
  its default form `ManagerForm` bound (`ExternalDataProcessor.EphemeralLogin.Form.ManagerForm`).
- `edt/src/ExternalDataProcessors/EphemeralLogin/Forms/ManagerForm/Form.form` - the managed
  form: OnOpen/BeforeClose handlers, one confirm command bound to one explicit button (there
  is no auto command bar, so the command has exactly one control), one state decoration. The
  visible texts carry English and Russian; the button's binding is a structural fact of the
  form, its rendering on a live client is checked on the stand, not claimed here.
- `edt/src/ExternalDataProcessors/EphemeralLogin/Forms/ManagerForm/Module.bsl` - the whole
  manager role. There is deliberately no object module: the adapter version lives in exactly
  one place, this module's `ВерсияАдаптера()`.

## Launch contract

The manager client is started by the Java side (`EphemeralLoginLaunch` and
`EphemeralLoginSession` in the plugin sources) under a private Windows job, with `/C`
parameters read through the documented global `ПараметрЗапуска`:

```
EphemeralAttach;Port=<relay port>;Key=<run key>;Adapter=<adapter version>;
RunDir=<absolute run directory>[;Action=OpenList:<metadata object name>]
```

Rules, all enforced by parsing (an unknown, malformed or repeated key refuses the whole
contract - a key appearing twice is ambiguous and is never overwritten):

- `Port` - the plugin-owned loopback relay the tested client listens behind. The adapter
  connects to `127.0.0.1:<Port>` only: a pinned IPv4 literal, no name resolution, no
  alternate endpoint, no fallback, no client relaunch. The value is a TCP port, 1 to 65535.
- `Key`, `Adapter` - the run key and the adapter version this module must equal. One run per
  key on the Java side: the key is claimed before anything starts and is freed only by a
  confirmed release.
- `RunDir` - the only directory this run writes to. The launcher mints it under the system
  temporary directory; a caller never names it, so the run's files cannot be pointed at an
  existing directory. This side checks only its fixed shape: absolute, without `..`, an
  existing directory. The state and stop files are DERIVED from it with fixed names
  (`ai-edt-ephemeral-state.json`, `ai-edt-ephemeral-stop.flag`); the contract carries no file
  paths at all.
- `Action` (optional) - the one controlled action, `OpenList:<metadata object name>` only.
  The object name must be a dot-separated metadata name with no spaces, quotes, slashes or
  separators. Exactly one action is dispatched per run, and only after the operator confirms.

Every state line written to the state file carries the run key and the adapter version this
module actually holds, so a state file is evidence of one run only and is never trusted by
its content alone. It is diagnostic evidence, never the authority to execute anything: the
only file this module reads is the stop flag, and it only ends the run.

## States reported

`contractError`, `versionMismatch`, `starting`, `connecting`, `connected`, `blocked`,
`mainWindowShown`, `confirmRefused`, `operatorConfirmed`, `actionDispatched`,
`actionFailed`, `replayRefused`, `transportFailure`, `unknown`, `closed`. Each is appended
to the run-local state file as one JSON line and shown in the window title.

The role states are kept honest:

- `mainWindowShown` means exactly "the tested application's main window is displayed". It
  does not prove authentication, readiness or permission to act, and nothing acts on it.
- `blocked` means "a non-main window is displayed and is not identified" - the adapter never
  looks inside any window, never reads a title, never takes a screenshot. The operator logs
  in by hand.
- `unknown` covers a missing window or a lost connection. A timeout is never reported as an
  authentication failure.
- `operatorConfirmed` is written only when the operator presses this form's confirm command
  while this handler itself observes the tested application's main window at that very
  moment. No window observation can substitute for it, and no confirmation is kept for a
  later moment: `confirmRefused` says the command was pressed with no application connected,
  no answer, or no main window displayed, and nothing was confirmed.
- `actionDispatched` means the one navigation command was accepted by the tested client. It
  does not mean the requested list is displayed: the testing API offers no way to attest
  which form opened, so this adapter makes no such claim.
- `replayRefused` says the operator confirmed again after the one action of this run was
  already dispatched; nothing runs twice.

## The one controlled action

When the operator confirms, the adapter dispatches the contract's single action at once, on
the main window it observed in that same handler: `ВыполнитьКоманду("e1cib/list/<object>")`
on the tested client's main window. The result is `actionDispatched` when the client accepted
the command or `actionFailed` when it refused it; the flag goes up before the dispatch, so a
refused command is not retried, a lost connection never leads to a second dispatch, and the
state tick never dispatches anything. Nothing of the opened form is read back: no generic wait
on an arbitrary tested form stands in for proof, and which form actually opened is confirmed
by the live check, not by this module. No scenario, no Gherkin, no step library, and no second
action exist in this adapter. This does not replace any existing runner: the plugin's
`vanessa` tool and its password-free / OS-auth paths are untouched.

## Stop

Two stop requests end a run: the run-local stop flag appears (the Java side may create it
with `requestStop()` before releasing the roles), or the operator closes the manager window.
Both record `closed`, disconnect the tested application and stop the state tick. Neither is
claimed to end the process: whether the manager client exits on a form close is not asserted
without the stand. What ends the process is the owned containment on the Java side -
`EphemeralLoginSession.close()` terminates both role trees and confirms the release, keeping
an unreleased role owned until a retry confirms it. The stop flag is the graceful way; the
release is the guarantee. No state survives the process.

## Build

Reproducible through the repository's own tooling on a live EDT (Lead action on SSL Demo):

1. Import the `edt/` project into the workspace (or `external_object_workshop
   operation=create kind=ExternalDataProcessor name=EphemeralLogin`, then copy `src/` over).
2. `diagnostics get_project_errors` on the project - must be empty.
3. `config_io export_object` for `ExternalDataProcessor.EphemeralLogin` builds the `.epf`
   into a run-local output directory, never into the stand profile.

## What is deliberately NOT here

- No scenario playback, no Gherkin, no steps library: login, report, and one confirmed
  list-form action only.
- No password API, no credential forwarding, no automatic authentication.
- No isolation claim: another local program can still reach the tested client's native port
  directly unless the operating system restricts it. The relay's gates bind the relay's own
  two sockets to the run's owned processes; that is transport gating, not OS isolation. The
  relay also serves one bridge at a time (serial accept); a second connection waits until the
  active bridge closes - a documented limitation of the internal relay, not a gate failure.
- No wiring into any public MCP tool. Nothing in the plugin exposes this adapter yet; the
  launch and integration acceptance are separate, owner-approved steps.