# Call orders for common tasks

Recipes, not rules. Each one assumes EDT is running and `get_edt_version` answered.
For launch, import, export and ordinary-form tasks, first read MCP resource `aiedt://guidance`
through `resources/read`. Its availability reflects the current preset; the operation's help and
its actual response decide whether the chosen arguments are accepted.

## Understand an unfamiliar feature

1. `insights operation=semantic_metadata_search` or `code_search operation=text_search` to find the
   entry point. On a large configuration always narrow the search - see `expected-behavior.md`.
2. `ai_context` with the object FQN: metadata, module list and module structure in one call.
3. `get_module_structure` for the module that matters, then `read_method_source` for the two or
   three methods that matter. Do not read whole modules.
4. `code_search operation=call_hierarchy` with `direction=incoming` to learn who calls a method,
   `outgoing` to see what it calls, when the module and the method are both known. For incoming
   calls, `depth` follows up to five levels and skips cycles. Treat `cancelled by the operator`
   as an incomplete answer, not as evidence that a method has no calls. Some rows may show only
   the module path. If the code changed during the search, wait for EDT to update its index and
   retry. `method_references` is a text search for candidates when the module is not known.
5. `code_search operation=object_references` for everything that touches a metadata object,
   including forms, roles and subsystems - references a text search cannot find.

## Change BSL safely

1. `read_method_source` for the method you are about to change, so the replacement is based on
   what is there now.
2. `write_module_source` with a targeted mode: `replaceMethod` by name, or `replaceLines` with
   `expectedText` so a shifted file fails loudly instead of silently overwriting the wrong lines.
   After a successful file-backed write, inspect its module-only before/after validation sections.
   `validationDiffScope: isolatedModuleBsl` names the check's scope, even when `checked` reports zero.
   It may miss project-level `undefined-variable` findings and excludes background project checks.
   `validationDiffStatus: notChecked` names why the comparison was unavailable; it does not mean the
   module is clean and does not mean the write failed. For project findings, run
   `diagnostics operation=revalidate_objects` on the object, then `diagnostics operation=get_project_errors`.
3. `validate_query` immediately for any query text you touched.
4. `diagnostics operation=revalidate_objects` on the object, then
   `diagnostics operation=get_project_errors` filtered to it.
5. `code_review` for style and complexity findings when the change is substantial.

Whole-module `replace` overwrites everything in the module. Use it only when you genuinely mean to
replace the whole file.

## Create metadata

1. `edit_metadata operation=help` to confirm the operation exists and what it needs. This step
   prevents the most common failure: hand-rolling a `.mdo` edit for something the server already
   does.
2. Use one `edit_metadata` call with `batch=true` and `stopOnError=true` for an ordered creation sequence, including one object with its attributes and tabular sections. Each entry commits separately; the batch is not atomic.
3. If the batch returns `Pending`, collect it using the same `runKey`; do not resubmit it. Read `batchResults[]`, keep committed entries, and verify the affected model before retrying a failed write whose outcome is uncertain. Correct and submit only the remaining work.
4. `diagnostics operation=revalidate_objects`, then `get_project_errors` on the new objects.

`synonym` is optional on creating operations: omitted or blank, a new object or child gets a
generated synonym from its name in the configuration's default language, with the configuration's
own `namePrefix` removed only from the start and only when text remains; the technical name is
unchanged. Explicit text or a JSON map of language codes keeps your wording, and `synonymSource`
reports `explicit` or `generated`. On the metadata routes, `synonymApplied` reports whether the
write landed; `ordinary_forms create_form` reports `synonymSource` only and puts the text in
`model.synonym` and `title`. Full rules and root exceptions: `references/facades.md`.

On a freshly created project, validation markers such as unknown `String` or `Number` types are
stale derived state rather than real type errors. Revalidation does not clear them;
`diagnostics operation=clean_project` does.

## Fill a spreadsheet template

Create the empty template if needed, then use `mxl_workshop operation=apply_changes` to fill one existing template. Pass `projectName`, `ownerFqn`, and `templateName` once and `changes` as a JSON array of ordered `set_cell`, `merge_cells`, `format_cells`, and `add_named_area` objects. Use the same arguments as the individual operations, without a target or `dryRun` in any entry. The outer `dryRun` previews the whole set without saving.

An invalid entry reports a zero-based `changeIndex` when available. A file-save error does not imply that the model is unchanged: read the result before attempting a corrective write. Do not replay a whole batch after a timeout or an uncertain save.

## Write a query

