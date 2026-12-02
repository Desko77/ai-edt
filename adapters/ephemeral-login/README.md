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
  form: OnOpen/BeforeClose handlers, one confirm command, one state decoration.
- `edt/src/ExternalDataProcessors/EphemeralLogin/Forms/ManagerForm/Module.bsl` - the whole
  manager role. There is deliberately no object module: the adapter version lives in exactly
  one place, this module's `ВерсияАдаптера()`.

## Launch contract

The manager client is started by the Java side (`EphemeralLoginSession` in the plugin
sources) under a private Windows job, with `/C` parameters read through the documented global
`ПараметрЗапуска`:

```
EphemeralAttach;Port=<relay port>;Key=<run key>;Adapter=<adapter version>;
RunDir=<absolute run directory>[;Action=OpenList:<metadata object name>]
```

Rules, all enforced by parsing (an unknown or malformed key refuses the whole contract):

- `Port` - the plugin-owned loopback relay the tested client listens behind. The adapter
  connects to `127.0.0.1:<Port>` only: a pinned IPv4 literal, no name resolution, no
  alternate endpoint, no fallback, no client relaunch.
- `Key`, `Adapter` - the run key and the adapter version this module must equal.
- `RunDir` - the only directory this run writes to. It must already exist. The state and stop
  files are DERIVED from it with fixed names (`ai-edt-ephemeral-state.json`,
  `ai-edt-ephemeral-stop.flag`); the contract carries no file paths at all.
- `Action` (optional) - the one controlled action, `OpenList:<metadata object name>` only.
  The object name must be a dot-separated metadata name with no spaces, quotes, slashes or
  separators. Exactly one action runs per run, and only after the operator confirms.

Every state line written to the state file carries the run key and the adapter version this
module actually holds, so a state file is evidence of one run only and is never trusted by
its content alone.

## States reported

`contractError`, `versionMismatch`, `starting`, `connecting`, `connected`, `blocked`,
`mainWindowShown`, `operatorConfirmed`, `actionDone`, `actionFailed`, `transportFailure`,
`unknown`, `closed`. Each is appended to the run-local state file as one JSON line and shown
in the window title.

The role states are kept honest:

- `mainWindowShown` means exactly "the tested application's main window is displayed". It
  does not prove authentication, readiness or permission to act, and nothing acts on it.
- `blocked` means "a non-main window is displayed and is not identified" - the adapter never
  looks inside any window, never reads a title, never takes a screenshot. The operator logs
  in by hand.
- `unknown` covers a missing window or a lost connection. A timeout is never reported as an
  authentication failure.
- `operatorConfirmed` is the only transition that can lead to the controlled action: the
  operator presses this form's confirm command. No window observation can substitute for it.

## The one controlled action

After the operator confirms, the adapter runs the contract's single action, exactly once:
`ВыполнитьКоманду("e1cib/list/<object>")` on the tested client's main window, then
`ОжидатьОтображенияОбъекта(Тип("ТестируемаяФорма"), ...)`. The result is `actionDone` or
`actionFailed`; nothing of the opened form is read back. No scenario, no Gherkin, no step
library, and no second action exist in this adapter. This does not replace any existing
runner: the plugin's `vanessa` tool and its password-free / OS-auth paths are untouched.

## Stop

Two ways end a run: the run-local stop file appears (the Java side writes it on close), or
the operator closes the manager window. Both disconnect the tested application and exit the
manager client. No state survives the process.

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
