# Expected behavior and response signals

None of this is a defect list. These are responses the server returns deliberately and behaviors
of EDT at scale. Each one has a right reaction, and retrying blindly is never it. Read the tag and
the message before deciding.

## Form binding and template write refusals

New form items require `beforeName` to identify one direct child of the requested container. `FORM_PLACEMENT_INVALID_SIBLING` and `FORM_PLACEMENT_AMBIGUOUS_SIBLING` are structural refusals: inspect the form and name the correct `parentName`; do not assume the field was appended elsewhere.

Extension path assignment does not borrow dependencies implicitly. `EXTENSION_BINDING_UNSUPPORTED`, `EXTENSION_BINDING_UNVERIFIED` and `EXTENSION_BINDING_UNRESOLVED` distinguish unsupported borrowing, unavailable safety proof and an unresolved path. A locally typed own scalar or column may be accepted; a complex tail such as a composition-settings path still needs affirmative runtime proof. An `errorCode` alone does not prove that no earlier transaction step ran.

For MXL and `diagnostics operation=revalidate_objects`, `not_started` with `mutationStarted=false` means the operation did not begin. Revalidation retries are offered only for the typed `BUILDING` state, with `retryAfterMs=500`; unavailable and unknown states are not made retryable by their message text. Only a transient `projectBuilding` or `templateBusy` refusal explicitly marked `retryable=true` invites a delayed retry. `committed_unconfirmed` and `outcome_unknown` must not be replayed: inspect the model and file and follow the recovery hint. A successful write with `workspaceRefreshWarning` means the bytes were written but workspace refresh was not acknowledged; do not repeat the mutation just to refresh the view.

## Signals in a response

| Signal | What it means | What to do |
|---|---|---|
| `Pending` with a `runKey` | A long operation (references on a large object, a test run, an export) did not finish inside the soft budget. A facade operation that leads to a soft-wait tool answers the same way, and it and the direct call with the same arguments share one `runKey`. | Repeat the same call with the same `runKey` and the same parameters. Changing the filters starts a different search. |
| A timeout on a large configuration | The search had no filter, or the index is still building. | Narrow it: `metadataType` or `fileMask`. For references, `skipBsl=true` or a larger `timeoutSeconds` with a retry. |
| `BSL model is not available` | Either the semantic model is not built, or the module path or FQN is wrong. | Check the path first. A wrong path produces exactly this message, and the model itself works on very large modules. |
| `propertyMismatch` with `mismatches` | The object already exists and its properties differ. It is a refusal to overwrite silently, not a failure. | Do not retry the creation. Walk `mismatches` and set each property. |
| `requiresCascadeForms` with `affectedForms` | Removing the field would change forms. | Review the listed forms, confirm the destructive step, repeat with `cascadeForms=true`. |
| Names ending in `ApiNotFound`, or `dcsFactoryMethodNotFound` | The installed EDT runtime does not expose the API this operation needs. | Not an implementation defect and not fixable by retrying. Tell the user and offer the equivalent action in the EDT interface. |
| `kindMismatch` on an export | The output path does not match the object kind. | Match `.epf` and `.erf` to the object. |
| A tool is disabled or not found | A disabled name is refused; a name absent from `tools/list` may instead be a hidden, callable compatibility alias. | Read `aiedt://guidance` and the refusal. Do not bypass a disabled route; do not infer that a hidden name is disabled. |
| An infobase operation refused, and the answer names who holds the base | The runtime clients this EDT launched, and the other AI-EDT servers on this machine with the project open. | Close what it names. An empty list means none that this server can see - a client started from a shortcut, or a Designer opened by hand, is invisible to it and is never "nobody". |
| A removal answered that it removed nothing, naming another operation | The name is not a form item. It is a form, a metadata object or a template, and each has its own operation. | Call the operation the refusal names. Repeating `remove_item` cannot succeed. |
| A typed data-path refusal on an extension form | The path is unsupported, unresolved or lacks necessary safety proof. No implicit adoption is attempted. | Read `errorCode` and the reason; fix the actual binding instead of retrying the same request or broadening dependency borrowing. Do not infer that no earlier transaction step ran. |
| A data path bound on an extension form answered success | The required runtime checks passed or the complete own local typed path supplied positive proof. This is not a platform execution test. | Verify export and behavior in the intended development base; a successful binding is not a promise about arbitrary longer paths. |
| Missing ownership, resolution or persistence checks on an extension path | Required proof is unavailable; the write is refused as `EXTENSION_BINDING_UNVERIFIED`, not accepted with skipped checks. | Resolve the unavailable service or use a positively verified own typed path. Do not expect the historical permissive `dataPathChecksNotPerformed` contract. |
| A data composition write refused, naming what it could not set | The property or the target was not written. A write that does not land is refused rather than reported as done. | Fix the name or the path the refusal names. Do not treat the schema as changed. |
| `settingsVariantRequired` with `variants` | A settings write of `dcs_workshop` (or of the `edit_metadata` operations that run it) on a schema with two or more settings variants, and the call named no `variantName`. Nothing was written: the first variant is no longer taken by default. | Repeat the call with `variantName` set to one of `variants`. For a variant that does not exist yet, create it first with `add_settings_variant` (`name`, optional `presentation`), then repeat. |
| `uiBusy` on an `edit_form` or `edit_metadata` write | The EDT UI thread did not start the write within 60 seconds (busy, or a modal dialog is open). Nothing was changed, and the mutation lock is released, so the next writer is not held behind it. | Run `diagnostics operation=model_availability` and clear the holder; then repeat. A blind retry can wait behind the same holder again. |
| A batch with `stoppedBecause` and entries `skipped:true` | The UI thread did not take one entry's write within the start budget. The entries before it are committed, as a batch always commits them; the stopped entry and the rest did not run. | Re-send only the skipped entries once the UI is free; do not re-send the whole batch, or the committed entries run twice. |
| `outcomeUnknown` | The write may have landed; the answer names the target to re-read. The same `operationId` replays this answer rather than writing again. | Re-read the named target and decide what is still missing. Never repeat the write blindly. |