1. Ask what you may select from. `insights operation=describe_db_tables` lists the tables an object
   turns into and the fields of each - the main table, one per tabular section, a register's virtual
   tables with their parameters - named in both languages, ready to write after `ИЗ`. This is the
   half validation cannot cover: validation rejects a field you invented, and says nothing about a
   field you never thought to ask for.
2. Write it.
3. `validate_query` with the project name. For a data composition query pass `dcsMode=true`.
4. Fix what it reports, revalidate. The `hints` array flags SQL habits that do not exist in 1C
   query language.
5. Before writing BSL that reads the result, ask again with `describeResult=true`. It returns each
   result table with its column names and types, taken from EDT's model rather than from the text -
   which is how you avoid inventing a column that is not there. A column with no type reported is
   one whose type could not be determined; it is not a column of unknown-but-guessable type.
   `packageIndex` counts temporary-table statements too, so it matches the real
   `ВыполнитьПакет()` position. An asterisk is expanded into the fields it stands for, named in the
   language the query is written in; a star over a nested query or a temporary table stays as one
   column, because there is no table of the model behind it.

In an extension project the query is checked against two models: the extension's own and the
configuration it extends. A clean answer from the configuration settles the query whole and is
named in `resolvedInProject`. When neither model is clean - a query mixing a borrowed object's
non-adopted attribute with an object the extension declares itself - the two answers are settled
place by place: a missing-field error of the extension is dropped only where the configuration is
silent at that very place and the table the field's alias names resolves in the configuration's
model within the query that declared the alias - one query of the package, one union part, or one
nested query. Every other finding - a warning, a type mismatch, a syntax complaint - stands, and an
alias redeclared by another query of the batch settles nothing of the query that declared it
first. The answer then names both projects in `resolvedInProjects`, and one place is reported once.

Do not batch several queries and validate at the end - a failure then costs a hunt for which one
broke.

## Edit a managed form

