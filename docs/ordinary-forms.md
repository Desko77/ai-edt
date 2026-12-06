# Ordinary forms

`ordinary_forms` reads and edits ordinary forms in an open EDT project. The form layout and its
BSL module are stored in `Form.oform`. The tool and the editor are included in the main AI-EDT feature.

## Editor in EDT

Opening `Form.oform` in EDT opens the ordinary form editor with two bottom tabs in this order: **Форма** (Form), then **Модуль** (Module). The editor shows **Форма** first. Both tabs work over one editing session shared by every editor of the file, and switching tabs keeps both drafts and writes nothing. The **Форма** tab shows an element tree, a scrollable schematic with zoom and a property table; any edit, undo, redo, save or discard in one editor refreshes the snapshot and dirty state of the others. Root and nested page selection belongs to the editor; selecting an element in the tree reveals its ancestor pages. Resource changes reconcile the view, moved files retarget the editor input, and a removed container with shared unsaved changes stays as a read-only terminal view.

- **Find an element.** Type part of its name or caption in the search box. Matches and their ancestor branches stay in the tree. Search does not change the current selection; clearing the search restores the unfiltered expansion. Select a result to reveal it on the canvas.
- **Add an element.** Choose **Add element...** to insert a Label, Field or Button. The dialog shows the destination: the selected panel, or the form when a panel is not selected. Confirm or change the page shown in the dialog. For a Field, choose one of the resolvable data paths offered by the editor or leave the field unbound. Adding a Button does not generate a handler. The new element is selected after insertion.
- **Set the base geometry.** Select the **Base geometry** row and press Enter or **Edit property...** to enter left, top, width and height in form units relative to the parent. You can also drag a selected element or resize it by dragging its lower-right corner. Neither changes its parent or page. A box whose size anchors cannot be read safely is displayed but not edited.
- **Read and change an edge anchor.** The inspector distinguishes a binding, explicit **None**, confirmed **Base geometry** and **Not read**. Change one editable edge at a time: choose the form's same edge, a supported sibling edge on the same page, or **none**, then enter the offset. Unread or unsupported anchor records cannot be changed through the inspector. The canvas does not simulate how the 1C client applies anchors when a window resizes.

The property table edits `caption`, `tooltip` and the form `Title`. On the **Форма** tab, Undo and Redo are on the toolbar and on Ctrl+Z/Ctrl+Y, and they move the shared layout history; Save writes the container. If the draft layout changes while an edit is open, reopen the edit on the refreshed layout. The editor never moves elements between pages. Use `ordinary_forms` for columns, command panels and handlers, and use the **Модуль** tab for the module.

### Module tab

The **Модуль** tab edits the BSL that the container holds in its `module` entry, next to the layout and over the same session. The tab does not create a separate module file: every real change goes into the shared session, and the single Save writes both drafts into `Form.oform`. A module-only save leaves the layout entry as it was; a layout-only save preserves the module entry with its absent or present state. Opening a form that has no module entry does not create one; an actual edit and save creates it.

- **Editing.** The text is editable while the session is not read-only and no conflict stands. A readable container whose layout version is outside 25, 26 and 27 opens read-only: any module text it holds is shown and can be searched. The text cannot be changed and Save is refused. A container that will not read also opens read-only, and the page shows only the module text that can be read, which may be none.
- **Coloring.** Directives, keywords, comments and string literals are colored from the text alone, in a palette that stays readable on the panel's light or dark background. No editor font or color preference is read or changed.
- **Line numbers and find.** The ruler numbers the lines. The find field searches case-insensitively from the selection, wraps once, and reports the line of the match or `Not found`.
- **Text undo and redo.** The tab keeps its own text history, on its toolbar and on Ctrl+Z/Ctrl+Y. It is separate from the layout history: a text undo does not undo a layout edit, and a layout undo does not undo typing. Replacing the text from outside, by the file, a discard or a refusal, drops that history.
- **Conflict.** The conflict notice stands above both tabs, and `Discard my changes` is offered on this tab too while a conflict stands. After a refused edit the page shows the session's kept draft again and reports the reason.