Tools correct callers on their own: a wrong enumeration value comes back with the valid ones, a
missing required parameter comes back with an example. Read the message instead of guessing the
next attempt.

## A started write, and a repeat under the same operationId

An `edit_form` or `edit_metadata` write is refused before it starts - `uiBusy`, nothing changed -
or waited for to its real outcome once the UI thread has started it. From that start to the moment
the answer is sent, the call's own result is the only answer: an operator signal (RETRY, CANCEL and
the rest) no longer replaces it, and `tasks/cancel` on a run whose write has started leaves the
task `working` until the write's actual outcome, which becomes the task's result. Before the start,
a signal or a cancel wins as before, and the write it beat does not run.

For supported synchronous writes, including `edit_form` and single `edit_metadata` operations,
`operationId` identifies a repeat of the same call. A concurrent repeat waits up to 60 seconds; if
the first call is still running, it may return `in_progress`, not the final result. A successful
result is replayed, a known failure is not retained and may run again, and a different
`operationId` identifies a different call. An `outcomeUnknown` result is retained too: it may mean
the write landed, so replaying the response is not a safe retry. Re-read the named target and do
not repeat the write blindly.

For a long-running `edit_metadata` operation that returned `Pending`, poll by its `runKey` to
collect that specific run. A poll without `operationId` still collects under the original key; a
poll with another key is refused. `Pending` itself is not cached as a result. A repeat racing with
collection is not guaranteed to receive the final result: it can time out as `in_progress`, and a
poll after the run entry has been removed can return `runKey not found`.

These records are in memory, and an EDT restart resets them. The run registry keeps a finished,
uncollected result for five minutes (two when it exceeds 4 194 304 characters). Its default
thirty-minute abandoned-entry TTL applies only before the work body begins; a body already
executing is not evicted by that TTL. The operationId store keeps a successful or `outcomeUnknown`
result for five minutes after the call finishes. After a TTL expires or EDT restarts, the same key
no longer guarantees protection from a second write: inspect the target before deciding whether to
submit again.