1. `get_form_structure` to see the element tree, with `depth` or `subtree` for a large form.
2. `edit_metadata` form operations to add, change or remove elements.
3. `get_form_screenshot` to see the result as the editor renders it. The picture is named after the
   surface it came from. On a default Windows install that is a copy of the visible designer taken
   from the screen (`-windowCapture.png`), so the editor has to be visible: a minimized window or
   another editor tab in front is refused with that condition named, and a copy that comes back empty
   on a session is refused rather than returned as a black frame. For the whole laid-out form - the
   reliable picture - EDT has to be started with both `-DnativeFormBufferedLayoutRender=true` and
   `-Djava.io.tmpdir=<dir>\` - trailing separator included, EDT joins the directory and the file name
   without one - in the launcher's `1cedt.ini` after `-vmargs`, then a restart; in buffered mode the
   Windows designer ignores the screen scale, so elements look enlarged and a click selects the wrong
   element. A form the SWT renderer draws (native rendering off) is photographed as the visible canvas
   instead. A frame one colour covers 99 per cent of or more is refused as blank rather than returned.
4. Revalidate, then read errors.

Never hand-write `.form` XML. The form model has invariants the constructor maintains and a
hand-edit does not.

## Edit an ordinary form

An ordinary form has no model in EDT: its layout and its module are two entries of a `Form.oform`
container, and `ordinary_forms` is the tool that reads and writes them.

1. `ordinary_forms operation=audit` to see which forms the project has and whether their containers
   read back unchanged, then `operation=layout` on one address: `formFqn`
   (`Catalog.Products.Form.ItemForm`) or `modulePath` (`Catalogs/Products/Forms/ItemForm/Module.bsl`).
2. `operation=describe_owner` for the owner's attributes and tabular sections before composing a
   form, then `operation=create_form`. That creator lays the form out itself, so the arguments that
   shape it - `width`, `height`, `withFields`, `withTables`, `withCommands`, `columns`,
   `tabularSections` - go to `ordinary_forms`, not to `edit_metadata`. `edit_metadata
   operation=create_form formType=ORDINARY` reaches the same creator for the narrower set of
   arguments and refuses the rest by name.
3. Edit with the layout operations: `add_element`, `set_property`, `add_page`, `add_column`,
   `add_command_panel`, `add_button`, `add_submenu`, `bind_handler` (with `stub=true` for the empty
   procedure), `move_element`, `remove_element`. Pass `dryRun=true` on any write to see the change
   before it happens.
4. `operation=inspect_layout` for duplicate names, dangling page, attribute, action and anchor
   references, unbound handlers and geometry warnings. Read `coverage` with the findings: a result
   with no findings and partial coverage is not a validated whole form.
5. The module is a module: `read_method_source` and `write_module_source` at
   `<object>/Forms/<form>/Module.bsl`. A write there leaves the layout entry untouched. Use
   `handlerChanges=refuse` when the write must not take away a procedure the layout still binds.
6. `diagnostics operation=validate_for_export`, then `infobase_admin operation=update_database`. The
   write updated the project and marked the owner; it did not touch the infobase. EDT resolves no
   reference in an ordinary form's module, so project diagnostics say nothing about it - the
   platform is what checks it, at the update.

Never hand-write the `Form.oform` container. On a project holding ordinary forms,
`code_search operation=call_hierarchy` and `operation=object_references`, and
`diagnostics operation=get_project_errors`, answer without their modules and say so in a coverage
line.

## Debug a running application

1. `launch_debugger action=launch` for a client launch, or attach to a debug server when the code
   runs in a background job, an HTTP service or a server call.
2. `action=add_breakpoint` on a line that actually executes in the path you are exercising. A
   breakpoint on a declaration or an unreachable branch simply never hits.
3. `action=wait_for_break` to block until it hits.
4. Inspect the stack and variables, `action=evaluate` for expressions, step, then `action=resume`.
5. `action=terminate` when finished.

## Run unit tests

1. `validate_for_export` - the runner updates the infobase before launching by default, and that
   update is what a broken configuration breaks.
2. `yaxunit_tests mode=run` with filters narrow enough to be quick. Add
   `installYaxunit=true` when the engine may be absent: it also lowers and confirms the engine's safe
   mode and unsafe-action protection before running. Use `yaxunitUnsafeMode=false` only when those
   flags are deliberately managed by hand.
3. `mode=debug` when a test fails and you need breakpoints inside it.

## Run a check in the client without a person at it

For what YAxUnit and Vanessa do not cover: an external data processor opens in a client started by a
launch, reads its task from the `/C` startup string and writes its answer to a file.

1. `external_object_workshop operation=create kind=ExternalDataProcessor parentProjectName=<configuration>`.
   The parent needs an application with an infobase; without one the launch cannot build the processor.
2. `edit_metadata operation=create_form ownerFqn=ExternalDataProcessor.<name>` - the first form becomes the
   processor's `defaultForm`, which `/Execute` opens. Then `edit_metadata operation=add_form_event_handler
   event=OnOpen`: a procedure named `ПриОткрытии` in the module is not called until the form event names it.
3. `write_module_source` for the form module. `ПриОткрытии` (`OnOpen`) attaches an idle handler
   (`ПодключитьОбработчикОжидания`); the handler reads `ПараметрЗапуска` (`LaunchParameter`, the `/C` string,
   for example `scenario=<file>;result=<file>`), calls a `&НаСервереБезКонтекста` procedure and ends the
   session with `ЗавершитьРаботуСистемы(Ложь)`. The server procedure writes the answer to `<result>.tmp` and
   renames it with `ПереместитьФайл`, so the result file is either whole or absent; each check catches its
   own error and puts it into the answer.
4. `launch_debugger action=launch` with `externalObjectProject`, `externalObjectName`,
   `enableExternalObjectDump=true` and `startupOption=scenario=<file>;result=<file>`. The client receives
   `/Execute <processor>.epf` and `/C` with that string, unquoted on its command line - use paths without
   spaces.
5. Wait for the result file, not for the process: the client ends by itself after the file is written.

The platform refuses a method called on a `Новый` expression - `Новый Запрос(Текст).Выполнить()` is
"Неопознанный оператор" when the client compiles the form - while EDT validation reports nothing. Create
the object on its own line. A compile error shows up as a dialog in the client, and no result file appears.

With `updateBeforeLaunch=false` and an infobase out of sync with the project, EDT asks whether to update
before launching, and the launch call waits for that question. `project_admin operation=answer_dialog`
answers it from a second call; the default `updateBeforeLaunch=true` runs the update before the
launch instead.

## Update the infobase

1. `validate_for_export`. Findings block the update: fix, do not force.
2. `infobase_admin operation=sync_control syncOperation=status` to see whether the next update will
   be incremental or full, and why.
3. When it is not clear whether the restructure would delete data, `infobase_admin
   operation=inspect_database_sync` answers that before the call: `pendingDataLoss` names what an
   update would drop, and `nextStep` says what to do about it. See `expected-behavior.md` - only the
   user decides to carry a deletion through.
4. `infobase_admin operation=update_database`.

## Audit security

`security_audit` covers role rights, RLS violations and sensitive data. All three are read-only.
Treat their output as findings to verify, not as a verdict: a role that looks over-permissive may
be intentional, and a match on a field name is not proof that the field holds personal data.