An outside change is never written over blindly. Before an edit, a save or a refresh the session reads the container again and compares the fresh bytes with the session's baseline. An outside change to the layout, or to a module the draft also changed, conflicts with the held draft: the editor keeps it, refuses Save and will not close until the user discards the changes deliberately; after that the editor takes the outside file, or reports it as unreadable and becomes read-only. A change outside those texts, such as another entry or a module the draft did not touch, is taken into the session by that reconciliation, and later edits and the save build on it. Save returns only after it has finished: on the UI thread it runs through the Eclipse progress service, which forks it and keeps dispatching UI events, so the UI thread never waits for a workspace rule an MCP call holds; a caller that is not the UI thread saves on its own thread without touching SWT. Cancellation stops a save before its commit point, the container write; a write already started completes. Closing uses the same contract, and no save outlives the call that made it. A save writes only the texts it changed: the entries it does not replace, including an untouched module and every opaque entry, are carried through byte for byte.

The schematic uses the system font. Styles, fonts and the layout's tab-visibility setting are not exposed by the snapshot; page strips serve navigation.

- **Pages of a panel.** A panel with more than one page the reader can tell apart offers its pages where no control lies, on any page, and never outside itself; stored coordinates are not moved. Where a tab per page fits under the left edge, the first free row takes it: the tab of the shown page is filled and framed in blue, the others are outlines. Where the tabs would be too narrow or too low to read, one cell in the largest free area steps through the pages - it shows which page is on out of how many, and each press shows the next one, so the last page stays reachable. The form's own pages stay with the **Root page** selector.
- **A panel without any room.** Where no free area can take even that cell, the panel draws nothing over its controls and keeps its caption. While that panel is selected, the inspector offers its pages in a read-only **Panel page** list. The list takes the keyboard like any other, an empty page is one of its pages, and a choice changes the view alone: nothing is written, no draft or undo record arises, and it is neither the **Root page** selector nor a property edit. The pages are also reached by selecting an element of the page in the tree.
- **Command bars.** A bar draws one shape per recorded item, in the recorded order: a button, a line for a separator, one button for a submenu that opens nothing. The kind comes from the record and from the type of the action, never from the name or the caption, so an item named like a button can be a separator. What has no room is cut off at the bar's edge. Pressing a shape only selects the bar; no 1C action and no BSL run.
- **Bound fields.** An input field shows its binding when every segment of the path is a name. A path with a segment the layout records by `uuid` leaves the field empty, the tooltip keeps that path, and the inspector shows it in **Data** as recorded, beside a **Binding** row that says whether it resolved. The editor names bindings from the layout alone and does not read the configuration for them, so a member only the configuration knows stays empty here. No binding is changed by the preview.

Elements without a rectangle remain in the tree and property table. Unread records and unsupported versions are identified in the view. Coordinates and DPI are not measured against the 1C client. The **Модуль** tab edits, colors and searches text; it is not EDT's BSL source editor, and it offers no content assist, formatting, debugging or semantic diagnostics. The headless suite drives the schematic's pointer handling on a hidden canvas; it proves no dialog, no live layout and no DPI.

## Address a form

Pass `projectName` and either `formFqn` or `modulePath`:

- `formFqn`: `Catalog.Products.Form.ItemForm`.
- `modulePath`: `Catalogs/Products/Forms/ItemForm/Module.bsl`, relative to the project's `src/`.

The module address is also accepted by `read_module_source`, `read_method_source`,
`get_module_structure`, `list_modules`, `write_module_source`, `diff_module` and
`code_search operation=text_search`. A module change updates the module entry alone: the layout
entry and every other entry of the container are carried through untouched.

`operation=help` returns the general operation catalogue, properties, events and write conditions.
`operation=help topic=<operation>` returns `operationHelp`: the canonical operation name, `kind`,
`writes`, `needsProject`, `summary`, `commonArguments` and `arguments` with types and full descriptions.
`needsProject` describes the selected operation; the help request itself needs no project and does
not execute that operation. Writing topics also return the write conditions in the root `writes`
field; the nested `operationHelp.writes` is a boolean. An omitted or blank `topic` returns the general
catalogue. Topic names ignore case and surrounding spaces; an unknown topic returns an error.

```json
{"operation": "help", "topic": "add_button"}
```

```json
{
  "operation": "layout",
  "projectName": "my-project",
  "formFqn": "Catalog.Products.Form.ItemForm"
}
```

## Operations