## The preset in force for this run

The saved selection on the **Tools** tab is one source of the preset; `AIEDT_TOOL_PRESET=<ID>` in
the EDT process environment is the other. The variable is read once when the settings service is
created and is not an MCP argument. Accepted IDs, ignoring case and surrounding whitespace
(including non-breaking space): `ALL_TOOLS`, `CANONICAL`, `READ_ONLY`, `EDITING`, `DEBUG_AND_TEST`,
`CODE_REVIEW`. `CUSTOM` is not selectable: it names a hand-picked saved selection.

A valid session preset supplies the disabled and unlisted sets for `tools/list` and the call gate
for the whole run; it is not written to the saved selection. The **Tools** tab announces
`Session preset in effect: ...` and labels its editable control `Saved preset:`. Saving a checkbox
or another preset there changes only what the next EDT start uses; the running session keeps the
session preset. Without the variable the saved selection applies. A blank value is the same as no
variable. An unknown non-blank value, including `CUSTOM`, is ignored: the saved choice remains in
force, one warning with the allowed IDs is logged, and the tab shows the notice that the value was
ignored. An environment read that is denied is treated as no variable. `aiedt://guidance` reports
availability under the preset in force, so a tool missing from `tools/list` or refused by the
preset is not proof that the server lacks it.

## Stopping instead of looping

One editing cycle is one object or one module until it validates. After two failed attempts at the
same error with the same approach, change the approach. If no other approach is visible, stop and
ask. Stopping applies to that approach, not to the task: finish the independent parts and say what
is left.

## Module text, ranges and write targets

`read_module_source` accepts `projectName`, `modulePath`, `startLine` and `endLine`.
The bounds are inclusive and 1-based; one answer carries at most 5000 lines. Each range call selects
and reads the source again, so do not assume ranges taken across edits describe one revision.
`read_method_source` accepts `projectName`, `modulePath`, exactly one of `methodName` or `methodBatch`, and optional `includeDoc` (default false). `methodBatch` is a JSON array of 1 to 25 nonblank method names without case-insensitive duplicates. It reads one text snapshot and lists names not found separately; it does not fall back to the EDT model when the text is unavailable. Each batch block includes the method's leading annotations (such as `&AtServer`) and the contiguous `//` comment immediately above them or above an unannotated declaration. A blank line separates a leading comment, but does not detach an annotation. Preprocessor lines stop the scan; batch does not interpret `#Insert`/`#Delete` controlled changes. With `includeDoc=true`, batch prefers the comment directly above the first annotation and otherwise uses the one directly above the declaration.
A single-method read without the EDT model (from a provider, an unsaved editor buffer or a file) may omit an annotation that the batch read includes.
These readers do not declare `resultId`, `offset`, `pageSize` or a pinned-result continuation.
Do not invent those arguments or confuse line-range reading with a `Pending` / `runKey` operation.

Both readers choose a matching module provider first, then an unsaved physical-editor buffer,
then the file. Provider priority also applies when a physical file and unsaved editor exist at the
same address. `Unsaved` marks a physical-editor answer. Provider answers name `source` and
`container`; read the source note before writing. `write_module_source` and `diff_module` use the
physical file when present, otherwise the provider. With both present, the reader names the
physical write and comparison target. A write to a physical file with unsaved editor changes is
refused; save or revert the editor first. Ordinary-form module addresses are `src/`-relative paths,
not module FQNs or paths prefixed with the project name; a leading `src/` is accepted and stripped.

After a successful file-backed write, `write_module_source` can compare BSL validation of the old
module text and the saved text, in separate isolated resources. The previous-problems section uses
the current line only when the diff maps the old source line uniquely; otherwise it marks the
original line. New findings are counted as a multiset, so an added duplicate remains new even when
its message matches an existing finding. The two passes run in order under one short budget. A busy
workspace/validator, timeout, failure or text change before or after comparison yields
`validationDiffStatus: notChecked` with a reason, without a zero-count claim or a write failure.
Every response names `validationDiffScope: isolatedModuleBsl`, including `checked` with zero new
findings. This check excludes background project checks and may miss project-level
`undefined-variable` findings. It is not a project-wide diagnostics result; run
`diagnostics operation=revalidate_objects` for the object, then `diagnostics operation=get_project_errors`
for project findings.

