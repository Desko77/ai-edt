# Vanessa named-profile launch: local saved test account preparation

Status: prepare-only implementation slice. The named-profile route remains closed by its hard
pre-spawn admission. This amendment neither admits a launch nor implements its environment or
report.

## Approved input change

The owner permits the manager to use one existing **local** EDT RuntimeClient launch
configuration with an explicitly saved test account. EDT persists the account fields as plain
string launch attributes; this slice does not read a live configuration, a live setting, secure
storage, an infobase or a UI.

Selection still requires exactly one RuntimeClient configuration with the exact requested name,
a project and an application. It additionally rejects shared configurations and requires both
authentication switches to be present as typed booleans with values `false` and `false`:
`ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS=false` and
`ATTR_LAUNCH_OS_INFOBASE_ACCESS=false`. There is no default authentication mode, interactive
fallback, legacy/TestClient route change or EPF change.

The launch attributes `ATTR_LAUNCH_USER_NAME` and `ATTR_LAUNCH_USER_PASSWORD` supply the saved
test account. Both values must be nonempty after trimming the validation view; an absent, empty
or blank value refuses preparation. The original strings are passed only in memory to the public
SDK `RuntimeExecutionCommandBuilder` methods `userName` and `userPassword`, together with
`osAuthentication(false)`. The SDK therefore writes native `/N` and `/P` options. The preparation
never calls `start()`, caches or logs the credentials or command, and never includes its argument
list in a report. A downstream SDK failure returns one fixed nonsecret diagnostic.

Selection, account preparation and refusal remain separately testable with synthetic fixtures.
No production dispatcher is wired to an early real credential read in this slice; the existing
pre-spawn refusal stays reachable and decisive.

## Static sources

- EDT SDK 2026.1.3 `RuntimeExecutionCommandBuilder`: public authentication and preparation
  methods; `toProcessBuilder()` only exposes the prepared command.
- EDT 2026.2 RuntimeClient launch UI `performApply`, lines 333-390: the saved local account fields
  are written as launch string attributes.
- RuntimeClient launch delegate INFOBASE branch, lines 151-178: the two authentication switches
  and account fields are read through typed launch attributes.

## Implementation shape

The slice adds `RuntimeClientAccountPreparation` beside the selection and the infobase binding.
`prepare(launchManager, launchConfigurationName, requestedProjectName, requestedApplicationId)`
answers one `Preparation` holding the project, the application and the prepared `ProcessBuilder`,
or one fixed `Refusal` with its fixed sentence. The account is read from the typed attribute map
under `com._1c.g5.v8.dt.launching.core.ATTR_LAUNCH_USER_NAME` and
`com._1c.g5.v8.dt.launching.core.ATTR_LAUNCH_USER_PASSWORD`; a value that is not text is not a
saved account, and a switch that is not a boolean `false` is not an explicit mode. `isLocal()`
separates the local configuration this route admits from a shared one. No caller is wired: the
named-profile route still refuses before a process, and `prepare` never calls `start()`.

## Verification boundary

Tests use only clearly fictitious credentials. They prove local/shared and typed-mode admission,
nonempty account validation, native `/N` and `/P` preparation, fixed nonsecret failures and that
no fixture can spawn. Focused regressions are required. A full Tycho run is conditional on its
separately reserved ledger window, pinned donor and exact target restoration; otherwise it is
reported as deferred.