| Operations | Purpose |
|---|---|
| `audit` | Enumerate ordinary forms, layout versions, container entries and round-trip results; `details` lists individual forms and `limit` bounds the lists. |
| `layout` | Read the title, attributes, pages, element tree, command panels and handler bindings. |
| `inspect_layout` | Report structural findings and the coverage of the analyzed records, bindings, handlers, anchors and geometry. |
| `diff_form` | Compare the layout, module and other container entries with the Git revision. |
| `describe_owner` | Read the owner's attributes and tabular sections for form composition. |
| `create_form` | Create a form for an owner. See the arguments and defaults below. |
| `import_from_infobase` | Pull the form's container out of the project's infobase. `module` chooses where the module entry comes from (`project`, the default, or `infobase`), `applicationId` the infobase when the project has more than one. |
| `set_property` | Change an addressed form or element property. |
| `add_element`, `remove_element`, `move_element` | Insert, remove or move elements, including their parent and page assignments. |
| `add_page`, `remove_page` | Edit pages of the form or a panel. |
| `add_column`, `remove_column` | Edit table columns and their data bindings. |
| `add_command_panel`, `add_button`, `remove_button`, `add_submenu`, `add_separator`, `set_action_source` | Edit command panels, actions and their sources. |
| `bind_handler`, `unbind_handler` | Bind or unbind an event; `stub=true` adds a procedure when it is absent. |
| `help` | Read the catalog, supported properties and event names. |

## Create a form

`operation=create_form` builds the form and its layout from the owner. `describe_owner` returns the
owner's attributes and tabular sections before that.

- `ownerFqn`, `name`: the owner (`Catalog.Products`) and the name of the new form.
- `purpose`: `ItemForm` (default for an object), `ListForm` (default for a register), `ChoiceForm`,
  `FolderForm`, `RecordForm`, `RecordSetForm` or `None`.
- `synonym` defaults to the name, `title` to the synonym.
- `width` from 500 to 1000 (default 500, or 820 with two columns); `height` from 350 to 700
  (default: the content, at least 350).
- `columns`: `1`, `2` or `auto` (default `auto`: one column up to 12 header attributes, else two).
- `tabularSections`: `pages` or `below` (default `pages` from two sections, else `below`).
- `withFields` defaults to true for `ItemForm`, `FolderForm` and `RecordForm`.
- `withTables` defaults to true only for `ItemForm` with tabular sections.
- `withCommands` defaults to true except for `purpose=None`, where it defaults to false.
- `setAsDefault` defaults to false.

`edit_metadata operation=create_form formType=ORDINARY` reaches the same creator. `ORDINARY` is
matched without regard to case, after trimming surrounding whitespace. Without explicit `ORDINARY`
the existing managed-form path applies. That route
passes `projectName`, `ownerFqn`, `purpose`, `synonym`, `title`, `setAsDefault`, `dryRun` and the
name, and refuses the arguments that shape the ordinary layout (`width`, `height`, `withFields`,
`withTables`, `withCommands`, `columns`, `tabularSections`, `language`) together with `layout`,
naming `ordinary_forms create_form` as the call that reads them.

## Layout and appearance

Layout writes accept versions 25, 26 and 27. `add_element` takes `type`, `name`, optional `parent`
and `page`, and the rectangle as `left`, `top`, `right`, `bottom` or `left`, `top`, `width`, `height`.
A data-bound element also takes `data`, using a path returned by `layout`. `caption` and
`tooltip` set the new element's text. `remove_element` takes `elementName`; `cascade=true` clears
command-panel action sources that refer to the removed element. Without it, those references
refuse removal.

Element types: `Label`, `Field`, `Button`, `CheckBox`, `Group`, `Panel`, `Table`, `RadioBtn`,
`Separator`, `Image`, `SelectField`, `CommandPanel`, `TableField`, `FieldHtml`, `ListField`,
`TextDocumentField` and `Chart`.

`set_property` selects `property`; `elementName` addresses an element, and its absence addresses
the form. The property registry describes which targets accept each property:

- `title`, `caption`, `tooltip`: text in `value`, with `language` for localized text.
- `box`: the rectangle of an element, as `left`, `top`, `right`, `bottom` or as `left`, `top`,
  `width`, `height`. `size`: the form's `width` and/or `height`.
