# Ordinary-form editor: module and preview for AI-EDT 1.3.0

## Scope and order

1. Add an editable embedded BSL module page to the existing ordinary-form editor.
2. Improve the schematic in three bounded areas: panel pages, command bars, and bound fields.

Use the EDT managed-form editor as the interaction reference and the Configurator as a reference for the organization of ordinary-form content. Do not copy the Configurator skin or attempt to reproduce the runtime layout. No third top-level page, attributes editor, platform widget emulation, or writes to form geometry for presentation alone.

## Form and module pages

The ordinary-form editor has exactly two bottom tabs in this order: `Форма`, `Модуль`. These are the requested visible labels; other editor labels are not part of this localization change. The editor initially shows `Форма`, which retains the tree, schematic, inspector, and existing editing behavior. Switching tabs does not reopen the file, discard either draft, or write anything.

`Модуль` shows the BSL embedded in `Form.oform` and allows normal text editing, local undo/redo, line numbers and text search. Check whether a supported EDT/Xtext source-editor API can operate on this embedded document without introducing a second writer or a temporary workspace file. Use it if suitable; otherwise use a JFace text editor backed by an in-memory document. Language completion, debugging and full semantic parity with the managed-form editor are not acceptance requirements.

The module tab and form tab share the editor session. Route BSL edits through that session, not through an independent file writer or a separate save via MCP. `Ctrl+S` uses the ordinary-form editor's existing guarded save from either tab. A clean open/save produces no change; opening a form without a module must not create one. A module entry may be created by an actual edit and save. Module-only save preserves layout and other container entries; layout-only save preserves the module and its absent/present state. Preserve existing line-ending and encoding behavior; do not normalize an untouched module. In non-editable states the module can be viewed but not changed where readable. A conflict with an external edit to the module refuses to overwrite it, keeps the draft, and reports what happened. Preserve compatible external edits and the existing protections for deletion, stale saves and cancel. Do not bypass read-only or workspace write guards.

## Three preview improvements

- **Pages inside the form:** render recognized panel page captions as an identifiable strip with the active page visibly selected. Selecting a page shows its content. Keep root-page navigation distinct; tabs must not obscure the controls they navigate. Do not infer hidden or unrecognized tab settings or modify stored geometry.
- **Command bars:** render recognized commands as separate button-like shapes and recognized separators as lines or gaps, rather than a single bracketed string. Preserve command order and constrain drawing to the command bar. These are schematic controls: clicking must not execute a 1C action or BSL.
- **Bound fields:** show the resolved readable binding name when available, otherwise leave the schematic field neutral and empty. Never render a raw UUID as sample field content. Keep the actual binding inspectable and explicitly mark unresolved names; never alter a binding as a side effect of drawing it.

## Acceptance

- On the same ordinary form, open the embedded module from the bottom tab, type and undo/redo an edit, switch to `Форма` and back, save, reopen, and compare the saved BSL. Cover a pre-existing module and creation by an actual edit on an initially module-less fixture. Verify that clean open/save, module-only save, and layout-only save preserve the untouched container entries. Cover an external module write with a local draft, an independent layout change, and a read-only container. Check that the existing ordinary-form workflow and guarded saves still pass.
- Verify the three preview behaviors on a fixture with named pages, two commands separated by a separator, and both resolved and unresolved bindings. Check that selecting the page and inspecting the binding work and that changing the view writes nothing. Use the user's supplied comparison as a visual reference, not as permission to edit that project.
- Run regression tests first on an isolated branch, then full Tycho and local CI on the exact combined candidate. For live checks use only the permitted SSL Demo no-infobase fixture and measure actual display DPI at 100%, 125%, 150% with the relevant permissions. At normal and narrow widths verify the bottom tabs, keyboard focus, and existing root-page selector. Independent review remains required. Do not deploy to another workspace, change an infobase, or publish based on this design.