## Large configurations

- A project-wide search with no filter times out. Narrow it by `metadataType` or `fileMask` every
  time.
- Reach for `get_module_structure` and `read_method_source` first. They work on modules of tens of
  thousands of lines and return exact method boundaries. Fall back to reading raw files only on an
  actual model failure, not preemptively because a module looks big.
- Line numbers from a text search mark the matching line, not the method boundary. Take boundaries
  from `read_method_source`.
- `get_module_structure` counts a region's bounds from the `#Область` / `#КонецОбласти` pair in the
  text and in the model: the end is the closing directive's line, an unclosed region ends at the
  module's last line, and regions are listed by increasing start line. Its `Params` column reads a
  signature written over several lines and keeps the brackets of default values. `Экспорт` after a
  parameter list is matched without regard to case here and in `read_method_source`.

## Synchronization between EDT and the infobase

EDT decides between an incremental and a full upload by comparing the project configuration
against a stored baseline. If they do not match, or no baseline exists, the upload is full. EDT
2026 keeps the baseline inside the workspace, in the project's private working location
(`.metadata/.plugins/org.eclipse.core.resources/.projects/<project>/com._1c.g5.v8.dt.platform.services.core/ib-sync/ss/<infobase>/`);
older EDT kept it under `%APPDATA%/.1cedt/ib-sync/ss`. `sync_control` reads both, the workspace
store first, and each baseline in `status` names its `store`.

`sync_control` operations `status` and `diagnose` are read-only and safe. `suppress` gates only the
background automatic synchronization, and is reversible; explicit actions such as a manual database
update are not gated by it.

**`mark_synchronized` and `reseed_baseline` only on an explicit instruction from the user, never on
your own initiative.** Both make EDT believe the infobase already matches the project. If a real
difference exists, EDT will silently skip genuine changes. Only the user knows what has not
changed.

## A finding of the pre-update scan, and the one you did not cause

`update_database` scans the project with AI-EDT's own static pre-export scan (`validate_for_export`)
before it writes, and a finding stops the call. These are our findings, not a verdict of the
platform: they pass `get_project_errors` and are refused when the infobase loads the configuration.

A finding your task caused is yours to fix. A finding your task did not cause is not yours to fix
and does not stop the work: pass its check id (`findings[].check`) in `bypassedCheckIds`. Only the
named ids are let through; every other finding still stops the update; an id the scan does not know
is refused before anything is scanned, so a misspelling cannot pass as a bypass; and the answer
lists what was let through in `bypassedFindings` (`check`, `file`, `line`), with `bypassedCount` and
`bypassedFindingsNote`. Report those findings to the owner in your final answer.

`skipValidation=true` keeps its old meaning and stays the last resort: it skips the whole scan and
reports nothing, including the findings you would have wanted to know about.

## An update that would delete data

`update_database` compares the infobase's synchronization baseline with the model before it starts
anything (`protectData`, on by default): the manifest of the last synchronization (`ConfigDumpInfo.xml`),
one record per entity the base holds, matched against the model by `uuid`. An entity that carries
data and is gone from the model means the restructure would drop its table, and the call is refused
with `status=confirmationRequired` and `nothingStarted=true` - no update, no claim on the infobase,
no client stopped. The answer names the addresses in `dataLossTables` (`Catalog.X`,
`Catalog.X.Attribute.Y`), their number in `dataLossCount`, the baseline file in `dataLossFile` and
what was compared in `dataLossCheck`. A rename keeps the uuid and is not a deletion. A base with no
baseline file, or a model that cannot be read whole, is not compared: `dataLossCheck` says so and
the update is not stopped.