- `visible`, `enabled`, `readOnly`: `value=true` or `value=false`.
- `tabs`: the panel's page-strip setting, `value=true` or `value=false`.
- `font`: `fontFamily`, `fontSize`, `bold`, `italic`, `underline`; `value=auto` restores automatic font selection.
- `textColor`, `backColor`, `borderColor`: `value=auto`, `#RRGGBB` or a style-element index.
- `alignment`: `value=left`, `center`, `right` or `auto`.
- `format`: a format string in `value`; an empty value clears it.
- `anchor`: `edge=left|top|right|bottom`, `value=form|none|<element>.<edge>` and `offset`.
- `editFormat`: returns a named refusal without changing the layout.

```json
{
  "operation": "set_property",
  "projectName": "my-project",
  "formFqn": "Catalog.Products.Form.ItemForm",
  "elementName": "NameLabel",
  "property": "caption",
  "value": "Product name",
  "language": "en",
  "dryRun": true
}
```

## Inspect a layout

`operation=inspect_layout` takes the same `projectName` and form address as `layout`. It returns:

- `findings`: entries with `check`, `severity`, `subject` and `detail`.
- `findingCount`, `errorCount`, `warningCount`, `elementCount`: result counts.
- `coverage`: entries with `check`, `status` and `detail`. Status is `performed`, `partial` or
  `notPerformed`.
- `note`: explains how partial coverage affects the result.

The checks include duplicate names and element IDs, missing page and data-binding targets,
missing handler procedures, missing command sources, invalid rectangles, missing anchor targets
and anchor cycles. Geometry warnings compare siblings on the same page and children with their
parent; group and panel frames are excluded from overlap pairs.

Coverage identifies unknown element records, the layout version, page references, handler
procedures, data paths, column paths, anchors and geometry. Read its `detail` alongside the findings:
a result without findings covers only the checks and records named there. Inspection does not
change the form.

## Preview, write and update

With a write-enabled preset, `dryRun=true` reports the proposed change without writing it.
For `import_from_infobase`, the preview checks the form address, its entry on the owner and the
presence of the project container when `module=project`. The actual import selects the application,
exports the source form and validates the container and handler bindings.

Read-only presets allow query operations and reject write operations, including their previews,
before project resolution. The tool carries one write capability, `ordinary_forms_writes`, which is
what those presets switch off. An explicit disable of the tool also applies to queries.

A module-only write preserves the layout entry; a layout-only write preserves the module entry.
A handler operation with stub creation can explicitly change both entries. Unknown entries retain
their bytes. An unchanged container returns its original bytes; a write producing the existing text
does not change the container or its timestamp. A modified container is not byte-identical as a whole.

`handlerChanges` governs a module write that takes away a procedure the form still names. `warn`
(default) lists those procedures and lets the write through, `refuse` keeps the container as it is.

Before replacing changed text, a write compares each replaced entry with the text originally read.
If the layout or the module being replaced changed after that read, the operation refuses the
write and asks the caller to read the form again. Entries not being replaced are preserved from
the latest container read; writing the text already present does not modify the file.

`import_from_infobase` imports every exported entry; `module=project` substitutes only the module
entry with the project's module. It writes whenever the assembled container bytes differ from the
project container, including an added, changed or removed unknown entry with equal layout/module
texts. Equal whole-container bytes are a no-op.

`import_from_infobase` compares the whole project container with the bytes observed before export.
A container changed, deleted or created during export refuses the import, including an otherwise
unchanged result. The final writer repeats the byte comparison before writing. These are optimistic
checks, not an operating-system atomic compare-and-swap.

Trusted `/health` reports `ordinaryFormsRegistered` independently of tool visibility or write
permissions. A single-session self-update of a shared delivery confirms this registration after
relaunch. Without that confirmation it returns a nonzero result, including when health exposes only
unauthenticated liveness data; authenticate the runtime check separately in that case.

A write that changes a container refuses a connected text-editor buffer with unsaved changes.
The same check applies to module and layout writes, import and the final container write of
creation. Save or revert the editor before repeating the operation.

A successful write updates the project and marks the owner for a subsequent database update.
Apply the change to the infobase with `infobase_admin operation=update_database`, after
`diagnostics operation=validate_for_export`. The write response and the database update are
separate results. Read the form again with `layout` and compare container entries with `diff_form`.

An ordinary form module is outside the BSL index: `code_search operation=call_hierarchy` and
`operation=object_references`, and `diagnostics operation=get_project_errors`, answer without it and
name the number of modules they did not count. `code_search operation=text_search` scans their
text. The project diagnostics hold no model of that module either - the platform checks it when the
infobase is updated.
