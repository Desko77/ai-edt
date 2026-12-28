<div align="center">

[Русский](README.md) · [English](README.en.md)

<img src="docs/assets/readme/ai-edt-hero-agentic.svg" alt="AI-EDT - agentic development for 1C:EDT: an AI agent reaches the project and configuration through an MCP server" width="100%">

[![Build](https://img.shields.io/github/actions/workflow/status/Desko77/ai-edt/build.yml?branch=main&style=flat-square&label=build)](https://github.com/Desko77/ai-edt/actions/workflows/build.yml)
[![Release](https://img.shields.io/badge/release-v1.5.0-58a6ff?style=flat-square)](https://github.com/Desko77/ai-edt/releases/tag/v1.5.0)
[![Update site](https://img.shields.io/website?url=https%3A%2F%2Fdesko77.github.io%2Fai-edt%2F&style=flat-square&label=update%20site&up_message=online&down_message=offline)](https://desko77.github.io/ai-edt/)
[![Telegram](https://img.shields.io/badge/Telegram-chat-26a5e4?style=flat-square&logo=telegram&logoColor=white)](https://t.me/AI_EDT_1c)

[![1C:EDT](https://img.shields.io/badge/1C%3AEDT-2026.2_%7C_2026.1-58a6ff?style=flat-square)](#-1-requirements)
[![Java](https://img.shields.io/badge/Java-25_%7C_17-f2cc60?style=flat-square)](#-1-requirements)
[![MCP](https://img.shields.io/badge/MCP-Streamable_HTTP-a371f7?style=flat-square)](#-how-it-works)
[![License](https://img.shields.io/badge/license-AGPL--3.0--or--later-7ee787?style=flat-square)](LICENSE)

**Give an AI assistant structured access to a 1C project through the services of a live EDT instance.**

[Quick start](#-quick-start) · [Capabilities](#-what-you-can-do) · [Architecture](#-how-it-works) · [Contributing](#-contributing)

</div>

---

AI-EDT is an MCP server implemented as a plugin running **inside a live 1C:EDT instance**. It lets Claude, Cursor, GitHub Copilot and other MCP clients inspect and edit metadata and BSL, navigate semantic references, control the debugger, validate projects and work with a configured infobase.

Instead of treating an EDT workspace as a directory of XML and BSL files, an assistant can use EDT's own semantic model, indexes, validators and debug services.

### New in 1.5.0 (2026-12-29)

**Update the plugin from EDT or through MCP.** In **EDT Preferences > AI-EDT > Workbench > Updates**, use **Check for Updates** to check and **Update Now** to install. Background checks are on by default and contact `https://desko77.github.io/ai-edt/` at a 24-hour interval. If you turned background checks off in preferences, they stay off. The plugin installs the offered version only after confirmation.

The canonical MCP route is `project_admin operation=self_upkeep`. `action=status` returns the last known state without network access. `action=check` checks the saved site when the address is accepted and the update state permits a check. It ignores the background switch and waits up to 60 seconds for a response.

`action=install` requires `confirm=true` and the exact `version=<offeredVersion>`. It starts the installation in the background. Use `action=status` to read the outcome.

For a local Tycho repository, `check_local` creates a single-use offer. The synchronous `install_local` action requires `confirm=true` and the exact `source`, `version` and `offerId`. EDT restarts by default after installation through MCP. With `restart=false`, the new version stays in the profile and the running code remains active until the next EDT start.

- **Metadata search and details.** `semantic_metadata_search` finds objects and nested elements by name and synonym. Words can appear in any order; separate alternatives with `|`. `get_metadata_details` returns the full record for a nested element. For nested addresses, `ai_context` and `insights operation=object_summary` reject the request and point callers to `get_metadata_details`.
- **Writes and long-running calls.** `write_module_source` compares BSL problems before and after the write in the changed file only (`validateAfterWrite=true` by default, scope `isolatedModuleBsl`). `operationId` protects supported writes from duplicate execution. Poll a long-running operation with status `Pending` using its `runKey`. `edit_form` and `edit_metadata` wait up to 60 seconds for the write to start on the UI thread and return `uiBusy` if it does not start.
- **Extension cleanup.** `extension_workshop operation=preview_cleanup` shows the plan without writing. `apply_cleanup` requires a matching `expectedPlanDigest`. Before the first deletion, it creates a restore point and returns `pointId`. The restore point covers project files only, not the infobase.
- **Renaming and deleting nested elements.** `rename_metadata_object` accepts `Attribute`, `TabularSection`, `Dimension`, `Resource`, `Form`, `Template` and `Command` addresses. `delete_metadata_object` accepts nested `Form`, `Template` and `Command` addresses. With `dryRun=true`, both operations return a preview even with `confirm=true`. A rename without `confirm=true` also leaves the project unchanged.
- **Subscriptions, methods and presets.** `subscription_handlers` finds event subscription handlers. `read_method_source` with `methodBatch` returns method annotations and comments. `AIEDT_TOOL_PRESET=<id>` selects a preset for one EDT session without editing saved preferences. Accepted values are `ALL_TOOLS`, `CANONICAL`, `READ_ONLY`, `EDITING`, `DEBUG_AND_TEST` and `CODE_REVIEW`.
- **Fixes.** The server rejects unrecognized boolean argument values. Export verifies that output was written and stops before starting if it cannot read the initial destination state. Configuration data in affected tool responses cannot become Markdown markup.

**The skill has been updated.** The [AI-EDT skill](skills/ai-edt) covers plugin updates, nested metadata addresses, extension cleanup and polling long-running writes. [Full list of 1.5.0 changes](CHANGELOG.md#150---2026-12-29) (in Russian).

### New in 1.4.0

**Borrowing a form's resources.** An extension form refers to common pictures, style items, palette colours, settings storages, commands and document journals. The new operation `extension_workshop operation=borrow_form_resources` borrows each of them as a separate object, never by cascade, and `preview_borrow` shows the list before anything is written.

- **`write_module_source`:** `dryRun` answers the exact line diff, every write answers `revisionDigest`, and `expectedRevisionDigest` protects the next edit from a stale module text. The `copyMethods` mode moves up to 20 methods from another module.
- **`diagnostics`:** the operation `model_availability` tells whether EDT's model is free and who holds it, without queueing behind the holder.
- **`update_database`:** the argument `bypassedCheckIds` lets through the findings of the pre-update scan that your task did not cause; the answer lists them in `bypassedFindings`.
- **Call arguments:** an argument name a tool does not accept is refused before a writing tool runs and listed in `ignoredArguments` by a reading one; an invalid numeric value is a refusal, not a default.
- **`get_form_screenshot`:** works on Windows without EDT startup flags - it copies the visible form designer from the screen.
- **`dcs_workshop`:** settings are written into the variant named by `variantName`; with several variants a call without the name is refused with the `settingsVariantRequired` tag.
- **Fixed:** a call's wait is capped at 570 seconds and no longer ends as a broken exchange, and a regular expression search cannot stall on one module. `check_release_fitness` compares the UUIDs of adopted objects, and `form-handler-no-event` is no longer reported for the command handlers of an extension form.

**The skill is updated.** `skills/ai-edt` describes borrowing a form's resources, `revisionDigest` and `copyMethods`, `model_availability`, `bypassedCheckIds`, choosing a DCS settings variant and the screenshot modes. See the [changelog](CHANGELOG.md).

> [!IMPORTANT]
> The current line runs on **1C:EDT 2026.2** and **2026.1**. It is built against 2026.1, so one artifact installs on both. The plugin runs wherever EDT runs; only the build and installation scripts documented below assume Windows.
>
> For a first installation, open **Help > Install New Software**. Enter `https://desko77.github.io/ai-edt/` or choose **Archive** and select `AI-EDT-update-site.zip` from the [v1.5.0 release](https://github.com/Desko77/ai-edt/releases/tag/v1.5.0). See [3. Install into EDT](#-3-install-into-edt) for details.

## 🎯 Why AI-EDT

A text-only assistant can search files, but it cannot reliably answer questions that depend on the IDE model:

- Which metadata object does this reference resolve to?
- Which forms, roles and subsystems depend on a catalog?
- What type did EDT infer at this BSL position?
- Why is the project validator rejecting this object?
- What is happening in a suspended 1C debug session?
- Can a metadata change be applied without hand-editing EDT XML?
- Will this query compile against this particular configuration - do those tables and fields exist in it?
- What does EDT's own validator make of the new code, rather than a text linter standing outside it?
- Will this form open for a user, or fall apart when the configuration reaches the infobase?
- Will this composition schema assemble into a report that works, rather than one that merely exists as a file?

AI-EDT exposes those operations as purpose-built MCP tools - the same services the IDE itself runs on. The assistant does not only write BSL, a query, a form, a composition schema or a metadata object: it checks the result against EDT's validators straight away, so a mistake surfaces on the spot instead of the first time an infobase loads the configuration. Less guessing, fewer brittle text edits, and the whole job stays inside the model the developer sees in the IDE.

## ⚡ What you can do

| Workflow | What the assistant can do |
|---|---|
| 🔍 **Explore code and metadata** | Search BSL, resolve symbols, find semantic references, inspect call hierarchies, list modules and read object structure. |
| 🏗️ **Create and edit metadata** | Build catalogs, documents, registers, forms, roles, commands, services and other objects through `edit_metadata`, with preview and batch operations. |
| 🐞 **Debug BSL** | Start or attach a debug session, set line and exception breakpoints, inspect variables, evaluate expressions, step and collect profiling data. |
| 🩺 **Diagnose a configuration** | Read EDT problems, revalidate objects, inspect dependency graphs, detect query anti-patterns and estimate change impact. |
| 🧱 **Build complex artifacts** | Work with DCS, MXL, XDTO, extensions, external objects and external data sources through dedicated workshops. |
| 🧪 **Test and inspect data** | Run or debug YAxUnit tests, execute Vanessa Automation scenarios and inspect runtime state through a suspended debug session. |
| 🛡️ **Review security boundaries** | Audit roles and RLS, scan source and metadata for potentially sensitive data, and disable write-capable tools with presets. |
| 📦 **Take delivery as one file** | Import a configuration or an extension from `.cf` and `.cfe` straight into a project - the last errand that used to mean opening Configurator. An extension is imported against the named project of its base configuration (`baseProjectName`). |
| 🔀 **Update a configuration on support** | Compare the project with a new delivery and their common ancestor, decide per object or per method, and apply the update keeping local changes. Read the vendor support registry and record object modes to a file before merging. |
| 🧯 **Check an extension before an update** | Get the extension objects that stop applying after a new delivery, with the reason for each: a changed signature on an intercepted method, a target that is gone, a borrowed object that no longer matches. |
| 👀 **See what the agent did** | Open the call history from the status bar: what ran, with which arguments, and what came back. |
| 🧪 **Run a data processor under the debugger** | Open an external data processor or report in the client that starts under the debugger, so its code runs with the breakpoints already set. |
| 🔔 **See that the IDE is waiting for an answer** | Read the modal dialog holding a call - title, message and buttons - and press a named one instead of waiting for a person at the keyboard. |
| 🔎 **Ask what an update would face** | Learn before starting whether the infobase needs an update and of which kind: `update_database` with `dryRun=true` answers with the update state and starts nothing. Readiness and the export validation are not run this way - the answer names them in `notCheckedInDryRun`. |
| 🧷 **Connect an existing infobase** | Add a file infobase by path or a server one by connection string to EDT's list and bind it to the project in one call - with the infobase user and password, without the access prompt: `infobase_admin operation=register_infobase`. |
| 📤 **Take an object from the infobase, not the project** | Export a form or an object of the infobase configuration to Designer XML (`config_io operation=export_infobase_objects`) - for example, to compare with the project what was edited in Designer. |
| 🧰 **Get incremental updates back** | Rebuild the stored dump-info file with Designer's own dump (`sync_control operation=rebuild_dump_info`) when `update_database` refuses a foreign file format, and mark synchronized an infobase binding that has no baseline yet (`mark_synchronized`). An incremental `update_database` is refused while the stored copy describes another infobase or one a `.dt` load replaced; `verifyInfobaseContent=true` compares the copy with the infobase itself before the update. |
| 💾 **Back the infobase up to one file and load it back** | Dump the whole infobase into a `.dt` (`infobase_admin operation=export_database_snapshot`; a file already standing at the path is refused, not replaced) and load it back (`restore_database_snapshot`; a copy of what the infobase holds now is written first - `backupTo`, derived beside the file when omitted - and the load does not start without it; the load replaces everything the infobase holds). Both operations hold the infobase monopoly for the run: a `busy` refusal names the holders in an `infobaseHolders` block when the server sees them, and past `timeoutSeconds` the answer is `Pending` with a `runKey`. |
| 🔁 **Take the infobase's changes into the project** | Pull the changes made in the infobase into the project - the direction opposite to `update_database`: `infobase_admin operation=sync_control` with `syncOperation=retrieve_database_changes`. A project carrying changes of its own is refused until `replaceLocal=true` is passed; a thick client this EDT launched is refused before the pull by its launch name (`heldBy`); after a successful pull `markSynchronized=true` rewrites the synchronization baseline. |
| 🖨️ **Check a print form before printing** | Learn from the template model whether the print area fits the page width and by what margin: `mxl_workshop operation=check_print_width`, no platform run. |
| 🎬 **Check an action in a running 1C** | Open a list, go to a row, press a button and get a screen capture with the test client's window after the action: `vanessa` with the list arguments. |
| 🤝 **Ask 1C:Naparnik** | Put a question to Naparnik from the agent (`naparnik operation=ask`) with the bridge on; by default Naparnik gets read-only tools, including search over the platform documentation and ITS in the service's knowledge base. |
| 📜 **See what happened in the base** | Read a file infobase's event log - logins, postings, configuration updates, platform errors - filtered by time, event, user and severity. `excludeEvents` removes exact event names and prefix masks (`_$Transaction$_*`) before `limit` is applied. |
| 🧭 **Tell running EDTs apart** | The server names the workspace it runs in, and `self_status` lists the live instances on the machine with their ports and open projects. |
| 🛑 **Keep data through an update** | Learn before an infobase update which tables would lose data to a removed object or part of one: `update_database` refuses with a `dataLossTables` list and does not take the infobase until the loss is accepted explicitly (`acceptDataLoss=true`). |
| ↩️ **Put a file or the project back after a merge** | See a file's changes against a commit, method by method for a module (`git operation=show_file_changes`), write a file back from a commit with the line endings `git checkout` would give it (`revert_file`), and put the project files back to the point recorded before a merge with a delivery (`restore_merge_point`). |
| 📥 **Export the configuration from the infobase** | Export the infobase configuration or an extension to `.cf` and `.cfe` (`config_io operation=export_database_configuration`, `export_database_extension`); an occupied path and an infobase that differs from the project are refused without explicit leave. |
| 🗂️ **See EDT's infobase list** | Get the infobases from EDT's list with their groups, the connection string with passwords masked, the platform version and the bound projects: `infobase_admin operation=list_registered_infobases`. |
| 🎨 **Set a form's conditional appearance** | Add, read and remove the conditional appearance rules of a managed form: `edit_metadata` `add_form_appearance_rule`, `list_form_appearance_rules`, `remove_form_appearance_rule`. |
| ⏸️ **Pause a debug thread** | Suspend one thread or the whole session (`launch_debugger action=pause_thread`), disable a breakpoint without removing it (`set_breakpoint_state`) and replace a module's breakpoint set in one call (`add_breakpoint` with `replaceModuleSet`). |
| 🏷️ **Put tags on objects** | Create, change and delete a tag, assign it to an object and take it off: `tag_admin` with the operations `create_tag`, `update_tag`, `delete_tag`, `assign_tag`, `unassign_tag`. |
| 🚫 **Take commands out of a form interface** | Exclude named commands from a form's command interface and read the excluded list: `edit_metadata operation=set_excluded_commands`, `get_form_structure` with the `excludedCommands` field. |
| ↕️ **Edit template rows and columns** | Insert, delete and copy rows and columns of a spreadsheet template, with merges, named areas, drawings and their data sources recalculated: `mxl_workshop` with `insert_rows`, `delete_rows`, `copy_rows`, `insert_columns`, `delete_columns`, `copy_columns`. |
| **Apply a batch of MXL template changes** | Set text, parameters, merges, formatting and named areas in one template with one `mxl_workshop operation=apply_changes` call. |
| **Compare diagnostics with a baseline** | Save project diagnostics (`diagnostics operation=save_baseline`), return only new findings (`get_project_errors sinceBaseline=true`) and the number resolved (`resolvedSinceBaseline`), and remove the saved baseline (`clear_baseline`). |
| **Find calls specified as strings** | Obtain edges for `NotifyDescription`, `AttachIdleHandler` and supported background-call dispatchers: `dependency_graph level=modules` distinguishes `resolution=model` from `resolution=name`, with `sites` and the full `count` for name-resolved edges. |
| **Change part of a composite type** | Add or remove named types without resubmitting the whole composition: `edit_metadata operation=set_object_type listMode=add` or `remove`; `replace` replaces the entire composition. |
| **Reconcile requested tests with the report** | `yaxunit_tests` reconciles the `modules` and `tests` filters with the current run's report, returns the test count and reports missing names as a discrepancy. |
| **Edit ordinary forms** | Read and edit ordinary (non-managed) forms in `Form.oform` through `ordinary_forms`: layout, elements, pages, columns, command panels, appearance and handlers, form creation from an owner and import from the infobase. `inspect_layout` returns structural findings and check coverage; `audit` enumerates the project's ordinary forms. The tool is included in the main feature. [Description and arguments](docs/ordinary-forms.md). |

The server exposes more than one hundred operations. Related actions are grouped behind facades such as `code_search`, `edit_metadata`, `launch_debugger`, `diagnostics`, `insights` and `security_audit`, so an MCP client sees a compact tool surface instead of a long list of near-duplicates.

### 🧮 Metadata, queries and forms - where a text-only assistant breaks most often

**Metadata is created from a description, not by editing XML.** Telling the assistant what you need is enough: a catalog with these attributes, a document with these register records, a list form for it. The assistant turns that into a plan of `edit_metadata` operations and runs it as one batch instead of a dozen scattered calls. Any step can be run with `dryRun=true` first and reports exactly what it would touch; deletions and other destructive operations take a separate confirmation. Changes go through the EDT model rather than through the text of an `.mdo`, and the objects are revalidated right after they are applied, so a mistake shows up on the spot instead of when an infobase first loads the configuration.

**Input by string is configured when an object is created.** `create_object` assigns `inputByString=Code,Description` to new catalogs and `Number` to documents. `properties.inputByString` overrides the list with comma-separated field names; an empty list or an unresolved field refuses creation. An object command without `group` receives `FormCommandBarImportant`; a web-service operation without `returningValueType` receives `xs:string`.

**Existing object presentations are updated per language.** `edit_metadata operation=set_object_property` writes object, list and register-record presentations: plain text in `propertyValue` updates the configuration's default language, while a JSON language map replaces all translations. `dryRun=true` returns the resulting map without writing it.

**Edit ordinary forms in EDT.** Open `Form.oform`: the form has two tabs, `Форма` (Form) and `Модуль` (Module). On the `Форма` tab find elements by name or caption, add a Label, Field or Button to a chosen page, and enter exact coordinates and dimensions or edit supported edge anchors in the inspector. Undo and Redo on this tab use the shared draft. The canvas shows the base geometry without running the 1C client.

**The form module is edited in the same window.** On the `Модуль` tab edit the BSL with coloring, line numbers and search. On a conflict with an outside change the file is not overwritten and the draft stays until you discard it. [Details](docs/ordinary-forms.md#editor-in-edt).

**Read a large module by line ranges.** `read_module_source` takes `projectName`, `modulePath`, `startLine` and `endLine` (inclusive, 1-based), returning at most 5000 lines per call. `read_method_source` takes `projectName`, `modulePath`, `methodName` and optional `includeDoc`. For exploration, obtain `get_module_structure` first, then read the method you need.

**Module text source priority.** `read_module_source` and `read_method_source` select a matching `IModuleSourceProvider`, then an editor buffer with unsaved changes, then the physical file. A provider has priority even when the file exists and its editor has unsaved changes. An answer from an editor buffer carries an `Unsaved` note. `write_module_source` and `diff_module` use the physical file when it exists, otherwise the provider; the reader note for an address with both a provider and a file names the physical write and comparison target. Writing a file with unsaved editor changes is refused: save or revert them first. The physical editor buffer is read through the platform's file buffer manager without accessing a window or the display thread.

**A query is checked before anyone runs it.** `validate_query` parses the text in the context of the project and returns syntax and semantic errors with line numbers, with a separate mode for DCS queries. Alongside them comes a list of hints for the usual slips: SQL keywords instead of the 1C query language, `УБЫВАНИЕ` where `УБЫВ` belongs. The assistant does not have to start the configuration to find out that a query will not compile.

**And what that query returns, too.** With `describeResult=true` the same tool reports the columns of each result and their types, taken from EDT's query-wizard model rather than read off the text. A package is worked through whole: temporary tables are not passed off as results, but they keep their position in `ВыполнитьПакет()`, so the indexes match the real ones. A type that cannot be determined is left out entirely - a confident wrong answer would cost more than an honest gap. The assistant stops guessing column names, and a whole class of errors that otherwise survives until run time goes with them.

**Every query of a module in one call.** `validate_module_queries` takes a module address and an optional method name, reads one snapshot of the source, and checks each statically recoverable query text independently - through the same path a single `validate_query` takes - reporting each query's place in the module. The verdicts are kept apart: `valid`, `invalid` and `notChecked`; a query built dynamically in code gets a reason instead of silence, and an empty scan says outright that nothing was checked instead of passing as a successful validation.

**Removing a method: preview first, token second.** `remove_method` names the exact span that would leave (the method with its description and `&` directives, nothing else) and issues a snapshot token. Applying demands that same token: any edit to the module between preview and apply is a refusal with the source untouched, an ambiguous name is a refusal rather than a guess, and the write itself runs under every guard `write_module_source` holds.

**A form is built by the EDT generator, not by the assistant.** Describing the form you need is enough: `create_form` takes a purpose - object form, list form, choice form, Russian synonyms accepted - and the form is produced by the same generator the IDE wizard uses, with a main attribute and a working layout. When the generator does not deliver, `create_form` refuses and creates no form, and `layout=empty` creates an empty form without the generator. From there it is refined piece by piece: attributes and columns, fields, dynamic list tables, commands, event handlers, parameters, the command interface, functional options. The result is read back through `get_form_structure` - which also reports the composition settings of every dynamic list on the form: order, filter, groupings and conditional appearance - and looked at through `get_form_screenshot` - in the editor, and through `vanessa` with `formToOpen` in a running 1C as well, where a scenario opens the form and saves a frame of the test client's top window, which the add-in draws into the file whatever covers it - while `validate_for_export` catches the form defects that pass EDT validation and only surface when the infobase loads the configuration; `update_database` runs that same scan itself and refuses on a finding rather than letting the platform meet it.

## 🔄 A typical agent loop

```mermaid
flowchart TD
    Q["Developer describes a task"] --> S["AI explores the EDT model:<br/>code, metadata, dependencies"]
    S --> P["Previews the proposed change"]
    P --> E["Edits BSL or metadata"]
    E --> V["Runs EDT validation and tests"]
    V --> D{"Problem found?"}
    D -- Yes --> B["Debugs the 1C session"]
    B --> E
    D -- No --> R["Returns the verified result"]
```

## 🧩 How it works

```mermaid
flowchart TD
    subgraph Client["MCP client"]
        AI["Claude · Cursor · Copilot · Cline"]
    end
    subgraph Plugin["AI-EDT plugin · inside the EDT process"]
        direction LR
        HTTP["MCP endpoint<br/>Streamable HTTP + SSE"] --> GATE["Tool policy<br/>presets and permissions"] --> TOOLS["Facades<br/>and workshops"]
    end
    subgraph EDT["1C:EDT services"]
        direction LR
        BM["Semantic model"]
        AST["BSL parser"]
        CHECKS["Validation"]
        DEBUG["Debugger"]
    end
    subgraph Runtime["1C:Enterprise"]
        APP["Client · server · jobs · tests"]
    end
    AI <-->|"JSON-RPC · localhost:12250"| HTTP
    TOOLS --> BM
    TOOLS --> AST
    TOOLS --> CHECKS
    TOOLS --> DEBUG
    DEBUG <--> APP
```

The endpoint defaults to `http://localhost:12250/mcp`. The plugin is not a standalone headless server: EDT must be running and the target project must be loaded. This is what gives tools access to resolved references, inferred types, current validation markers and live debug state.

Another EDT bundle can add tools and modules to the plugin: an `IMcpTool` service becomes a callable tool (the service property `ru.aiedt.mcp.tool.writes` says whether it writes; the Read-only, Code Review and Debug & Test presets switch a writing one off together with the plugin's own writers, and a tool without the property counts as a writer), and an `IModuleSourceProvider` service supplies modules that have an address but no file - `read_module_source`, `write_module_source`, `get_module_structure`, `read_method_source`, `list_modules` and `text_search` work with them by address, and the answers built from the BSL index end with such a provider's coverage line. The plugin exports the packages `ru.aiedt.mcp.server.support.modules`, `toolkit` and `wire` for this.

## 🚀 Quick start

### 📋 1. Requirements

- 1C:EDT
  - **2026.2**
  - **2026.1**
- Java / JDK
  - **25** - for 1C:EDT 2026.2
  - **17** - for 1C:EDT 2026.1
- Maven **3.9+** to build from source
- An MCP-compatible client
- Any OS that runs 1C:EDT. The plugin is built and fully tested on Linux in CI. Windows is needed only by the helper scripts `build.cmd` and `scripts/edt-selfupdate.ps1`, and the install commands below are written for PowerShell; installing through the p2 director itself is OS-independent

Optional features require YAxUnit, Vanessa Automation or an Attach debug configuration; see [Optional integrations](#-optional-integrations).

### 🔨 2. Build

From the repository root:

```cmd
build.cmd [EDT_INSTALL_DIR]
```

Alternatively, build the Maven reactor directly:

```cmd
cd mcp
mvn clean verify
```

The generated P2 repository is:

```text
mcp/repositories/ru.aiedt.mcp.server.repository/target/repository
```

### 📦 3. Install into EDT

If the **Workbench** tab in AI-EDT preferences has **Check for Updates** and **Update Now** buttons, select them in that order. Confirm the offered version. EDT offers to restart after installation. For a first installation or to update a version without these buttons, use one of the methods below.

#### 🤖 Just ask your agent to install the plugin

**Installation comes down to one message to an agent: it installs the plugin itself, without a single click.** You need an AI agent with shell access on the machine where EDT is installed.

Hand it this prompt:

```text
Install the AI-EDT plugin into my 1C:EDT.

Recipe: https://github.com/Desko77/ai-edt/blob/main/docs/agent-install.md
Read it in full and follow it.

Install from the update site https://desko77.github.io/ai-edt/ using the Equinox p2
director (1cedtc.exe in the EDT installation directory). Do not use the
"Install New Software" wizard.
This is a first installation, so do not pass -uninstallIU.

Before installing, close the running EDT session and record its command line.
Switch on the plugin server's auto-start in the workspace preferences as the recipe
says: without it the server opens no port after installation. Afterwards start
EDT on the same workspace and wait for the health endpoint to answer status: ok.

Then install the skill from the repository's skills/ai-edt folder for yourself -
without it you drive the server blind. The procedure is in skills/README.md.

Then connect the client you are running in to the server: its configuration
fragment is in docs/clients.md of the same repository. Tell me when a new
session has to be started, and make get_edt_version the first call in it.

Never force-kill anything. If EDT will not close on its own, stop and tell me.
```

If the plugin is already installed and you are updating it, replace the first-installation sentence with: `The plugin is already installed, update it in a single director request with -uninstallIU and -installIU.`

The full recipe, including the rules the agent has to respect around a running IDE, is in [docs/agent-install.md](docs/agent-install.md).

#### 🖱️ Through the EDT user interface

Both manual routes - the wizard and the command line - install the same feature from the same update site, so building the plugin yourself is optional:

```text
https://desko77.github.io/ai-edt/
```

EDT takes that address the same way it takes a local archive.

**Step 1.** Start EDT and open **Install New Software** from the **Help** menu.

![Installation starts from the Help menu.](docs/assets/screenshots/install-menu.png)

**Step 2.** Press **Add** next to the **Work with** field.

![The installer opens with no repository selected.](docs/assets/screenshots/install-available-software.png)

**Step 3.** In the **Add Repository** dialog tell EDT where to take the plugin from. Any of these works:

- the **Location** field and the update site `https://desko77.github.io/ai-edt/`;
- the same field and the address of the p2 repository inside the v1.5.0 release archive:

  ```text
  jar:https://github.com/Desko77/ai-edt/releases/download/v1.5.0/AI-EDT-update-site.zip!/
  ```

  Include the `jar:` prefix and the trailing `!/`.
- **Archive** and the downloaded [AI-EDT-update-site.zip](https://github.com/Desko77/ai-edt/releases/download/v1.5.0/AI-EDT-update-site.zip).
- **Archive** and the file `mcp/repositories/ru.aiedt.mcp.server.repository/target/AI-EDT-<version>.zip` from a local build.
- **Local** and the folder `mcp/repositories/ru.aiedt.mcp.server.repository/target/repository`.

The repository name is arbitrary, for example `AI-EDT`.

![Select the archive or the repository folder, then confirm.](docs/assets/screenshots/install-add-repository.png)

**Step 4.** Select the **AI-EDT** category or the **AI-EDT (1C AI tools for EDT)** feature inside it, then press **Next**. If the list appears empty, clear **Group items by category**.

![The feature appears under the AI-EDT category.](docs/assets/screenshots/install-select-feature.png)

**Step 5.** Review the install details, accept the license agreement and press **Finish**.

![The install details page lists the feature and the version being installed.](docs/assets/screenshots/install-details.png)

**Step 6.** The build is not signed, so on a first installation EDT asks for confirmation before installing unsigned content. Accept it to continue.

**Step 7.** Agree to restart EDT when the installer offers to.

![EDT offers to restart once the installation finishes.](docs/assets/screenshots/install-restart.png)

After the restart, continue with **4. Start and verify** below.

#### 🔏 Verifying a release archive

Every release carries `release-manifest.json` (name, size in bytes and SHA-256 of each archive) and `SHA256SUMS`, and GitHub issues a build attestation for the archives themselves. To check an archive downloaded for installation through **Archive**, download it and `release-manifest.json` from the same release, compare the size and hash with the manifest entry, then verify the attestation (GitHub CLI required):

```powershell
Get-FileHash -Algorithm SHA256 .\AI-EDT-update-site.zip
(Get-Item .\AI-EDT-update-site.zip).Length
gh attestation verify .\AI-EDT-update-site.zip --repo Desko77/ai-edt
```

On Linux and in Git Bash, `sha256sum -c SHA256SUMS --ignore-missing` checks the hashes of every downloaded archive. `gh attestation verify` passes only for an archive built by this repository's release workflow.

#### ⌨️ From the command line

The Equinox P2 director installs the same feature with no UI. Close the EDT session you are updating first: a running instance keeps the old plugin in memory until it restarts, so the restart is needed anyway, and a session that is itself running a provisioning operation holds the profile lock.

```powershell
& "<EDT>\1cedtc.exe" -nosplash `
  -application org.eclipse.equinox.p2.director `
  -repository "file:///C:/path/to/AI-EDT/mcp/repositories/ru.aiedt.mcp.server.repository/target/repository" `
  -uninstallIU ru.aiedt.mcp.server.feature.feature.group `
  -installIU ru.aiedt.mcp.server.feature.feature.group `
  -profileProperties org.eclipse.update.reconcile=true
```

The feature is a p2 singleton, so installing a new version over an existing one fails unless the old unit is removed in the same request. On a first installation drop the `-uninstallIU` line - there is nothing to remove yet.

For a development session, `scripts/edt-selfupdate.ps1` performs the whole cycle: graceful close, install, relaunch and health check. When the machine holds several EDT installations, `-AllInstallations` prints, with EDT closed, the table of installations it found - directory, EDT version, the plugin record each of them loads and the Java it would use - and stops there; `-Every` or `-InstallationMatch <substring of the path>` name the installations to update and print the version before and after. `-WhatIf` prints the plan and changes nothing.

#### 🎓 Install the skill while you are at it

Whichever route you took, installing the plugin is not the end of it. The plugin gives the agent the
tools; it does not say how to use them - which facade fits a job, which checks are mandatory after an
edit, what a response carrying a resume key means. That knowledge lives in the `skills/ai-edt` folder
and installs by copying it:

```powershell
Copy-Item -Recurse skills\ai-edt "$env:USERPROFILE\.claude\skills\ai-edt"
```

```bash
cp -r skills/ai-edt ~/.claude/skills/ai-edt
```

That is the per-user location for Claude Code; `.claude/skills/ai-edt` inside a project scopes the
skill to that project. If you installed from the update site and have no checkout at hand, take the
folder from a shallow clone:

```powershell
git clone --depth 1 https://github.com/Desko77/ai-edt.git "$env:TEMP\ai-edt-skill"
Copy-Item -Recurse "$env:TEMP\ai-edt-skill\skills\ai-edt" "$env:USERPROFILE\.claude\skills\ai-edt"
Remove-Item -Recurse -Force "$env:TEMP\ai-edt-skill"
```

Another agent follows its own convention: `SKILL.md` is plain Markdown with a name and a description
in the front matter, and the files under `references/` load on demand. Details in
[skills/README.md](skills/README.md).

The skill is optional. Without it an agent still works, just the expensive way - whole modules read,
files EDT owns edited by hand, a call retried that had already handed back a resume key.

### ▶️ 4. Start and verify

Open **AI-EDT** in **Window - Preferences** and check:

1. the server port, normally `12250`, and **how many consecutive ports it may take**. Ten by
   default: the server takes the first free one, so a second EDT on the same machine starts without
   anybody editing settings. Set it to 1 when the port is written into a client config and has to
   stay exactly that.
2. click **Start** to run the server now, or enable **Auto-start** and restart EDT.
3. **Plain text mode** for clients that do not support MCP resources.
4. the active tool preset.

![The General page controls transport, external tools, network security, call history, updates and the server lifecycle.](docs/assets/screenshots/preferences-general.png)

Then check the health endpoint:

```powershell
curl.exe http://localhost:12250/health
```

A ready instance returns a response with `status: ok` and `phase: ready`. If the phase is `indexing`, wait until EDT finishes loading the project.

![The status bar reports the running server: its port, the last tool call and a one-click stop or restart.](docs/assets/screenshots/status-bar.png)

![The same control opens a context menu to copy the endpoint address, restart the server or stop it.](docs/assets/screenshots/status-bar-menu.png)

### 🔗 5. Connect an AI client

The server listens on `127.0.0.1` only and answers requests without a token. **Require bearer
token** on **AI-EDT** in **Window - Preferences** turns the check on: every request then carries
`Authorization: Bearer <token>` with the token from the **Bearer token** field of the same page (it
is created at the first start of the server), and a client without it gets `401`. The examples below
carry the header; with the check off the server does not read it, and the line can be left out.

#### Claude Code

Add the server to `%USERPROFILE%\.claude.json`:

```json
{
  "mcpServers": {
    "AI-EDT": {
      "type": "http",
      "url": "http://localhost:12250/mcp",
      "headers": {"Authorization": "Bearer <token from Preferences > AI-EDT>"}
    }
  }
}
```

#### Cursor

Create `.cursor/mcp.json` in the project root and enable **Plain text mode** in AI-EDT preferences:

```json
{
  "mcpServers": {
    "AI-EDT": {
      "url": "http://localhost:12250/mcp",
      "headers": {"Authorization": "Bearer <token from Preferences > AI-EDT>"}
    }
  }
}
```

A step-by-step guide in Russian - connection, the Cursor skill and rule, sample tasks and
troubleshooting: [docs/cursor.md](docs/cursor.md).

**Install and set everything up with one prompt to the Cursor agent** - the agent recipe is
[docs/cursor-agent-setup.md](docs/cursor-agent-setup.md), with a ready prompt at its top.

#### VS Code / GitHub Copilot

Create `.vscode/mcp.json`:

The token is asked for at the first connection and kept by VS Code; it does not land in the file:

```json
{
  "inputs": [
    {"id": "ai-edt-token", "type": "promptString", "description": "AI-EDT bearer token", "password": true}
  ],
  "servers": {
    "AI-EDT": {
      "type": "http",
      "url": "http://localhost:12250/mcp",
      "headers": {"Authorization": "Bearer ${input:ai-edt-token}"}
    }
  }
}
```

Configurations for Claude Desktop, Cline and Antigravity are available in [docs/clients.md](docs/clients.md).

### 🎓 5a. Check the skill is in place

The **[skills/ai-edt](skills/ai-edt)** skill installs back at the install step, under
[Install the skill while you are at it](#-install-the-skill-while-you-are-at-it). If you skipped it,
now is the moment: the client is connected and the difference shows on the first task. In Claude
Code the skill appears in the available list as `ai-edt`.

### 💬 6. Make the first call

Ask the client to list EDT projects or report the EDT version. A successful response should contain structured project information, not “tool unavailable”.

Example prompts:

```text
List the EDT projects in the current workspace and summarize their validation state.
```

```text
Find all semantic references to Catalog.Products and group them by metadata, forms and BSL modules.
```

![One call returns the object model: attributes with their types, tabular sections and forms.](docs/assets/screenshots/metadata-details.png)

If something does not work or is unclear, ask in the [Telegram group](https://t.me/AI_EDT_1c) - the group speaks Russian.

## 🧰 Tool surface

AI-EDT uses a facade-first API. A facade accepts an operation discriminator and routes related actions through one stable entry point.

> [!TIP]
> **[Open the full tool catalog](docs/tools/README.ru.md)** (in Russian)
> Tool groups, access modes and expandable descriptions of the main facades.

| Facade | Scope |
|---|---|
| `code_search` | Text search, references, symbol resolution, call hierarchy, symbol information and content assist (including a batch of positions in one call through `positions`). |
| `edit_metadata` | Metadata, forms, commands, roles, services, templates and other model mutations. |
| `launch_debugger` | Launch/attach, breakpoints, stepping, variables, expression evaluation and profiling. |
| `diagnostics` | Project problems, check documentation, cleanup and targeted revalidation. |
| `insights` | Dependencies, metrics, anti-patterns, three-way comparison with a delivery and merging, impact analysis. |
| `security_audit` | Role rights, RLS violations and sensitive-data scanning. |
| `project_admin` / `infobase_admin` | Workspace projects, launch configurations, database updates and synchronization. |
| `config_io` | Configuration and single-artifact import and export. |
| `docs_lookup` | Platform documentation and built-in 1C object help. |
| `workspace_marks` | Tags, objects by tag, bookmarks and tasks. |
| `tag_admin` | Tags: create, change, delete, assign to an object and unassign. |
| `git` | The project's repository inside EDT: status, branches, history, a commit of named files, a switch of branch, a file's changes and its restore from a commit, a point before a merge and its deletion - through the JGit the IDE ships. The writes `commit`, `checkout`, `revert_file` and `restore_merge_point` are switched off by presets under the names `git_commit`, `git_checkout` and `git_revert_file`; `create_merge_restore_point` writes nothing into the work tree and no preset switches it off. |
| `dcs_workshop` / `mxl_workshop` / `xdto_workshop` / `external_data_source_workshop` | Programmatic builders for complex 1C artifacts. |
| `extension_workshop` / `external_object_workshop` | Extension and external report/data-processor lifecycle operations; `import_external_object` converts an `.epf` / `.erf` through the Designer of the named infobase (`applicationId`) and hands the infobase back to EDT. |
| `yaxunit_tests` | Run or debug selected YAxUnit tests and read their reports. |
| `support_registry` | Vendor support state: parent configurations and their releases, object modes, recording and restoring them. |

The built-in catalog contains 156 callable names. The **Canonical** preset publishes 53 names in `tools/list`. The other built-in names remain callable as compatibility aliases.

A facade's help is `operation=help`, one operation or argument with `topic`; `find=<words>` searches the help and names the topic to open for the whole section. The catalogue carries short descriptions; operation help expands the full conditions and arguments, with a `parameters` topic also available on constructors. For `launch_debugger`, use `action=help`.

`initialize` and `server/discover` return `instructions` pointing to the MCP resource `aiedt://guidance`. Reading it through `resources/read` with `uri=aiedt://guidance` returns routes for client launch, external-object debugging, import, query validation, export and ordinary forms. Availability is computed from the current registry and preset at read time: `hidden, callable` means a hidden but callable name, while `off` means a disabled route. The call itself makes the final decision.

A client that declares protocol revision 2026-07-28 receives successful `resources/list`, `resources/read` and `resources/templates/list` answers with `ttlMs=0` and `cacheScope=private`. Clients of older revisions get the same answers as before.

![One facade covers many operations: here code_search reports the outgoing calls of a method.](docs/assets/screenshots/call-hierarchy.png)

### Long-running operations

A call that does not finish within the wait returns `status=Pending` and a `runKey`. Re-calling with that key returns the result; the work is not restarted. `timeoutSeconds` sets the wait - 5 to 120 seconds, 25 by default.

An `edit_metadata batch` answer also carries `progress`: how many operations are done, applied and rejected, and which one is running. A batch commits each operation separately, so the ones it reports as applied are already written.

A client that declares protocol revision 2026-07-28 receives the same run as a task - `tasks/get`, `tasks/update`, `tasks/cancel`.

`tasks/cancel` turns the task `cancelled`, and its `statusMessage` says what stopping came to: the work stopped; it was told to stop and is still going and may still write; or the server only stopped waiting, because a Designer-mode process cannot be interrupted once started. Until the stopped work ends, calling the same work again answers `stillStopping: true` and no second copy starts.

Heavy calls - an infobase update, including one before a client starts, configuration export and import, a Designer run, infobase creation, project-wide scans - run at most three at a time, and once more than 92 % of EDT's heap survives a collection a new heavy call is refused before any work starts. An external client gets `503` with `Retry-After`. A `Pending` answer holds its permit until the background work ends; polling a `runKey` takes no permit.

### Withdrawing a call

A client withdraws a call it has sent with a `notifications/cancelled` notification naming its `requestId`. A withdrawal reaches only its own client: the id is matched among the calls carrying the same `MCP-Session-Id` the server hands out at the handshake. One that outruns its call takes effect when the call arrives.

Eight scans return what they found before cancellation: `find_dead_code`, `detect_query_anti_patterns`, `sensitive_data_scan`, `find_rls_violations`, `project_metrics`, `dependency_graph`, `semantic_metadata_search`, `find_references`. The `cancelled` field reports the withdrawal. Metadata search also reports `incomplete` and `stopReason`; EDT's native search does not report how many objects it examined. An empty result from a stopped scan does not establish that there are no matches.

`project_metrics` answers `partial=true` with an `unscannedModules` list; the sections whose step did not run are absent from the answer rather than zero.

The operator stops a call from the status bar. With several in flight the button and the indicator act on the oldest one running, and the strip shows `+N` for the rest.

## 🔐 Tool presets and safety

The **Tools** preference page groups tools by capability and supports these presets:

| Preset | Intended use |
|---|---|
| **Canonical** | Recommended default. Facades are listed; compatibility aliases remain callable but hidden. |
| **All Tools** | Lists every registered tool and alias. Useful for API exploration. |
| **Read-only** | Search, navigation and validation without edits, debugging or database updates. |
| **Editing** | Read and write access without debugging. |
| **Debug & Test** | Read, debug and test access without source or metadata mutation. |
| **Code Review** | Focused source and metadata analysis with no writes. |

Each tool can be **listed**, **callable-hidden** or **disabled**. Hidden tools still accept calls; disabled tools are rejected. This distinction lets the Canonical preset reduce catalog noise while restrictive presets enforce an actual boundary.

![Presets keep the MCP catalog compact and can enforce read-only or task-specific access.](docs/assets/screenshots/preferences-tools.png)

![Expanding a group shows every tool with its description and its listed, callable-hidden or disabled state.](docs/assets/screenshots/preferences-tools-detail.png)

> [!CAUTION]
> The plugin runs with the permissions of the EDT process. It can modify source, metadata and infobases. Keep the project in version control, review previews before confirming destructive operations, and do not expose the local port beyond loopback.

### Access token, page origin and interface binding

The server listens on `127.0.0.1` only; the bearer token check is turned on from the preference page.

- **The bearer token.** It is created at the first start of the server when the field on
  **AI-EDT** in **Preferences** is empty, and shown only there. The client sends it as
  `Authorization: Bearer <token>`; the comparison runs in constant time. A request without the
  right token gets `401`; the refusal names the preference page and never carries the token. The
  token is not written to the workspace log. **Generate** puts a new token into the field and
  **Apply** with an empty field creates one; a new token takes effect once it is saved to the
  preferences - until the save completes, the previous one holds.
- **Require bearer token** (`mcpAuthEnabled`, off by default) turns the check on for a server on
  `127.0.0.1`; a server bound to every interface demands the token whatever the setting holds.
- **`/health` without the token**, while the check is on, answers three fields: `status`, `phase`,
  `edt_version`. The workspace name, the running tool, heap and queue figures come only with the
  token.
- **A path the server does not serve** answers `404` with a text that names `/mcp`, the
  `Authorization: Bearer <token>` header and the preference page.
- **Page origin.** A browser request is accepted when its `Origin` header is exactly
  `http://localhost`, `http://127.0.0.1` or `http://[::1]` (with or without a port, over `http` or
  `https`) or `vscode-webview://<id>`. `http://localhost.evil.example` is turned away. A page opened
  from a file sends `Origin: null`; such a request is accepted only with **Accept browser pages
  without an origin** switched on, which it is not by default.
- **Bind to every interface.** Lifts the loopback restriction: any host that can reach this
  machine and knows the token can then read and change the sources and the infobase.

### Personal-data masking

A separate setting masks personal data on its way out of a tool, by the categories Russian federal
law 152-FZ names: taxpayer number, insurance number, payment card, passport, phone, email. Off by
default.

What it honestly is and is not:

- It is built for precision over recall. Taxpayer, insurance and card numbers are checksum-validated,
  and passport and phone require a separator, so an arbitrary numeric identifier is not mangled. The
  other side of that: it does not catch names, addresses or other personal data in free text.
- It masks a tool's own output and error text, not the JSON-RPC envelope and not image blobs: the
  shape of the response never changes, only the content of strings.
- It lowers the risk of a leak into a cloud model. It does not replace deciding what an assistant
  should be shown in the first place.

### Call history

Every tool call is recorded: what ran, with which arguments, what came back, how long it took, and who answered the agent - the tool or your signal from the status bar. A record carries `arbitratedBy` (`tool` / `signal`), `deliveryStatus` (`delivered` / `failed`) and, for a signal, `signalType` and the `signalNote` text. The **Outcome** column reads `ok, interrupted (CANCEL)` or `failed, not delivered`; in the statistics of `get_mcp_history` and `self_status` the counters `interrupted` and `undelivered` sit on top of `success` and `failure`. Open it from the AI-EDT status bar indicator, **Call history**. The window is modeless, so the agent keeps working while you read.

![The call history window: the list with its tool and failure filters, and the request and response of the selected call below it.](docs/assets/screenshots/call-history.png)

The header says how many calls are kept and at how many characters of request and response, and the label above the response pane says how much of it survived: `Response (303 of 1957 characters)`. A cut record therefore cannot be mistaken for a short answer.

Settings live in **AI-EDT** in **Window - Preferences**, section **Call history**: whether to record at all, how many calls to keep, how many characters of the request and of the response to keep. The shipped values answer "which tools ran" rather than "what exactly did they answer" - raise the character counts if you need the full response, since they are what decides what you get to see.

Depth and extent are bounded together: the buffer as a whole stays inside a memory budget, and character counts that do not fit alongside the chosen depth are scaled down proportionally. The counts actually in force are shown in the history window header, so a reduction is visible rather than silent. The shipped values come nowhere near the budget.

The whole text of a call is kept on disk beside the buffer: `get_mcp_history` with the `entryId` of a listed record returns that one call whole - full arguments and full answer, masked the same way the journal is - and the history window opens the same text when you select a record. An entry the store no longer has is refused by name rather than answered with the shortened copy. What is kept is set in the **Call history on disk** group on the preference page: whether to keep the full text (on by default), how many days to keep it (14, zero meaning until the size limit) and which folder to keep it in (empty means the plugin state location). Nothing is written there while recording is off.

A separate setting appends every call to a file in the plugin state location, so the record survives an EDT restart. Off by default. The file is size-bounded and rotates. Infobase passwords never reach it: argument values under a `password`, `token` or `secret` style key are replaced with `***` before anything is recorded. Personal data in the file is masked - that can be switched off, but it is on by default, because the file outlives the session and travels attached to a bug report.

### Other measures

- Metadata refactoring tools provide preview/confirm workflows.
- Read-only mode is the preferred preset for unfamiliar projects.
- `evaluate_expression` executes code against a live 1C session.
- Database deletion, configuration import and synchronization can be disabled independently.
- Back up an infobase before structural updates that cannot be reverted from Git.

## 🐞 Debugging client and server code

The debugger facade supports ordinary client launches and **Attach to 1C:Enterprise Debug Server** configurations. Attach is required for HTTP services, server calls, background jobs, scheduled jobs and code running in `rphost`.

The agent discovers an EDT launch configuration, attaches to the 1C debug server, sets a breakpoint and waits for a suspend event. AI-EDT then returns stable references to the thread, stack and frame so the agent can inspect variables, evaluate expressions, step through the code and resume execution.

A launch counts as running only once a live debug target is seen; otherwise the answer says what happened instead and lists the modal dialogs that opened during the launch. The `debugServerPort` argument gives a launch its own debug server port when the default one is already taken by another environment on the machine. The client that starts can open an external data processor or report right away: the environment builds an external object dump for that, so the launch checks whether dump generation is on for the external-object project and turns it on when `enableExternalObjectDump` says so. Under a preset that blocks writing (the `launch_debugger_writes` door) `enableExternalObjectDump=true` is refused before anything starts; without the argument or with `false` the launch goes ahead as before. An Attach configuration starts no client and refuses `externalObjectName` and `externalObjectProject`. Both refusals carry `nothingWasLaunchedOrUpdated`. The object receives its parameters through the `/C` startup string named by `startupOption` - written to the launch's own configuration copy, the saved one untouched; an Attach configuration and a session already running refuse it.

The client follows the configuration's run mode. A configuration whose default run mode is the ordinary application starts in the thick client: a launch configuration the launch creates is saved with the thick client, an existing one starts this launch with it, and `/RunModeOrdinaryApplication` is put among the infobase's additional launch parameters on the reference EDT holds for the session - the infobase list on disk is not written. The arguments `clientType` (`thin`, `thick`, `web`) and `runMode` (`ordinary`, `managed`) of `launch_debugger action=launch` and `infobase_admin operation=start_client` name the choice outright; `clientType=thin` on an ordinary-application configuration is refused unless `runMode=managed` comes with it. The answer says what was decided (`clientType`, `clientTypeSource`, `runMode`, `runModeSource`) and what was changed (`runModeFlagState`, `runModeFlagScope`, `infobaseAdditionalParameters`).

## 🔌 Optional integrations

| Integration | What it enables | Required setup |
|---|---|---|
| **YAxUnit** | Run and debug unit tests, filter suites and parse JUnit reports. | Install the YAxUnit extension in the target infobase. |
| **Vanessa Automation** | Execute scenario-based UI tests, waiting for the run or coming back for it by key, with cancellation and screenshots grouped by the step that failed. | Configure Vanessa separately and create the required launch setup. |
| **1C debug server** | Debug server-side BSL through Attach. | Start `ragent` with `-debug -http` and create an EDT Attach configuration. |
| **BSL Language Server** | Additional source review through `code_review`. | Configure the external JAR in AI-EDT preferences. |

The tool creates the Vanessa process suspended, assigns it to a Windows Job Object, and then resumes it. On explicit cancellation, the tool terminates the processes in that job. On EDT exit, Windows terminates them (`KILL_ON_JOB_CLOSE`). Pending and unresolved-cleanup replies carry `containment` and the recorded `containmentProof`; ordinary terminal results do not necessarily include these fields: `notYetProven` until proof is observed; `jobObjectActiveProcessesZero` only after the root exit and a zero job count; `unassignedSuspended`/`rootHandleExit` for a retained unassigned root. `cleanupRequired=true` with `retryable=true` is retried by the same key; `retryable=false` is the legacy global hold/claim failure and needs investigation. On the Windows acceptance stand, the Vanessa manager and its TestClient were observed in the same job. Explicit cancellation brought its active process count to zero. A separately launched TestClient survived both normal completion and cancellation. This verifies the tested setup, not every possible 1C launcher configuration.

One `.feature` can run under several saved TestClient profiles: `launchConfigurationName` names an EDT launch configuration with an explicit user, and `testClientProfile` names a Vanessa profile, with the scenario required to contain the literal `$$TestClientProfile$$`.

## ⚠️ Limitations

- AI-EDT depends on internal and public EDT services; a major EDT update may require a plugin update.
- The server is available only while EDT is running.
- Some semantic tools require project indexing to be complete; while it runs, such a tool refuses with the reason named.
- The endpoint listens on loopback; the bearer token check and binding to every interface are turned on from the preference page - see the safety section.
- The update site is published automatically on release. Builds made between releases install from source or from a local P2 repository.

## 🤝 Contributing

Contributions are welcome in the form of reproducible bug reports, focused feature proposals, documentation improvements and pull requests. Bugs and proposals go to [Issues](https://github.com/Desko77/ai-edt/issues/new/choose) through the Defect and Wish forms; questions and live discussion go to the [Plugin topic](https://t.me/AI_EDT_1c/23) of the Telegram group - the group speaks Russian. An agent prepares such an issue itself by the rule of the `skills/ai-edt` skill or with the `report-issue` skill of the rule collections: a draft without private data, sent only with your consent.

Start with:

- [CONTRIBUTING.md](CONTRIBUTING.md) - build process, code style and contribution rules (currently in Russian).
- [SECURITY.md](SECURITY.md) - private vulnerability reporting and the threat model (currently in Russian).
- [docs/PROVENANCE.md](docs/PROVENANCE.md) - source provenance and reimplementation history.
- [CHANGELOG.md](CHANGELOG.md) - release history and links (in Russian).

Repository layout:

```text
mcp/
├── bundles/       # OSGi plugin implementation
├── features/      # installable Eclipse feature
├── repositories/  # generated P2 repository
├── targets/       # EDT target platform
└── tests/         # plugin and contract tests

docs/              # guides, audits and release notes
scripts/           # development and update automation
```

Before opening a pull request, build the reactor and describe how the change was verified against a running EDT instance.

## 📜 Project origin

AI-EDT is an independent product that originated from [EDT-MCP](https://github.com/DitriXNew/EDT-MCP) by DitriX. The project is distributed under AGPL-3.0-or-later; retained notices and the detailed source history are documented in [LICENSE](LICENSE) and [docs/PROVENANCE.md](docs/PROVENANCE.md).

## ⚖️ License

GNU Affero General Public License v3.0 or later. See [LICENSE](LICENSE).
