# Basic BSL highlighting in the ordinary-form module

AI-EDT 1.3.0 includes lexical highlighting on the `Модуль` tab. Distinguish BSL keywords, comments, strings and directives. Match Russian and English keywords without regard to case and only as whole language tokens. Respect doubled quotes and multiline BSL strings; comment markers inside strings and keywords inside comments or strings must not receive the wrong style. Recognize actual preprocessor and compiler directives in their lexical context, not arbitrary punctuation inside an expression. Incomplete input should remain editable and recolor correctly when completed.

## Implementation boundary

Use the existing JFace in-memory source viewer and add presentation only. Prefer supported existing BSL tokenization if it is available without a second editor, an extra file or a save-time dependency. Otherwise use a small lexical scanner confined to the editor. Do not mount the stock file-based BSL editor just to obtain colors. Use readable colors against the active editor background; do not change global theme preferences. No completion, semantic diagnostics, formatting or debugging in this change.

Highlighting does not modify the source document, create an undo step, set the dirty flag or write `Form.oform`. The shared save path and the external-update/conflict behavior remain unchanged. The same presentation applies after typing, undo/redo, opening a read-only module and reloading an external version.

## Acceptance

- Focused tests distinguish the four styles on synthetic BSL, including Cyrillic and Latin keywords, identifiers that contain a keyword, escaped quotes, CRLF/LF multiline strings, directives and incomplete text.
- An isolated SWT check confirms that the module widget displays the styles, refreshes them after edits and document replacement, and preserves text, selection and undo behavior. Check readability in light and dark palettes without modifying global settings.
- The combined candidate must pass full Tycho and local CI. On the permitted SSL Demo fixture check that highlighting is visible while typing and after reopen. Do not exercise the feature on customer source or perform unapproved desktop actions.