**`acceptDataLoss=true` is the user's decision, not yours.** Passing it is the one way to carry the
deletion through, and only what this comparison found is accepted, for that call alone. Show the
user `dataLossTables` and let them decide; a silent restructure is exactly what losing the table
and its data looks like from their side.

`infobase_admin operation=inspect_database_sync` answers the same comparison without starting any
update: its `dataLossProtection` block carries `pendingDataLoss`, `pendingDataLossCount`,
`dataLossCheck`, `baseline` and `nextStep`, beside `dataLossCompared`, `nextUpdateProtectsData` and
`acceptDataLossDefault=false`. Read it when the decision is still open and an update has not been
attempted.

## Before a merge, and the way back from it

`insights operation=compare_three_way` with an intent other than a report records a restore point
of the PROJECT FILES before the merge begins and answers `mergeRestorePoint` and
`mergeRestoreNote`. A point that cannot be taken stops the merge before it starts
(`mergeStarted: false`) - read that as nothing having happened, not as a partial merge.
`git operation=create_merge_restore_point` takes such a point on demand, and
`git operation=restore_merge_point` puts those files back. The restore takes a required
`pointId`: a missing or blank id is refused before any file is written, and the latest point is
not picked for you; pass the id returned by the creation or `mergeRestorePoint`. The answer lists
`restoredFiles`, `restoredCount`, `unchangedFiles` and `removedFiles` - project files the point
does not hold are removed, and a file whose bytes already match the point is not rewritten. A
restore that stops halfway still removes the extras and refreshes the workspace, and names what it
did not put back in `unrestoredFiles`; an extra that could not be deleted is named with its reason
in `cleanupFailures` and a failed workspace refresh in `refreshFailure`, and either makes the
answer an error. `git operation=delete_merge_restore_point` drops a recorded point by its
`pointId` - required, and only a point of this project - without touching any project file; a ref
or a copy directory that could not be deleted is an error, and the index entry is kept so the
point can be deleted again.

`extension_workshop operation=preview_cleanup` builds the read-only plan and `planDigest` for
borrowed objects that no longer differ from the current base. `apply_cleanup` applies it only with
the matching `expectedPlanDigest`; a missing or stale digest is refused before any deletion, and a
stale one asks for a new preview (`newPreviewRequired`). Once the plan and the candidates pass the
checks, a restore point of the project files is taken before the first deletion and its id is
returned as `pointId`. A cleanup that deletes every candidate answers `status=applied` with
`deleted`, `deletedCount` and `pointId`.

`apply_cleanup` deletes candidates one at a time and stops on the first failure or cancellation. The
call's cancellation flag is checked before every deletion: a withdrawal naming the call or the
operator's cancel stops candidates that have not started. An already started deletion is not
interrupted or undone; unattempted candidates go to `remaining`, and the answer is
`status=partial`, `reason=cancelled`, with the removed ones in `deleted` and the created point in
`pointId`. A failed deletion gives `status=partial`, `reason=deletionFailed`, with the
failed candidate in `failed` and its reason in `failureReasons`; candidates after it are
`remaining`, not failed. When the result of the started work cannot be received, the answer is
`status=outcomeUnknown`, `reason=applyOutcomeUnknown`, `mayStillBeRunning=true`; it carries only
the progress recorded when the answer was formed - `pointId` if the id had already been recorded,
and non-empty `deleted`, `failed`, `remaining`, `failureReasons`. An absent list there is not an
empty result. An absent `pointId` means only that the id had not yet been recorded in the answer
when it was formed: the work may still be running and a restore point may be created later. The
`note` and `error` texts `no restore point was recorded yet` and
`No restore point has been created yet` also describe the snapshot when the answer was formed, not
a guarantee that no point exists: the point id is recorded during the work before the log line and
before any deletion, while the answer is formed later. Do not read them as proof that the point is
absent.

