# Ephemeral login adapter (author-sourced, 1C side)

The 1C half of the controlled ephemeral login adapter for Vanessa-free TestManager runs.
Authored for this repository; no part of it is taken from any third-party data processor.
License: AGPL-3.0-or-later, same as the repository; per-file headers carry the notice.

## What it is

A standalone external data processor source that acts as the whole TestManager role of one
ephemeral login run. It is NOT the configured Vanessa Automation processor, it loads none of
Vanessa's settings, and it writes nothing to profile or settings storage. The tested client
profile stays entirely in memory: one `ТестируемоеПриложение` object created from the launch
contract and dropped when the run ends.

Provenance of the approach: the platform documents a standalone external processor form using
the testing API under `/TESTMANAGER` independently of any test runner (ITS
`its-metod8dev-5011-hdoc`, "Тестирование" chapter). That example is a reference for
architectural possibility only - no code is copied from it, and it proves neither login
readiness nor that the `/Execute` launch mode of a foreign processor is safe. This adapter
keeps its own contract instead.

## Launch contract

The manager client is started by the Java side (see `EphemeralLoginSession` in the plugin
sources) under a private Windows job, with `/C` parameters of exactly this shape:

```
EphemeralAttach;Port=<relay port>;Key=<run key>;Adapter=<adapter version>;
StateFile=<run-local state file>;StopFile=<run-local stop file>
```

Every key is mandatory and no unknown key is accepted: the parse refuses rather than ignores.
The `Port` names the plugin-owned loopback relay the tested client is already listening behind.
The adapter connects to `127.0.0.1:<Port>` only - a pinned IPv4 literal, no name resolution, no
alternate endpoint, no fallback, no client relaunch.

## States reported

`contractError`, `versionMismatch`, `starting`, `connecting`, `connected`, `unknown`,
`waitingForLogin`, `ready`, `transportFailure`, `closed`. Each is written to the run-local
state file as one JSON line and shown in the window title.

The role states are kept honest:

- `ready` means exactly "the tested application's main window is displayed" - nothing about
  authentication is inferred from it;
- `waitingForLogin` means "a non-main window is displayed" - the adapter never looks inside
  that window, never reads its title, never screenshots it. The operator logs in by hand;
- `unknown` covers a missing window or a lost connection. A timeout is never reported as an
  authentication failure.

## Stop

Two ways end a run: the run-local stop file appears (the Java side writes it on close), or the
operator closes the manager window. Both disconnect the tested application and exit the
manager client. No state survives the process.

## Files

- `src/ObjectModule.bsl` - the adapter version, the only export.
- `src/Forms/ManagerForm/Module.bsl` - the whole manager role: contract parsing, connecting,
  state machine, reporting, teardown.

Build into an EPF through the repository's own EDT tooling (`external_object_workshop
operation=create` for the project, then `config_io export_object`); the built artifact is
run-scoped, not installed into any profile.

## What is deliberately NOT here

- No scenario playback, no Gherkin, no steps library: this is a login-and-report adapter only.
- No password API, no credential forwarding, no automatic authentication.
- No isolation claim: another local program can still reach the tested client's native port
  directly unless the operating system restricts it. The relay's gates bind the relay's own
  two sockets to the run's owned processes; that is transport gating, not OS isolation.
- No wiring into any public MCP tool. Nothing in the plugin exposes this adapter yet; the
  launch and integration acceptance are separate, owner-approved steps.