The cleanup log is best effort: writing can fail or the plugin can already be stopped, so the
absence of any of its lines proves nothing about whether a point exists, whether anything was
deleted, or whether the work has finished. It has three kinds of records:
`Extension cleanup restore point:` with `pointId`, `Extension cleanup apply interrupted:` with
`status=outcomeUnknown`, `final=false`, `pointId` and the known lists `deletedKnown`,
`failedKnown`, `remainingKnown`, and
`Extension cleanup apply:` with `status`, `pointId`, the final `deleted`, `failed`, `remaining`
lists and `reason` when present. Check the log and the project state, but do not treat them as
guaranteed confirmation.

The `outcomeUnknown` answer itself, an empty log and a successful `preview_cleanup` do not confirm
that already running work has stopped or finished: `preview_cleanup` only builds the current plan,
and started UI-thread work may still be running. Wait for confirmation that the work has finished
before calling `preview_cleanup` or `apply_cleanup` again or restoring anything. If completion
cannot be confirmed, do not repeat the cleanup and do not restore. Restore the files with
`git operation=restore_merge_point` only with a confirmed explicit `pointId`.

**The point and the restore cover project files only. The infobase is not copied and is not rolled
back.** This holds for the point taken by a merge and for the one taken by `apply_cleanup`. A
merge that reached the base has to be undone in the base by other means; a restore that put the
files back does not put the data back.

## Things that fail early by design

- In an extension project, a common module created with `privileged=true`, or with `global=true`
  combined with `server=true`, is rejected up front rather than producing an invalid module.
- An event subscription handler must be `CommonModule.Name.Method` or `Name.Method`. A bare method
  name cannot be resolved.
- Deleting an XDTO package by FQN is not supported; remove it through the file system.

`edit_metadata create_object` takes a `properties` object of property name to value, applied to the
new object in the creating transaction - `{"methodName": "CommonModule.A.B", "use": false}` on
a `ScheduledJob`, for one. A property the object's type does not have is refused and **nothing is
created**. A property given both there and as its own argument must carry the same value. Setting
properties this way is one call; creating and then setting them one at a time is several, and the
object exists in between.

New catalogs carry `inputByString=Code,Description`; new documents carry `inputByString=Number`.
`properties.inputByString` replaces this list with comma-separated field names. Every requested
field must resolve; an empty or partially unresolved list refuses creation. Reference properties
are applied after attachment, before the creating transaction commits.

## Synonyms on creation

An omitted or blank `synonym` on a creating call is not "leave blank": the new element gets a
synonym generated from its name in the configuration's default language. The configuration's own
`namePrefix` is removed from the start only when text remains; the name itself is never changed.
Explicit text or a JSON map of language codes is kept as given. The metadata routes report
`synonymApplied` and `synonymSource` (`explicit` or `generated`), with `synonymNotSet.reason` when
the write failed; `ordinary_forms create_form` reports `synonymSource` and stores the text in
`model.synonym` and `title`. An omitted `synonym` does not overwrite a non-blank existing synonym.
The full rule and the root-language exceptions are in `facades.md`.

## Validation that looks wrong but is stale

After creating a project and populating it, markers about unknown `String` or `Number` types are
leftover derived state, not type errors. Revalidation does not clear them. `clean_project` does.
Checking a freshly built project without a clean pass tells you very little.

## Support snapshots and the limit

A merge leaves a support snapshot in the project's `.settings`. Ordinary ones past the limit are
removed when the server starts, so they do not accumulate. A snapshot from a merge whose outcome
nobody has established is protected and stays: only a person can establish what a merge left
behind. `sync_control operation=release_support_snapshot name=<file>` takes the protection off one
snapshot, after which the limit applies to it. Deliberate, and one at a time.

## An object the support registry will not let you change

A write into an object whose support entry closes it (`ChangesNotAllowed`, and the environment
agrees) is refused before the transaction opens - in `edit_metadata`, in the form operations and in
`write_module_source`. The refusal names the object's FQN, the mode it is set to, `canEdit` and how
the protection is lifted, and carries the tag `supportLock`. A nested subsystem
(`Subsystem.A.Subsystem.B`) is checked by its own support entry. Reading operations
(`get_form_structure`, `list_named_areas`, `read_template`, `check_print_width` and the like) do not
ask about support.

**Lifting support protection is the user's decision.** Do not change a support mode to get a write
through. Report the refusal and what it names, and let the user say whether the object may be
changed.

## An answer that is part of the work says so

Eight scans stop when the call is withdrawn, at a boundary that leaves what they have gathered
whole: `find_dead_code`, `detect_query_anti_patterns`, `sensitive_data_scan`,
`find_rls_violations`, `project_metrics`, `dependency_graph`, `find_references` and
`semantic_metadata_search`. The metadata search reports `incomplete` and `stopReason` when stopped;
its native collector cannot count how many objects EDT scanned. Other searches carry a `cancelled`
field naming how far they got - "cancelled by
the operator after 2304 files" - and everything beside it is a part of the work, not all of it.

Read that field before drawing anything from the result. An empty list under it means the scan
stopped, not that there is nothing to find, and these tools say as much in words: "Nothing had been
found when the scan stopped", never "No violations".

`project_metrics` is the one to read most carefully, because its answer is counts rather than
findings. When it stops it reports `partial=true` and lists `unscannedModules`, every count in it is
a floor, and the sections whose step never ran - `objects`, `errors`, `forms` - are ABSENT rather
than zero. A missing section is the answer to "was this measured", and `tests.yaxunitDetected`
appears only when the module scan finished or a test module was actually found.

A withdrawal comes from the client as `notifications/cancelled` naming the call's `requestId`, or
from the person at the status bar. Either way the tool is not interrupted mid-unit.

A cancelled task turns `cancelled`, and its `statusMessage` says what stopping came to: the work
stopped; it was told to stop and had not ("It may still be running and still writing"); or only the
waiting stopped, because a Designer-mode process cannot be interrupted once started. The outcome is
said together with the last step the run announced (`failed at <step>: ...` / `cancelled at <step>:
...`). A run that answers a refusal (the answer a synchronous call would mark `isError: true`)
settles the task as `failed`, and `tasks/result` returns that refusal as a result with
`isError: true`; only a task with no answer - the body threw, or the server no longer holds the
run - reports a JSON-RPC error. The run key is held until the body of the call finishes, so the same
work asked for again inside that window answers `stillStopping: true` instead of starting a second
run - that is the cancel being allowed to finish, not a failure to act on. `get_tasks` names the
closed projects it did not read.

## A dependency graph walks from the root its selector named

`insights operation=dependency_graph` takes its root from `scope` or, with no scope asked, from
the selector: `objectFqn` an object, `moduleFqn` a module, `subsystemName` a subsystem, and
nothing the whole project. A selector under `scope=project`, a selector the scope does not
take, and two selectors together are refused by name - never dropped in silence, which used to
walk the whole project and read as thousands of nodes with no edges. A root that does not exist
answers with the `rootNotFound` tag. The seed of the walk fits
`maxNodes` like the walk itself: more roots than the cap are cut, the answer says
`truncated=true`, and the edges of the roots it took are in it. The module level resolves its
modules through the project files; a module whose file is there and whose model did not load is
named in `modulesUnloaded` and `modulesUnloadedNames`, and a module level with not one loaded
module is a refusal, not an empty graph.

## A metadata dependency graph names metadata

`insights operation=dependency_graph` keeps what its level is about: `metadata` carries metadata
objects, `mixed` carries metadata objects and BSL modules. An end of that kind is required on BOTH
ends of an edge, as the source and as the target: an EDT-internal end is dropped at whichever end
reports it (`internalEdgesDropped` when any were, counted once per edge; on `metadata` an edge with
a BSL module is dropped the same way). A root of a kind the level does not carry is no node either,
and `internalRootsDropped` names it. Repeated edges of the same `from`, `to` and `via` are one edge,
and `count` is the number of references between that pair - one reference met from both sides stays
one - and is written when it is greater than 1. `edgeKinds` keeps only the named `via` values - an empty list keeps every kind, the way an
absent argument does, and the answer writes no `edgeKinds` field for it; a kind the walk never saw is `unmatchedKinds`, not a refusal. On `level=modules` a non-empty argument is not applied
(`edgeKinds: notApplied`) and `calls` edges merge the same way. On `level=mixed` a scheduled job and an event subscription each give an edge to the common module their method reference names (`CommonModule.Method` in the job's method name property and in the subscription's handler), with the method name as `via` and `resolution=model`; a name the project answers with no common module gives no edge. These rows pass `edgeKinds` like the rows of the walk, and a refused kind is counted in `edgesDroppedByKind`.

On `level=modules` an incoming edge (`direction=in`) is any call the reference index holds, and an outgoing edge (`direction=out`) is a call written `CommonModuleName.Method(...)`: calls through a manager, an object or a variable are not outgoing edges. An outgoing edge also comes from a call written as a string: `"CommonModuleName.MethodName"` as the first argument of `ДлительныеОперации.ВыполнитьВФоне` and `ФоновыеЗадания.Выполнить` (`BackgroundJobs.Execute`) and as the second argument of `ДлительныеОперации.ВыполнитьФункцию` and `ВыполнитьПроцедуру`, which take their execution parameters first, when that common module exists, a method name literal in a `New NotifyDescription` (`ОписаниеОповещения`) whose source is `ThisObject` (`ЭтотОбъект`) or a common module name, and `AttachIdleHandler` (`ПодключитьОбработчикОжидания`) naming a method of its own module. A string-written call naming the module the call sits in is an edge of that module onto itself. A name the method declares as its parameter or variable hides the module of that name in the string-written calls the same way as in the plain ones. The method name has to be a string literal, and a string the target does not answer with that method gives no edge. Every edge of the module level carries `resolution`: `model` for an edge the reference index gave, `name` for one the text gave, and an edge both gave is `model`. A `name` edge carries `sites` - the places of its calls as `{file, line}`, sorted by file then line, at most 5, with `file` the calling module's path relative to `src/`, read off the resource address or, when that address names no `src/` path, derived from the module's FQN - and its `count` is the full number of places, always written; a `model` edge has no `sites` and keeps the reference count. With `direction=both` the incoming edges are collected first and may fill `maxNodes` before the outgoing ones.

## Cancelling an update that never gave you a runKey

`update_database` can be cancelled without one, addressed by `projectName` instead: that is what
names the run when the call that failed never returned a key. Without `projectName` the cancel is
refused rather than guessing which run was meant. The answer reports how many runs stopped being
tracked, and names no infobase holding - runs are keyed by project and holdings by infobase, and
nothing ties the two. `MonopolyLock.outstandingHere` is what reports holdings.

## The thick client competes for the infobase

While EDT holds a file infobase, launching a batch Configurator against that same infobase blocks
and hangs. That is a lock, not a fault. Operations that need the thick client are exposed as
tools - `update_database`, the configuration and extension exports, external object export - and
they hand the lock over correctly. Use them instead of starting a Configurator yourself.

## A Vanessa run under a named TestClient profile

`launchConfigurationName` names a saved EDT launch configuration that stores an explicit user - an
exactly empty password is accepted for a user without one - and `testClientProfile` the exact name
of a saved Vanessa TestClient profile. The feature must contain the literal
`$$TestClientProfile$$`, which the tool substitutes before passing `ShowMainForm`, so Vanessa loads
its saved profile table; one `.feature` runs under different profiles this way. The answer reports
`scenario=passed` only when every scenario finished and passed, and a profile that is not there is a
refusal, not an empty run. Vanessa stores profiles per 1C user, so prepare them with the same named
call.

A run that could not restore EDT's infobase connection afterwards carries `infobaseRestored=false`
with `retryable=false` and the hint `Reconnect the infobase in EDT.` - reconnect the infobase in
EDT; repeating the call does not repair it. A feature that does not end with
`И я закрываю TestClient "$$TestClientProfile$$"` leaves the run waiting until its deadline.
Preparing the profiles and the refusals they produce are in
`references/vanessa-testclient-profiles.md`.
