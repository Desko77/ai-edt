/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Path;

import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.BmExportHelper;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.InvalidCharacters;
import ru.aiedt.mcp.server.support.LineDelimiters;
import ru.aiedt.mcp.server.support.MetadataGuards;
import ru.aiedt.mcp.server.support.ModelEditabilityGuard;
import ru.aiedt.mcp.server.support.FileMarkers;
import ru.aiedt.mcp.server.support.YamlFrontMatter;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.support.modules.IModuleSource;
import ru.aiedt.mcp.server.support.modules.ModuleSources;

/**
 * Writes BSL source into an EDT module file.
 * <p>
 * Ten write modes cover the common edits an agent makes: wholesale replacement, append,
 * search-and-replace of a fragment, line-range replacement, line-range deletion, single-method
 * replacement, atomic multi-method replacement, insert before/after a given line, and a copy of
 * named methods out of a source module in this project or another one. A structural balance check
 * ({@link BslSyntaxValidator}) runs before anything reaches disk, so a module with a missing
 * {@code EndIf} or a stray {@code EndProcedure} is blocked at the door. An optional EDT validation
 * pass folds the freshly-published markers into the response, so a single call answers both "did it
 * land" and "is it clean".
 * </p>
 * <p>
 * Two guards keep an agent from shooting itself in the foot. {@code expectedText} makes
 * {@code replaceLines} refuse the edit when the file shifted under it, instead of silently
 * overwriting the wrong lines; {@code expectedRevisionDigest} makes every mode refuse when the module
 * no longer hashes to the value an earlier answer returned, so an edit written from a stale view
 * never lands on someone else's text; and a {@code >50% shrink} check (bypassed with
 * {@code confirmFullReplace}) catches a search-replace that matched the wrong region, or a
 * {@code replace} handed a tiny stub for a 400-line module. All of them are non-destructive: the
 * file on disk is untouched when they fire.
 * </p>
 */
public class ModuleSourceWriter implements IMcpTool
{
    public static final String NAME = "write_module_source"; //$NON-NLS-1$

    // --- mode literals ---
    /** Wholesale replacement of the whole module. */
    public static final String MODE_REPLACE = "replace"; //$NON-NLS-1$
    /** Append at end of file (also creates a new file). */
    public static final String MODE_APPEND = "append"; //$NON-NLS-1$
    /** Find {@code oldSource}, replace with {@code source}. The default when mode is absent. */
    public static final String MODE_SEARCH_REPLACE = "searchReplace"; //$NON-NLS-1$
    /** Replace an inclusive 1-based line range. */
    public static final String MODE_REPLACE_LINES = "replaceLines"; //$NON-NLS-1$
    /** Delete an inclusive 1-based line range; no source, guards as for any other write. */
    public static final String MODE_DELETE_LINES = "deleteLines"; //$NON-NLS-1$
    /** Replace one method (looked up by name) end-to-end. */
    public static final String MODE_REPLACE_METHOD = "replaceMethod"; //$NON-NLS-1$
    /** Atomic replace of several methods at once; all-or-nothing. */
    public static final String MODE_REPLACE_METHODS = "replaceMethods"; //$NON-NLS-1$
    /** Insert {@code source} before line N. */
    public static final String MODE_INSERT_BEFORE = "insertBefore"; //$NON-NLS-1$
    /** Insert {@code source} after line N. */
    public static final String MODE_INSERT_AFTER = "insertAfter"; //$NON-NLS-1$
    /** Copy named methods from a source module, in this project or another one. */
    public static final String MODE_COPY_METHODS = "copyMethods"; //$NON-NLS-1$

    /** The most method names one copy may carry. */
    static final int MAX_COPY_METHODS = 20;

    /** Hard cap on {@code source} length. */
    private static final int MAX_SOURCE_LENGTH = 500_000;

    /**
     * How many unchanged lines a dry-run diff shows on each side of a change.
     */
    static final int DIFF_CONTEXT_LINES = 3;

    /**
     * How many changed lines a dry-run diff shows before it is cut.
     * <p>
     * A whole-module replacement can change thousands of lines; the preview stays readable by
     * stopping at this many changed lines and saying how many were left out. The number is part of
     * the tool's documented answer, so a caller who sees the cap notice knows the diff is partial
     * rather than short.
     * </p>
     */
    static final int MAX_DIFF_CHANGED_LINES = 40;

    /**
     * The largest number of line pairs the preview's longest-common-subsequence pass may weigh.
     * <p>
     * Above this the changed middles are shown as one removed block and one added block instead:
     * they describe the same change, only less minimally, and the preview never spends the heap of a
     * live EDT on a module of tens of thousands of lines.
     * </p>
     */
    private static final long DIFF_CELL_BUDGET = 1_000_000L;

    /** The UTF-8 BOM, prepended on write when the file is BOM-bearing (or new). */
    private static final byte[] UTF8_BOM = { (byte)0xEF, (byte)0xBB, (byte)0xBF };

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Writes BSL source into a 1C metadata object module. " //$NON-NLS-1$
            + "Ten modes (mode names them) pick a whole-module replacement or a point edit. " //$NON-NLS-1$
            + "Checks BSL syntax for balanced procedure/function/if pairs; a mismatch blocks the write. " //$NON-NLS-1$
            + "skipSyntaxCheck=true overrides it; dryRun=true previews without writing anything. " //$NON-NLS-1$
            + "Every write answers revisionDigest; expectedRevisionDigest refuses an edit made from a " //$NON-NLS-1$
            + "stale module."; //$NON-NLS-1$
    }

    @Override
    public IMcpTool.ResponseType getResponseType()
    {
        return IMcpTool.ResponseType.MARKDOWN;
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "EDT project to work in.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("modulePath", //$NON-NLS-1$
                "Path from the src/ folder, e.g. CommonModules/MyModule/Module.bsl; " //$NON-NLS-1$
                    + "a leading 'src/' is stripped. Refuses a misspelled kind folder " //$NON-NLS-1$
                    + "or an object the configuration does not hold, naming the canonical path. " //$NON-NLS-1$
                    + "Or objectName + moduleType.") //$NON-NLS-1$
            .stringProperty("objectName", //$NON-NLS-1$
                "Fully-qualified name, e.g. Document.MyDoc. Russian metadata names work too. " //$NON-NLS-1$
                    + "An alternative to modulePath.") //$NON-NLS-1$
            .stringProperty("moduleType", //$NON-NLS-1$
                "Module kind paired with objectName: ObjectModule (default), ManagerModule, " //$NON-NLS-1$
                    + "FormModule, CommandModule, RecordSetModule.") //$NON-NLS-1$
            .stringProperty("source", //$NON-NLS-1$
                "BSL text; aliases accepted: content, sourceCode, code, text. " //$NON-NLS-1$
                    + "Needed for every mode EXCEPT replaceMethods, deleteLines and copyMethods; methods " //$NON-NLS-1$
                    + "carry " //$NON-NLS-1$
                    + "source inside the methods[] array. For replace: the module's entire new " //$NON-NLS-1$
                    + "content. For searchReplace: what to put in place of oldSource. For append: " //$NON-NLS-1$
                    + "the text being added. For replaceMethod/replaceMethods: the full method. " //$NON-NLS-1$
                    + "A leading // header comment replaces the old one, never leaving a duplicate; " //$NON-NLS-1$
                    + "without one the old header is left alone. To drop a header, use " //$NON-NLS-1$
                    + "searchReplace instead.") //$NON-NLS-1$
            .stringProperty("oldSource", //$NON-NLS-1$
                "Fragment to find and swap (required for searchReplace mode); " //$NON-NLS-1$
                    + "it must match exactly one spot, proof you actually read the current file contents.") //$NON-NLS-1$
            .stringProperty("mode", //$NON-NLS-1$
                "'searchReplace' (find oldSource, swap in source; the default), " //$NON-NLS-1$
                    + "'replace' (overwrite the entire file), 'append' (add text at the end), " //$NON-NLS-1$
                    + "'replaceLines' (overwrite a range of lines), 'deleteLines' " //$NON-NLS-1$
                    + "(delete an inclusive range of lines; no source), " //$NON-NLS-1$
                    + "'replaceMethod' (one named method), " //$NON-NLS-1$
                    + "'replaceMethods' (atomic multi-method; every target must be found, " //$NON-NLS-1$
                    + "or nothing gets written), 'insertBefore' (ahead of line N), " //$NON-NLS-1$
                    + "'insertAfter' (right after line N), 'copyMethods' (copy named methods from " //$NON-NLS-1$
                    + "sourceModulePath, then append them; no source).") //$NON-NLS-1$
            .stringProperty("formName", //$NON-NLS-1$
                "Form name; required when moduleType=FormModule.") //$NON-NLS-1$
            .stringProperty("commandName", //$NON-NLS-1$
                "Command name; required when moduleType=CommandModule.") //$NON-NLS-1$
            .integerProperty("lineFrom", //$NON-NLS-1$
                "First line for replaceLines mode (1-based, inclusive)") //$NON-NLS-1$
            .integerProperty("lineTo", //$NON-NLS-1$
                "Last line for replaceLines mode (1-based, inclusive)") //$NON-NLS-1$
            .stringProperty("expectedText", //$NON-NLS-1$
                "Safety net for replaceLines: what you believe is on lines lineFrom..lineTo. " //$NON-NLS-1$
                    + "If it does not match (module changed, lines stale), the edit is REJECTED " //$NON-NLS-1$
                    + "with an expected-vs-actual diff, not a silent overwrite of wrong lines.") //$NON-NLS-1$
            .stringProperty("expectedRevisionDigest", //$NON-NLS-1$
                "Safety net for every mode: the `revisionDigest` an earlier answer returned (SHA-256 of " //$NON-NLS-1$
                    + "the module text, the same token remove_method previews). If the module no longer " //$NON-NLS-1$
                    + "hashes to it, the edit is REJECTED before anything is written, so an edit made " //$NON-NLS-1$
                    + "from a stale view never lands on someone else's text.") //$NON-NLS-1$
            .stringProperty("methodName", //$NON-NLS-1$
                "The method's name for replaceMethod mode, looked up as a Procedure/Function by that " //$NON-NLS-1$
                    + "name. The span takes preceding &-directives and the old // header comment " //$NON-NLS-1$
                    + "when the new source opens with one.") //$NON-NLS-1$
            .stringProperty("methods", //$NON-NLS-1$
                "In replaceMethods mode, a JSON array of {methodName, source} objects. " //$NON-NLS-1$
                    + "Every referenced method has to already exist, or the call writes nothing " //$NON-NLS-1$
                    + "(all-or-nothing). 'name' works as an alias for methodName; " //$NON-NLS-1$
                    + "content/sourceCode/code/text are all accepted as aliases for source.") //$NON-NLS-1$
            .stringProperty("sourceProjectName", //$NON-NLS-1$
                "copyMethods only: the project the source module belongs to. Defaults to " //$NON-NLS-1$
                    + "projectName; another open project may be named. The text is read through EDT " //$NON-NLS-1$
                    + "and never leaves it to reach the caller.") //$NON-NLS-1$
            .stringProperty("sourceModulePath", //$NON-NLS-1$
                "copyMethods only: the source module's path under src/, e.g. " //$NON-NLS-1$
                    + "CommonModules/MyModule/Module.bsl. Read-only: nothing is written to it, and " //$NON-NLS-1$
                    + "the copy lands at the end of the target module.") //$NON-NLS-1$
            .stringProperty("methodNames", //$NON-NLS-1$
                "copyMethods only: a JSON array of 1 to 20 method names, e.g. [\"Build\",\"Apply\"]. " //$NON-NLS-1$
                    + "A name the source module does not hold is listed in the answer and not copied; " //$NON-NLS-1$
                    + "a name already declared in the target refuses the whole call before anything is " //$NON-NLS-1$
                    + "written, and the conflict is named.") //$NON-NLS-1$
            .integerProperty("line", //$NON-NLS-1$
                "1-based line for insertBefore/insertAfter. insertBefore puts source right before " //$NON-NLS-1$
                    + "line N (old line N moves to N+sourceLines); insertAfter puts it " //$NON-NLS-1$
                    + "right after line N (old line N+1 moves further down).") //$NON-NLS-1$
            .booleanProperty("dryRun", //$NON-NLS-1$
                "Previews without touching the file; reports diff stats " //$NON-NLS-1$
                    + "(linesBefore, linesAfter, removedLines, addedLines) and the exact diff of the " //$NON-NLS-1$
                    + "lines the call would remove and add, with their line numbers (capped, and the " //$NON-NLS-1$
                    + "cap is stated).") //$NON-NLS-1$
            .booleanProperty("normalizeInvalidCharacters", //$NON-NLS-1$
                "Replaces dashes, no-break spaces and soft hyphens outside string literals with plain " //$NON-NLS-1$
                    + "characters; reports where. Default: true.") //$NON-NLS-1$
            .booleanProperty("skipSyntaxCheck", //$NON-NLS-1$
                "Bypasses the BSL syntax check (default: false), which confirms balanced " //$NON-NLS-1$
                    + "Procedure/EndProcedure, Function/EndFunction, If/EndIf, While/EndDo, " //$NON-NLS-1$
                    + "For/EndDo, Try/EndTry pairs; true writes regardless.") //$NON-NLS-1$
            .booleanProperty("validateAfterWrite", //$NON-NLS-1$
                "After a successful file-backed write, validate the before/after BSL text in isolated " //$NON-NLS-1$
                    + "module resources (default: true). The response contains validationDiffStatus, " //$NON-NLS-1$
                    + "validationDiffScope=isolatedModuleBsl, and separate old/new findings. This does " //$NON-NLS-1$
                    + "not include background project checks and may miss project-level undefined-variable " //$NON-NLS-1$
                    + "findings, including when checked reports zero. For project findings, run diagnostics " //$NON-NLS-1$
                    + "operation=revalidate_objects and then diagnostics operation=get_project_errors. " //$NON-NLS-1$
                    + "In a batch, pass false and check project diagnostics once at the end.") //$NON-NLS-1$
            .booleanProperty("confirmFullReplace", //$NON-NLS-1$
                "Has to be true when a write would strip away more than 50% of a module's lines, " //$NON-NLS-1$
                    + "so a stray edit cannot wipe a large module. Removals above 30% proceed with " //$NON-NLS-1$
                    + "a non-blocking 'protection' warning. searchReplace, replaceLines, " //$NON-NLS-1$
                    + "deleteLines, replaceMethod, " //$NON-NLS-1$
                    + "replaceMethods and replace (a replace that strips more than half needs confirmation) " //$NON-NLS-1$
                    + "can remove lines; append, insertBefore, insertAfter and copyMethods only add " //$NON-NLS-1$
                    + "lines and are " //$NON-NLS-1$
                    + "never gated.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String modulePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        if (modulePath == null || modulePath.isEmpty())
            return "write-module-source.md"; //$NON-NLS-1$
        String safeName = modulePath.replace("/", "-").replace("\\", "-").toLowerCase(Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return "write-" + safeName + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // --- step 1: extract parameters ---
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String modulePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        String objectName = JsonUtils.extractStringArgument(params, "objectName"); //$NON-NLS-1$
        String moduleType = JsonUtils.extractStringArgument(params, "moduleType"); //$NON-NLS-1$
        String source = extractSource(params);
        String oldSource = JsonUtils.extractStringArgument(params, "oldSource"); //$NON-NLS-1$
        String mode = JsonUtils.extractStringArgument(params, "mode"); //$NON-NLS-1$
        String formName = JsonUtils.extractStringArgument(params, "formName"); //$NON-NLS-1$
        String commandName = JsonUtils.extractStringArgument(params, "commandName"); //$NON-NLS-1$
        int lineFrom = JsonUtils.extractIntArgument(params, "lineFrom", -1); //$NON-NLS-1$
        int lineTo = JsonUtils.extractIntArgument(params, "lineTo", -1); //$NON-NLS-1$
        String expectedText = JsonUtils.extractStringArgument(params, "expectedText"); //$NON-NLS-1$
        String expectedRevisionDigest = JsonUtils.extractStringArgument(params, "expectedRevisionDigest"); //$NON-NLS-1$
        String methodName = JsonUtils.extractStringArgument(params, "methodName"); //$NON-NLS-1$
        String methodsJson = JsonUtils.extractStringArgument(params, "methods"); //$NON-NLS-1$
        String sourceProjectName = JsonUtils.extractStringArgument(params, "sourceProjectName"); //$NON-NLS-1$
        String sourceModulePath = JsonUtils.extractStringArgument(params, "sourceModulePath"); //$NON-NLS-1$
        String methodNamesJson = JsonUtils.extractStringArgument(params, "methodNames"); //$NON-NLS-1$
        int line = JsonUtils.extractIntArgument(params, "line", -1); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
        boolean skipSyntaxCheck = JsonUtils.extractBooleanArgument(params, "skipSyntaxCheck", false); //$NON-NLS-1$
        boolean validateAfterWrite = JsonUtils.extractBooleanArgument(params, "validateAfterWrite", true); //$NON-NLS-1$
        boolean confirmFullReplace = JsonUtils.extractBooleanArgument(params, "confirmFullReplace", false); //$NON-NLS-1$
        boolean normalizeInvalidCharacters =
            JsonUtils.extractBooleanArgument(params, "normalizeInvalidCharacters", true); //$NON-NLS-1$

        // --- step 2: validate required parameters ---
        if (projectName == null || projectName.isEmpty())
            return "Error: projectName must be supplied"; //$NON-NLS-1$
        if (source == null && !MODE_REPLACE_METHODS.equals(mode) && !MODE_DELETE_LINES.equals(mode)
            && !MODE_COPY_METHODS.equals(mode))
            return "Error: source must be supplied - put the module text in the 'source' field " //$NON-NLS-1$
                + "(aliases also accepted: content, sourceCode, code, text). Keys received: [" //$NON-NLS-1$
                + String.join(", ", params.keySet()) + "]."; //$NON-NLS-1$ //$NON-NLS-2$
        if (source != null && source.length() > MAX_SOURCE_LENGTH)
            return "Error: source is longer than the maximum allowed (" + MAX_SOURCE_LENGTH //$NON-NLS-1$
                + " characters)"; //$NON-NLS-1$

        // --- step 3: default + validate mode ---
        if (mode == null || mode.isEmpty())
            mode = MODE_SEARCH_REPLACE;
        if (!isValidMode(mode))
        {
            return "Error: " + TextSuggest.invalidValue("mode", mode, //$NON-NLS-1$ //$NON-NLS-2$
                Arrays.asList(MODE_SEARCH_REPLACE, MODE_REPLACE, MODE_APPEND, MODE_REPLACE_LINES,
                    MODE_DELETE_LINES, MODE_REPLACE_METHOD, MODE_REPLACE_METHODS,
                    MODE_INSERT_BEFORE, MODE_INSERT_AFTER, MODE_COPY_METHODS));
        }
        if (MODE_SEARCH_REPLACE.equals(mode) && (oldSource == null || oldSource.isEmpty()))
            return "Error: oldSource must be supplied for searchReplace mode"; //$NON-NLS-1$
        // --- step 4: resolve modulePath ---
        if (modulePath == null || modulePath.isEmpty())
        {
            if (objectName == null || objectName.isEmpty())
            {
                return "Error: " + TextSuggest.missingParam("modulePath or objectName - one of the two", //$NON-NLS-1$ //$NON-NLS-2$
                    "modulePath='CommonModules/MyModule/Module.bsl' or objectName='Document.MyDoc'"); //$NON-NLS-1$
            }
            String resolved = resolveModulePath(objectName, moduleType, formName, commandName);
            if (resolved.startsWith("Error:")) //$NON-NLS-1$
                return resolved;
            modulePath = resolved;
        }
        // src/ prefix strip (agents often paste the workspace-relative path)
        if (modulePath.regionMatches(true, 0, "src/", 0, 4) //$NON-NLS-1$
            || modulePath.regionMatches(true, 0, "src\\", 0, 4)) //$NON-NLS-1$
        {
            modulePath = modulePath.substring(4);
        }
        if (modulePath.contains("..")) //$NON-NLS-1$
            return "Error: modulePath is not allowed to contain '..'"; //$NON-NLS-1$
        if (!modulePath.endsWith(".bsl")) //$NON-NLS-1$
        {
            // Saying what is not taken leaves the caller guessing the shape. An FQN is what they
            // reach for, so name the path that FQN corresponds to.
            return "Error: modulePath is a path to a .bsl file inside the project, such as " //$NON-NLS-1$
                + "CommonModules/<name>/Module.bsl or Catalogs/<name>/ObjectModule.bsl. " //$NON-NLS-1$
                + "A leading src/ is accepted and stripped. An FQN is not a path: got '" //$NON-NLS-1$
                + modulePath + "'."; //$NON-NLS-1$
        }

        // --- step 5: resolve project ---
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
            return "Error: " + ProjectResolver.describeNotFound(projectName); //$NON-NLS-1$

        // --- step 6: resolve file + existence rules ---
        IFile file = project.getFile(new Path("src").append(modulePath)); //$NON-NLS-1$
        boolean fileExists = file.exists();
        // A module a provider holds has an address but no file; the write goes wherever the
        // provider keeps it.
        IModuleSource provided = fileExists ? null : ModuleSources.locate(project, modulePath);
        if (provided != null && provided.readOnly())
        {
            return "Error: src/" + modulePath + " is read from " + provided.source() //$NON-NLS-1$ //$NON-NLS-2$
                + ", which does not take writes. Nothing was written."; //$NON-NLS-1$
        }
        // Refused before anything is written: setContents replaces the file while an editor still
        // holds a different text, and whichever side saves last destroys the other in silence. The
        // caller is told which file and what to do, rather than being given a success that costs
        // the user their unsaved work.
        if (fileExists && ru.aiedt.mcp.server.support.EditorBuffer.hasUnsavedChanges(file))
        {
            return "Error: src/" + modulePath + " is open in an editor with unsaved changes. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Writing it now would overwrite them, and saving the editor afterwards would " //$NON-NLS-1$
                + "overwrite this write. Save or revert the editor first."; //$NON-NLS-1$
        }
        if (!fileExists && provided == null && !MODE_REPLACE.equals(mode) && !MODE_APPEND.equals(mode))
        {
            return "Error: no module file exists at src/" + modulePath + ". Only the 'replace' and 'append' " //$NON-NLS-1$ //$NON-NLS-2$
                + "modes may create a new module file (appending to a module that does not exist yet writes " //$NON-NLS-1$
                + "the source in as its entire content)."; //$NON-NLS-1$
        }

        // --- step 6a: the support registry's own answer ---
        // Asked before anything is read or written, so that a preview is refused exactly as a real
        // call is, and so that the caller is told which object is closed rather than which file is.
        // A module of the configuration root (Configuration/*.bsl) names the root itself, which the
        // validation FQN below does not derive: the root's directory names no object type.
        MetadataGuards.Verdict notEditable = ModelEditabilityGuard.checkFqn(project,
            guardFqnOf(objectName, modulePath));
        if (notEditable.blocked)
        {
            // A refusal in the shape the rest of this tool's answers take, with the supportLock tag
            // as a field rather than as prose: the status line is what tells a client this answer
            // failed, and the tag is what lets one act on the refusal without reading the text.
            YamlFrontMatter refused = YamlFrontMatter.create()
                .put("tool", NAME) //$NON-NLS-1$
                .put("projectName", projectName) //$NON-NLS-1$
                .put("modulePath", modulePath) //$NON-NLS-1$
                .put("status", "error"); //$NON-NLS-1$ //$NON-NLS-2$
            refused.put("error", notEditable.error); //$NON-NLS-1$
            if (notEditable.hint != null && !notEditable.hint.isEmpty())
            {
                refused.put("hint", notEditable.hint); //$NON-NLS-1$
            }
            String supportLock = supportLockAsText(notEditable);
            if (supportLock != null)
            {
                refused.put(ErrorTags.SUPPORT_LOCK.wire(), supportLock);
            }
            return refused.wrapContent("Error: " + notEditable.error //$NON-NLS-1$
                + (notEditable.hint == null || notEditable.hint.isEmpty() //$NON-NLS-1$
                    ? "" : " - " + notEditable.hint)); //$NON-NLS-1$ //$NON-NLS-2$
        }

        // --- step 6b: the layout a path would be written into ---
        // A path whose first segment is not the object's own folder used to answer success and
        // leave a file no object reads. The path is judged before anything is read or written, so
        // a preview is refused exactly as a real call is. A module a provider holds is an
        // address, not a file, and is exempt.
        if (provided == null)
        {
            String layoutRefusal = BslModuleAccess.checkModulePathForWrite(project, modulePath,
                fileExists);
            if (layoutRefusal != null)
            {
                return layoutRefusal;
            }
            // A container module must be written through its provider, not as a separate file.
            if (!fileExists && file.getParent().getFile(new Path("Form.oform")).exists()) //$NON-NLS-1$
            {
                return "Error: src/" + modulePath //$NON-NLS-1$
                    + " belongs to Form.oform, but no module source provider resolved this address. " //$NON-NLS-1$
                    + "Enable the Form.oform module provider and retry. Nothing was written."; //$NON-NLS-1$
            }
        }

        // -- outer try: steps 7-17 --
        try
        {
            // --- step 7: normalise source line endings ---
            if (source != null)
                source = source.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$

            // --- step 7a: what the character pass changes ---
            // Only what is written is touched, and each piece is read as the module reads it where
            // it lands - a fragment that begins inside a string literal keeps the characters of that
            // literal, a fragment that begins in code has its own replaced. oldSource is matched
            // against the file as it stands and expectedText against what the caller read, so
            // neither is rewritten here.
            InvalidCharacters.Report characterFix = new InvalidCharacters.Report();

            // --- step 8: read current content + BOM ---
            List<String> originalLines;
            boolean hasBom;
            if (provided != null)
            {
                originalLines = provided.lines();
                hasBom = true;
            }
            else if (fileExists)
            {
                originalLines = BslModuleAccess.readFileLines(file);
                hasBom = detectBom(file);
            }
            else
            {
                originalLines = new ArrayList<>();
                hasBom = true;
            }
            int totalOriginal = originalLines.size();

            // --- step 8a: the caller's snapshot guard ---
            // A hash taken from a previous answer is proof of what the caller read. The module is
            // compared before the new text is computed, so a stale hash refuses the call while
            // nothing has been written and no line has been renumbered - the same promise the
            // expectedText guard makes for one range, made for the whole module.
            if (expectedRevisionDigest != null && !expectedRevisionDigest.trim().isEmpty())
            {
                String expected = expectedRevisionDigest.trim();
                String actual = revisionDigestOf(originalLines);
                if (!actual.equalsIgnoreCase(expected))
                {
                    return "Error: expectedRevisionDigest does not match the module as it stands, so " //$NON-NLS-1$
                        + "the edit was REJECTED and nothing was written. Expected " + expected //$NON-NLS-1$
                        + ", the module hashes to " + actual + ". The module changed since that " //$NON-NLS-1$
                        + "hash was taken; read it again, or drop expectedRevisionDigest to write over " //$NON-NLS-1$
                        + "the current text."; //$NON-NLS-1$
                }
            }

            // --- step 9: compute new content based on mode ---
            List<String> newLines;
            List<String> copiedMethods = new ArrayList<>();
            List<String> missingMethods = new ArrayList<>();
            switch (mode)
            {
                case MODE_REPLACE:
                    source = normalizeWhereWritten(source, "", normalizeInvalidCharacters, //$NON-NLS-1$
                        characterFix, null);
                    newLines = splitSourceLines(source);
                    break;
                case MODE_APPEND:
                    source = normalizeWhereWritten(source, moduleTextBefore(originalLines, totalOriginal),
                        normalizeInvalidCharacters, characterFix, null);
                    newLines = new ArrayList<>(originalLines);
                    newLines.addAll(separatedInsert(source,
                        totalOriginal > 0 ? originalLines.get(totalOriginal - 1) : null, null));
                    break;
                case MODE_SEARCH_REPLACE:
                {
                    oldSource = oldSource.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
                    String currentContent = String.join("\n", originalLines); //$NON-NLS-1$
                    int idx = currentContent.indexOf(oldSource);
                    if (idx < 0)
                    {
                        return "Error: oldSource was not found in the file's current content. Either the file " //$NON-NLS-1$
                            + "changed since your last read, or the oldSource text is not an exact " //$NON-NLS-1$
                            + "match. Re-read the file with read_module_source and try again."; //$NON-NLS-1$
                    }
                    int secondIdx = currentContent.indexOf(oldSource, idx + 1);
                    if (secondIdx >= 0)
                    {
                        return "Error: oldSource matches more than one spot in the file (" //$NON-NLS-1$
                            + countOccurrences(currentContent, oldSource)
                            + " occurrences). Provide a longer, more specific oldSource fragment " //$NON-NLS-1$
                            + "that pins down a single location."; //$NON-NLS-1$
                    }
                    String before = currentContent.substring(0, idx);
                    source = normalizeWhereWritten(source, before, normalizeInvalidCharacters,
                        characterFix, null);
                    String newContent = before + source
                        + currentContent.substring(idx + oldSource.length());
                    newLines = splitSourceLines(newContent);
                    break;
                }
                case MODE_REPLACE_LINES:
                {
                    if (lineFrom < 1 || lineTo < lineFrom)
                    {
                        return "Error: bad line range: lineFrom=" + lineFrom + ", lineTo=" //$NON-NLS-1$ //$NON-NLS-2$
                            + lineTo + ". lineFrom has to be at least 1, and lineTo has to be at least lineFrom"; //$NON-NLS-1$
                    }
                    if (lineTo > totalOriginal)
                        return "Error: lineTo (" + lineTo + ") falls past the end of the file (" //$NON-NLS-1$ //$NON-NLS-2$
                            + totalOriginal + " lines)"; //$NON-NLS-1$
                    if (expectedText != null && !expectedText.isEmpty())
                    {
                        String actualBlock = String.join("\n", //$NON-NLS-1$
                            originalLines.subList(lineFrom - 1, lineTo));
                        String expectedBlock = normalizeForCompare(expectedText);
                        if (!actualBlock.equals(expectedBlock))
                            return lineDriftError(lineFrom, lineTo, expectedBlock, actualBlock);
                    }
                    source = normalizeWhereWritten(source, moduleTextBefore(originalLines, lineFrom - 1),
                        normalizeInvalidCharacters, characterFix, null);
                    newLines = new ArrayList<>();
                    newLines.addAll(originalLines.subList(0, lineFrom - 1));
                    newLines.addAll(splitSourceLines(source));
                    if (lineTo < totalOriginal)
                        newLines.addAll(originalLines.subList(lineTo, totalOriginal));
                    break;
                }
                case MODE_DELETE_LINES:
                {
                    // The same range contract and the same expectedText net as replaceLines, with
                    // no replacement text: the range leaves and its neighbors close ranks. The
                    // shrink and syntax guards below apply to it as to any other write.
                    if (lineFrom < 1 || lineTo < lineFrom)
                    {
                        return "Error: bad line range: lineFrom=" + lineFrom + ", lineTo=" //$NON-NLS-1$ //$NON-NLS-2$
                            + lineTo + ". lineFrom has to be at least 1, and lineTo has to be at least lineFrom"; //$NON-NLS-1$
                    }
                    if (lineTo > totalOriginal)
                        return "Error: lineTo (" + lineTo + ") falls past the end of the file (" //$NON-NLS-1$ //$NON-NLS-2$
                            + totalOriginal + " lines)"; //$NON-NLS-1$
                    if (expectedText != null && !expectedText.isEmpty())
                    {
                        String actualBlock = String.join("\n", //$NON-NLS-1$
                            originalLines.subList(lineFrom - 1, lineTo));
                        String expectedBlock = normalizeForCompare(expectedText);
                        if (!actualBlock.equals(expectedBlock))
                            return lineDriftError(lineFrom, lineTo, expectedBlock, actualBlock);
                    }
                    newLines = new ArrayList<>();
                    newLines.addAll(originalLines.subList(0, lineFrom - 1));
                    if (lineTo < totalOriginal)
                        newLines.addAll(originalLines.subList(lineTo, totalOriginal));
                    break;
                }
                case MODE_INSERT_BEFORE:
                {
                    if (line < 1)
                        return "Error: line must be supplied for insertBefore mode and be at least 1 " //$NON-NLS-1$
                            + "(1-based)"; //$NON-NLS-1$
                    if (line > totalOriginal)
                        return "Error: line (" + line + ") is past the end of the file (" + totalOriginal //$NON-NLS-1$ //$NON-NLS-2$
                            + " lines). Use 'append' mode instead to add at the end."; //$NON-NLS-1$
                    source = normalizeWhereWritten(source, moduleTextBefore(originalLines, line - 1),
                        normalizeInvalidCharacters, characterFix, null);
                    newLines = new ArrayList<>();
                    newLines.addAll(originalLines.subList(0, line - 1));
                    newLines.addAll(separatedInsert(source,
                        line > 1 ? originalLines.get(line - 2) : null, originalLines.get(line - 1)));
                    newLines.addAll(originalLines.subList(line - 1, totalOriginal));
                    break;
                }
                case MODE_INSERT_AFTER:
                {
                    if (line < 1)
                        return "Error: line must be supplied for insertAfter mode and be at least 1 " //$NON-NLS-1$
                            + "(1-based)"; //$NON-NLS-1$
                    if (line > totalOriginal)
                        return "Error: line (" + line + ") is past the end of the file (" + totalOriginal //$NON-NLS-1$ //$NON-NLS-2$
                            + " lines). Use 'append' mode instead to add at the end."; //$NON-NLS-1$
                    source = normalizeWhereWritten(source, moduleTextBefore(originalLines, line),
                        normalizeInvalidCharacters, characterFix, null);
                    newLines = new ArrayList<>();
                    newLines.addAll(originalLines.subList(0, line));
                    newLines.addAll(separatedInsert(source, originalLines.get(line - 1),
                        line < totalOriginal ? originalLines.get(line) : null));
                    if (line < totalOriginal)
                        newLines.addAll(originalLines.subList(line, totalOriginal));
                    break;
                }
                case MODE_REPLACE_METHOD:
                {
                    if (methodName == null || methodName.isEmpty())
                        return "Error: methodName must be supplied for replaceMethod mode"; //$NON-NLS-1$
                    int methodStart = -1;
                    for (int i = 0; i < totalOriginal; i++)
                    {
                        Matcher m = BslModuleAccess.METHOD_START_PATTERN.matcher(originalLines.get(i));
                        if (m.find() && m.group(1) != null
                            && m.group(1).equalsIgnoreCase(methodName))
                        {
                            methodStart = i;
                            break;
                        }
                    }
                    if (methodStart < 0)
                        return "Error: the module has no method named '" + methodName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
                    // walk back over & compile pragmas only (&НаКлиенте / &НаСервере).
                    // A # line (region #Область/#КонецОбласти or preprocessor #Если/#Тогда)
                    // is structural, not method-attached - grabbing it breaks the region /
                    // preprocessor balance when the method is first in such a block (row 41).
                    int directiveStart = methodStart;
                    for (int k = methodStart - 1; k >= 0; k--)
                    {
                        String prevLine = originalLines.get(k).trim();
                        if (prevLine.startsWith("&")) //$NON-NLS-1$
                            directiveStart = k;
                        else if (prevLine.isEmpty())
                            continue;
                        else
                            break;
                    }
                    methodStart = directiveStart;
                    if (firstNonBlankIsComment(source))
                        methodStart = includeLeadingCommentBlock(originalLines, methodStart);
                    source = normalizeWhereWritten(source, moduleTextBefore(originalLines, methodStart),
                        normalizeInvalidCharacters, characterFix, null);
                    int methodEnd = -1;
                    for (int i = methodStart + 1; i < totalOriginal; i++)
                    {
                        if (BslModuleAccess.METHOD_END_PATTERN.matcher(originalLines.get(i)).find())
                        {
                            methodEnd = i;
                            break;
                        }
                    }
                    if (methodEnd < 0)
                        return "Error: unable to find the EndProcedure/EndFunction that closes method '" //$NON-NLS-1$
                            + methodName + "'"; //$NON-NLS-1$
                    newLines = new ArrayList<>();
                    newLines.addAll(originalLines.subList(0, methodStart));
                    newLines.addAll(splitSourceLines(source));
                    if (methodEnd + 1 < totalOriginal)
                        newLines.addAll(originalLines.subList(methodEnd + 1, totalOriginal));
                    break;
                }
                case MODE_REPLACE_METHODS:
                {
                    ReplaceMethodsResult result = applyReplaceMethods(originalLines, methodsJson,
                        normalizeInvalidCharacters, characterFix);
                    if (result.error != null)
                        return result.error;
                    newLines = result.newLines;
                    break;
                }
                case MODE_COPY_METHODS:
                {
                    CopyResult result = applyCopyMethods(project, originalLines, sourceProjectName,
                        modulePath, sourceModulePath, methodNamesJson, normalizeInvalidCharacters,
                        characterFix);
                    if (result.error != null)
                        return result.error;
                    newLines = result.newLines;
                    copiedMethods = result.copied;
                    missingMethods = result.missing;
                    break;
                }
                default:
                    return "Error: unsupported mode: " + mode; //$NON-NLS-1$
            }

            // --- step 10: protection: >30% warn, >50% hard-stop ---
            String protectionWarning = null;
            if (totalOriginal > 10)
            {
                int removed = totalOriginal - newLines.size();
                if (removed > 0)
                {
                    int removalPercent = (int)Math.round(100.0 * removed / totalOriginal);
                    if (removalPercent > 50 && !confirmFullReplace)
                    {
                        return "Error: this change would strip out " + removalPercent //$NON-NLS-1$
                            + "% of the module (" + removed + " of " + totalOriginal //$NON-NLS-1$ //$NON-NLS-2$
                            + " lines). Pass confirmFullReplace=true to proceed, or choose a more " //$NON-NLS-1$
                            + "narrowly targeted mode (replaceMethod, replaceLines, searchReplace) to " //$NON-NLS-1$
                            + "touch a smaller fragment."; //$NON-NLS-1$
                    }
                    if (removalPercent > 30)
                    {
                        protectionWarning = "WARNING: this edit strips " + removalPercent //$NON-NLS-1$
                            + "% of the module (from " + totalOriginal + " to " //$NON-NLS-1$ //$NON-NLS-2$
                            + newLines.size() + " lines)"; //$NON-NLS-1$
                    }
                }
            }

            // --- step 10a: what the provider has to say about the write ---
            IModuleSource.WriteCheck check = provided == null ? IModuleSource.WriteCheck.clear()
                : provided.check(originalLines, newLines, params);
            String handlerWarning = check.warning;

            // --- step 11: dryRun preview, with the exact change it would make ---
            if (dryRun)
            {
                ChangeSummary change = summarizeChange(originalLines, newLines);
                YamlFrontMatter dryFm = YamlFrontMatter.create()
                    .put("tool", NAME) //$NON-NLS-1$
                    .put("projectName", projectName) //$NON-NLS-1$
                    .put("modulePath", modulePath) //$NON-NLS-1$
                    .put("mode", mode) //$NON-NLS-1$
                    .put("status", "preview") //$NON-NLS-1$ //$NON-NLS-2$
                    .put("dryRun", true) //$NON-NLS-1$
                    .put("linesBefore", totalOriginal) //$NON-NLS-1$
                    .put("linesAfter", newLines.size()) //$NON-NLS-1$
                    .put("lineDelta", newLines.size() - totalOriginal) //$NON-NLS-1$
                    .put("removedLines", change.removed) //$NON-NLS-1$
                    .put("addedLines", change.added) //$NON-NLS-1$
                    .put("diffCapped", change.truncated); //$NON-NLS-1$
                // The hash the written file would have. A preview writes nothing, so it cannot
                // carry the revisionDigest of a write; this is the value to hand the real call as its
                // expectedRevisionDigest when the caller wants the write to apply only to this text.
                dryFm.put("wouldBeRevisionDigest", revisionDigestOf(newLines)); //$NON-NLS-1$
                if (MODE_COPY_METHODS.equals(mode))
                    putCopyNames(dryFm, copiedMethods, missingMethods);
                if (protectionWarning != null)
                    dryFm.put("protection", protectionWarning); //$NON-NLS-1$
                if (characterFix.changed())
                    putCharacterFix(dryFm, characterFix);
                if (provided != null)
                {
                    describeProvided(dryFm, provided);
                    for (Map.Entry<String, String> note : check.notes.entrySet())
                        dryFm.put(note.getKey(), note.getValue());
                }
                StringBuilder preview = new StringBuilder();
                preview.append("## Preview (Dry Run)\n\n"); //$NON-NLS-1$
                if (protectionWarning != null)
                    preview.append("**").append(protectionWarning).append("**\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
                if (handlerWarning != null)
                    preview.append("**").append(handlerWarning).append("**\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
                if (characterFix.changed())
                    preview.append(describeCharacterFix(characterFix)).append("\n\n"); //$NON-NLS-1$
                preview.append("Lines: ").append(totalOriginal).append(" -> ") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(newLines.size()).append(" ("); //$NON-NLS-1$
                if (change.removed == 0 && change.added == 0)
                    preview.append("no line changed"); //$NON-NLS-1$
                else
                    preview.append(change.added).append(" added, ").append(change.removed) //$NON-NLS-1$
                        .append(" removed"); //$NON-NLS-1$
                preview.append(")\n\n"); //$NON-NLS-1$
                if (change.removed == 0 && change.added == 0 && !fileExists && provided == null)
                {
                    preview.append("Nothing to show: the module is new and would stay empty.\n\n"); //$NON-NLS-1$
                }
                else if (change.removed == 0 && change.added == 0)
                {
                    preview.append("No line would change: the file would hold exactly the text it " //$NON-NLS-1$
                        + "holds now, so nothing would be written.\n\n"); //$NON-NLS-1$
                }
                else
                {
                    if (!fileExists && provided == null)
                        preview.append("The module file does not exist; it would be created with the ") //$NON-NLS-1$
                            .append("lines marked + below.\n\n"); //$NON-NLS-1$
                    preview.append(change.markdown);
                }
                if (MODE_COPY_METHODS.equals(mode))
                    appendCopyNotes(preview, copiedMethods, missingMethods, true);
                return dryFm.wrapContent(preview.toString());
            }

            // --- step 12: BSL syntax check (pre-write) ---
            if (!skipSyntaxCheck)
            {
                BslSyntaxValidator.CheckResult checkResult = BslSyntaxValidator.check(newLines);
                if (!checkResult.isValid())
                {
                    StringBuilder sb = new StringBuilder();
                    sb.append("Error: the BSL syntax check failed. The write was blocked.\n\n"); //$NON-NLS-1$
                    sb.append("**Syntax errors:**\n"); //$NON-NLS-1$
                    for (String error : checkResult.getErrors())
                        sb.append("- ").append(MarkdownContainment.data(error)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
                    sb.append("\nPass skipSyntaxCheck=true to force the write through anyway."); //$NON-NLS-1$
                    return sb.toString();
                }
            }

            // --- step 12a: the provider refuses what the caller did not allow ---
            if (check.refusal != null)
            {
                return "Error: the write was refused, nothing was written. " + check.refusal; //$NON-NLS-1$
            }

            // --- step 13: write file ---
            PersistenceResult persistence;
            ModuleProblemDiff.Report validationReport = null;
            String delivery = null;
            boolean unchanged = false;
            if (provided != null)
            {
                boolean written = provided.write(newLines);
                unchanged = !written;
                // Nothing in the BM holds this module, so there is no index to flush and no
                // marker to wait for; saying so beats a "skipped" that reads as a failure.
                persistence = PersistenceResult.notApplicable(
                    "not applicable: the module is held by " + provided.source() //$NON-NLS-1$
                        + ", of which EDT builds no model"); //$NON-NLS-1$
                delivery = provided.afterWrite(written);
            }
            else
            {
                unchanged = !writeFile(file, newLines, hasBom, fileExists);

                // --- step 14: persistence sync (BM flush) ---
                if (unchanged)
                {
                    persistence = PersistenceResult.notApplicable(
                        "not needed: the module already held this text, the file was not written"); //$NON-NLS-1$
                }
                else
                {
                    String moduleFqn = resolveFqnForValidation(objectName, modulePath);
                    persistence = forceExportModule(project, moduleFqn);
                }

                // --- step 15: optional isolated module validation ---
                // Do not infer a clean module from an empty marker poll: validation markers are
                // published asynchronously and may simply not have arrived yet.
                if (validateAfterWrite && !unchanged)
                {
                    List<String> validatedLines = null;
                    try
                    {
                        validatedLines = BslModuleAccess.readFileLines(file);
                        if (!revisionDigestOf(validatedLines).equals(revisionDigestOf(newLines)))
                        {
                            validationReport = ModuleProblemDiff.notCheckedReport(validatedLines,
                                "module text changed after the write"); //$NON-NLS-1$
                        }
                        else
                        {
                            validationReport = ModuleProblemDiff.validateAndReport(project, originalLines,
                                validatedLines);
                        }
                    }
                    catch (Exception e)
                    {
                        validationReport = ModuleProblemDiff.notCheckedReport(originalLines,
                            "module text could not be verified after write: " + TextSuggest.safeMessage(e)); //$NON-NLS-1$
                    }
                    if (validatedLines != null && validationReport != null
                        && "checked".equals(validationReport.status())) //$NON-NLS-1$
                    {
                        try
                        {
                            List<String> afterValidation = BslModuleAccess.readFileLines(file);
                            if (!revisionDigestOf(afterValidation).equals(revisionDigestOf(validatedLines)))
                            {
                                validationReport = ModuleProblemDiff.notCheckedReport(afterValidation,
                                    "module text changed during validation"); //$NON-NLS-1$
                            }
                        }
                        catch (Exception e)
                        {
                            validationReport = ModuleProblemDiff.notCheckedReport(validatedLines,
                                "module text could not be verified after validation: " //$NON-NLS-1$
                                    + TextSuggest.safeMessage(e));
                        }
                    }
                }
                else if (validateAfterWrite)
                {
                    validationReport = ModuleProblemDiff.notCheckedReport(originalLines, "module text was unchanged"); //$NON-NLS-1$
                }
            }

            // --- step 16: duplicate-method detection ---
            List<String> duplicateMethods = findDuplicateMethods(newLines);

            // --- step 17: success response ---
            YamlFrontMatter fm = YamlFrontMatter.create()
                .put("tool", NAME) //$NON-NLS-1$
                .put("projectName", projectName) //$NON-NLS-1$
                .put("modulePath", modulePath) //$NON-NLS-1$
                .put("mode", mode) //$NON-NLS-1$
                .put("status", "success") //$NON-NLS-1$ //$NON-NLS-2$
                .put("linesAfter", newLines.size()) //$NON-NLS-1$
                .put("syntaxCheck", skipSyntaxCheck ? "skipped" : "passed") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                // What the module now hashes to. The next edit can name it as its
                // expectedRevisionDigest instead of reading the module back to prove its state.
                .put("revisionDigest", revisionDigestOf(newLines)); //$NON-NLS-1$

            if (validationReport != null)
            {
                fm.put("validationDiffStatus", validationReport.status()); //$NON-NLS-1$
                fm.put("validationDiffScope", "isolatedModuleBsl"); //$NON-NLS-1$ //$NON-NLS-2$
                if (validationReport.reason() != null)
                {
                    fm.put("validationDiffReason", validationReport.reason()); //$NON-NLS-1$
                }
            }

            if (fileExists || provided != null)
                fm.put("linesBefore", totalOriginal); //$NON-NLS-1$
            else
                fm.put("newFile", true); //$NON-NLS-1$

            if (unchanged)
                fm.put("unchanged", true); //$NON-NLS-1$

            if (MODE_COPY_METHODS.equals(mode))
                putCopyNames(fm, copiedMethods, missingMethods);

            if (protectionWarning != null)
                fm.put("protection", protectionWarning); //$NON-NLS-1$

            if (characterFix.changed())
                putCharacterFix(fm, characterFix);

            if (provided != null)
            {
                describeProvided(fm, provided);
                for (Map.Entry<String, String> note : check.notes.entrySet())
                    fm.put(note.getKey(), note.getValue());
                if (provided.validationNote() != null)
                    fm.put("validation", provided.validationNote()); //$NON-NLS-1$
                if (delivery != null)
                    fm.put("delivery", delivery); //$NON-NLS-1$
            }

            if (!duplicateMethods.isEmpty())
                fm.put("duplicateMethods", String.join(", ", duplicateMethods)); //$NON-NLS-1$ //$NON-NLS-2$

            fm.put("persistenceSyncOk", persistence.ok); //$NON-NLS-1$
            fm.put("persistenceSyncMs", persistence.elapsedMs); //$NON-NLS-1$
            if (persistence.detail != null && !persistence.detail.isEmpty())
                fm.put("persistenceSyncDetail", persistence.detail); //$NON-NLS-1$

            StringBuilder body = new StringBuilder("Write finished successfully"); //$NON-NLS-1$
            if (provided != null)
                body.append(" through ").append(MarkdownContainment.data(provided.source())) //$NON-NLS-1$
                    .append(provided.containerPath() == null ? "" //$NON-NLS-1$
                        : " into src/" + MarkdownContainment.data(provided.containerPath())); //$NON-NLS-1$
            if (protectionWarning != null)
                body.append("\n\n**").append(protectionWarning).append("**"); //$NON-NLS-1$ //$NON-NLS-2$
            if (handlerWarning != null)
                body.append("\n\n**").append(handlerWarning).append("**"); //$NON-NLS-1$ //$NON-NLS-2$
            if (characterFix.changed())
                body.append("\n\n").append(describeCharacterFix(characterFix)); //$NON-NLS-1$

            if (MODE_COPY_METHODS.equals(mode))
                appendCopyNotes(body, copiedMethods, missingMethods, false);

            if (!duplicateMethods.isEmpty())
            {
                body.append("\n\n**Warning: found duplicate method name(s): ") //$NON-NLS-1$
                    .append(String.join(", ", duplicateMethods)) //$NON-NLS-1$
                    .append(". A module with two methods sharing a name gets rejected by the " //$NON-NLS-1$
                        + "runtime (\"уже определена\"" //$NON-NLS-1$ // "уже определена"
                        + ") even though EDT itself will not flag it - rename or delete one.**"); //$NON-NLS-1$
            }

            if (validationReport != null)
            {
                body.append("\n\n**BSL validation difference (module text only):**\n") //$NON-NLS-1$
                    .append(validationReport.body());
            }

            return fm.wrapContent(body.toString());
        }
        catch (Exception e)
        {
            return "Failed while writing the file: " + TextSuggest.safeMessage(e); //$NON-NLS-1$
        }
    }

    // -- = --
    // The content hash
    // -- = --

    /**
     * The hash of a module's text, the value every answer reports and a protected edit names.
     * <p>
     * It is the project's one hash of module content: SHA-256 over the lines joined by {@code \n},
     * in UTF-8, as 64 lowercase hexadecimal characters - the same value {@code remove_method}
     * previews as its concurrency token, so a caller who has one of them never needs to read the
     * module to learn the other. Line separators and the byte-order mark are not part of the text,
     * so the same module hashes the same on every read.
     * </p>
     *
     * @param lines the module lines, without their separators
     * @return the hash, never <code>null</code>
     */
    static String revisionDigestOf(List<String> lines)
    {
        return MethodRemovalPlans.snapshotToken(lines);
    }

    // -- = --
    // The dry-run diff
    // -- = --

    /**
     * What a preview shows about the change: how much it removes and adds, and the compact diff
     * of those lines with their numbers.
     */
    static final class ChangeSummary
    {
        /** Lines the change takes out. */
        final int removed;
        /** Lines the change puts in. */
        final int added;
        /** Whether the shown diff was cut at {@link #MAX_DIFF_CHANGED_LINES}. */
        final boolean truncated;
        /** The Markdown diff; empty when the text does not change. */
        final String markdown;

        private ChangeSummary(int removed, int added, boolean truncated, String markdown)
        {
            this.removed = removed;
            this.added = added;
            this.truncated = truncated;
            this.markdown = markdown;
        }
    }

    /**
     * Describes the change between the module as it stands and the text the call would write.
     * <p>
     * The preview used to answer only with line counts, so a replacement that kept the number of
     * lines - the commonest edit there is - read as a no-op. This answers with the lines
     * themselves: every hunk carries its old and new range, and each shown line carries the number
     * it stands on, so the caller sees what would leave and what would arrive without reading the
     * module again. {@link #MAX_DIFF_CHANGED_LINES} changed lines are shown; past that the diff is
     * cut and the answer says how many lines it left out.
     * </p>
     *
     * @param before the module as it stands, one line per entry
     * @param after the lines the call would write
     * @return the summary, never <code>null</code>
     */
    static ChangeSummary summarizeChange(List<String> before, List<String> after)
    {
        List<DiffModuleTool.DiffLine> diff = lineDiff(before, after);
        int removed = 0;
        int added = 0;
        for (DiffModuleTool.DiffLine line : diff)
        {
            if (line.type == DiffModuleTool.DiffLine.Type.REMOVED)
            {
                removed++;
            }
            else if (line.type == DiffModuleTool.DiffLine.Type.ADDED)
            {
                added++;
            }
        }
        int total = removed + added;
        if (total == 0)
        {
            return new ChangeSummary(0, 0, false, ""); //$NON-NLS-1$
        }

        List<List<DiffModuleTool.DiffLine>> hunks = DiffModuleTool.groupHunks(diff, DIFF_CONTEXT_LINES);
        StringBuilder markdown = new StringBuilder();
        int shown = 0;
        boolean cut = false;
        for (int h = 0; h < hunks.size() && !cut; h++)
        {
            List<DiffModuleTool.DiffLine> hunk = hunks.get(h);
            StringBuilder block = new StringBuilder();
            int shownInHunk = 0;
            for (DiffModuleTool.DiffLine line : hunk)
            {
                if (line.type != DiffModuleTool.DiffLine.Type.EQUAL)
                {
                    if (shown >= MAX_DIFF_CHANGED_LINES)
                    {
                        cut = true;
                        break;
                    }
                    shown++;
                    shownInHunk++;
                }
                appendDiffLine(block, line);
            }
            if (shownInHunk == 0)
            {
                break;
            }
            markdown.append("### Hunk ").append(h + 1) //$NON-NLS-1$
                .append(" (").append(hunkRange(diff, hunk, true)) //$NON-NLS-1$
                .append(", ").append(hunkRange(diff, hunk, false)).append(")\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            markdown.append(MarkdownContainment.fence("diff", block.toString())).append('\n'); //$NON-NLS-1$
        }
        if (cut)
        {
            markdown.append("_Diff capped at ").append(MAX_DIFF_CHANGED_LINES) //$NON-NLS-1$
                .append(" changed lines: ").append(total).append(" changed in total (") //$NON-NLS-1$ //$NON-NLS-2$
                .append(removed).append(" removed, ").append(added).append(" added)._"); //$NON-NLS-1$ //$NON-NLS-2$
            markdown.append('\n');
        }
        return new ChangeSummary(removed, added, cut, markdown.toString());
    }

    /**
     * The line diff of two module texts, bounded so a preview never weighs a whole large module.
     * <p>
     * The common head and tail are trimmed before the longest-common-subsequence pass, which keeps
     * the pass on the changed region; a region wider than {@link #DIFF_CELL_BUDGET} is shown as one
     * removed block and one added block instead of a minimal diff. The lines just outside the
     * changed region are kept as context, so the first and last hunk read like the ones in the
     * middle. The result uses the diff lines of the module diff tool, so the preview speaks the same
     * language as {@code diff_module}.
     * </p>
     *
     * @param before the module as it stands
     * @param after the lines the call would write
     * @return the diff lines, in order
     */
    static List<DiffModuleTool.DiffLine> lineDiff(List<String> before, List<String> after)
    {
        int prefix = 0;
        int shared = Math.min(before.size(), after.size());
        while (prefix < shared && before.get(prefix).equals(after.get(prefix)))
        {
            prefix++;
        }
        int suffix = 0;
        while (suffix < shared - prefix && before.get(before.size() - 1 - suffix)
            .equals(after.get(after.size() - 1 - suffix)))
        {
            suffix++;
        }
        int oldMiddle = before.size() - prefix - suffix;
        int newMiddle = after.size() - prefix - suffix;

        List<DiffModuleTool.DiffLine> result = new ArrayList<>();
        for (int i = Math.max(0, prefix - DIFF_CONTEXT_LINES); i < prefix; i++)
        {
            result.add(new DiffModuleTool.DiffLine(DiffModuleTool.DiffLine.Type.EQUAL,
                before.get(i), i + 1, i + 1));
        }
        if ((long)oldMiddle * newMiddle <= DIFF_CELL_BUDGET)
        {
            List<DiffModuleTool.DiffLine> middle = DiffModuleTool.computeDiff(
                before.subList(prefix, prefix + oldMiddle).toArray(new String[0]),
                after.subList(prefix, prefix + newMiddle).toArray(new String[0]));
            for (DiffModuleTool.DiffLine line : middle)
            {
                result.add(shift(line, prefix));
            }
        }
        else
        {
            for (int i = 0; i < oldMiddle; i++)
            {
                result.add(new DiffModuleTool.DiffLine(DiffModuleTool.DiffLine.Type.REMOVED,
                    before.get(prefix + i), prefix + i + 1, -1));
            }
            for (int i = 0; i < newMiddle; i++)
            {
                result.add(new DiffModuleTool.DiffLine(DiffModuleTool.DiffLine.Type.ADDED,
                    after.get(prefix + i), -1, prefix + i + 1));
            }
        }
        for (int i = 0; i < Math.min(suffix, DIFF_CONTEXT_LINES); i++)
        {
            result.add(new DiffModuleTool.DiffLine(DiffModuleTool.DiffLine.Type.EQUAL,
                before.get(before.size() - suffix + i), before.size() - suffix + i + 1,
                after.size() - suffix + i + 1));
        }
        return result;
    }

    /**
     * Moves a diff line of the changed region to where it stands in the whole module.
     *
     * @param line the line, numbered from the start of the changed region
     * @param prefix how many lines stand before that region
     * @return the same line, numbered in the whole module
     */
    private static DiffModuleTool.DiffLine shift(DiffModuleTool.DiffLine line, int prefix)
    {
        return new DiffModuleTool.DiffLine(line.type, line.text,
            line.oldLineNum > 0 ? line.oldLineNum + prefix : -1,
            line.newLineNum > 0 ? line.newLineNum + prefix : -1);
    }

    /**
     * One line of the preview diff, with the number it stands on.
     *
     * @param block receives the line and its newline
     * @param line the diff line
     */
    private static void appendDiffLine(StringBuilder block, DiffModuleTool.DiffLine line)
    {
        switch (line.type)
        {
            case EQUAL:
                block.append("  "); //$NON-NLS-1$
                break;
            case REMOVED:
                block.append("- "); //$NON-NLS-1$
                break;
            case ADDED:
                block.append("+ "); //$NON-NLS-1$
                break;
            default:
                block.append("  "); //$NON-NLS-1$
                break;
        }
        block.append(line.oldLineNum > 0 ? line.oldLineNum : line.newLineNum).append(": ") //$NON-NLS-1$
            .append(line.text).append('\n');
    }

    /**
     * The old or new range a hunk covers, as the preview's heading prints it.
     *
     * @param whole the whole diff, for the anchor of a hunk side that has no line of its own
     * @param hunk the hunk
     * @param oldSide whether the old range is wanted
     * @return {@code 12-18}, or {@code (no lines; after here) 12} for a side that holds no line
     */
    private static String hunkRange(List<DiffModuleTool.DiffLine> whole,
        List<DiffModuleTool.DiffLine> hunk, boolean oldSide)
    {
        int start = Integer.MAX_VALUE;
        int end = 0;
        for (DiffModuleTool.DiffLine line : hunk)
        {
            int number = oldSide ? line.oldLineNum : line.newLineNum;
            if (number > 0)
            {
                start = Math.min(start, number);
                end = Math.max(end, number);
            }
        }
        if (start != Integer.MAX_VALUE)
        {
            return (oldSide ? "old " : "new ") + start + "-" + end; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        // A side that holds no line of the hunk: name the line it would sit after, so an insertion
        // and a deletion still read with a position rather than a blank.
        int anchor = 1;
        if (!hunk.isEmpty())
        {
            for (int i = 0; i < whole.size(); i++)
            {
                if (whole.get(i) != hunk.get(0))
                {
                    continue;
                }
                for (int k = i - 1; k >= 0; k--)
                {
                    int number = oldSide ? whole.get(k).oldLineNum : whole.get(k).newLineNum;
                    if (number > 0)
                    {
                        anchor = number + 1;
                        break;
                    }
                }
                break;
            }
        }
        return (oldSide ? "old at " : "new at ") + anchor; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Is the supplied token one of the known modes?
     *
     * @param token candidate
     * @return true when recognised
     */
    private static boolean isValidMode(String token)
    {
        return MODE_REPLACE.equals(token) || MODE_APPEND.equals(token)
            || MODE_SEARCH_REPLACE.equals(token) || MODE_REPLACE_LINES.equals(token)
            || MODE_DELETE_LINES.equals(token)
            || MODE_REPLACE_METHOD.equals(token) || MODE_REPLACE_METHODS.equals(token)
            || MODE_INSERT_BEFORE.equals(token) || MODE_INSERT_AFTER.equals(token)
            || MODE_COPY_METHODS.equals(token);
    }

    /**
     * Picks the BSL source from the first non-empty alias in
     * {@code ["source", "content", "sourceCode", "code", "text"]}. Before multi-alias support only
     * {@code source} was honoured and the rest were silently dropped, surfacing as a misleading
     * "source is required" error that pushed agents to hand-edit.
     *
     * @param params tool params
     * @return the source, or {@code null} when none of the aliases carry a non-empty value
     */
    private static String extractSource(Map<String, String> params)
    {
        String[] keys = {"source", "content", "sourceCode", "code", "text"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        for (String key : keys)
        {
            String value = JsonUtils.extractStringArgument(params, key);
            if (value != null && !value.isEmpty())
                return value;
        }
        return null;
    }

    /**
     * Resolves a module path relative to {@code src/} from an object FQN plus module type.
     *
     * @param objectName the FQN ({@code Type.Name})
     * @param moduleType module type token (may be null/empty - default chosen by type)
     * @param formName required for {@code FormModule} unless the type is {@code CommonForm}
     * @param commandName required for {@code CommandModule} unless the type is {@code CommonCommand}
     * @return the path, or an {@code "Error: ..."} string
     */
    private static String resolveModulePath(String objectName, String moduleType, String formName,
        String commandName)
    {
        int dotIndex = objectName.indexOf('.');
        if (dotIndex <= 0 || dotIndex >= objectName.length() - 1)
        {
            return "Error: objectName has to look like 'Type.Name' (e.g. 'Document.MyDoc', " //$NON-NLS-1$
                + "'CommonModule.MyModule')"; //$NON-NLS-1$
        }
        String typePart = objectName.substring(0, dotIndex);
        String namePart = objectName.substring(dotIndex + 1);

        String englishType = MetadataTypeCatalog.toEnglishSingular(typePart);
        if (englishType == null)
            return "Error: unrecognized metadata type: " + typePart; //$NON-NLS-1$
        String dirName = MetadataTypeCatalog.getDirectoryName(typePart);
        if (dirName == null)
            return "Error: metadata type '" + typePart + "' carries no src folder"; //$NON-NLS-1$ //$NON-NLS-2$

        if (moduleType == null || moduleType.isEmpty())
        {
            switch (englishType)
            {
                case "CommonModule": //$NON-NLS-1$
                case "CommonForm": //$NON-NLS-1$
                case "WebService": //$NON-NLS-1$
                case "HTTPService": //$NON-NLS-1$
                    moduleType = "Module"; //$NON-NLS-1$
                    break;
                case "CommonCommand": //$NON-NLS-1$
                    moduleType = "CommandModule"; //$NON-NLS-1$
                    break;
                default:
                    moduleType = "ObjectModule"; //$NON-NLS-1$
                    break;
            }
        }

        switch (moduleType)
        {
            case "Module": //$NON-NLS-1$
                return dirName + "/" + namePart + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            case "ObjectModule": //$NON-NLS-1$
                return dirName + "/" + namePart + "/ObjectModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            case "ManagerModule": //$NON-NLS-1$
                return dirName + "/" + namePart + "/ManagerModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            case "RecordSetModule": //$NON-NLS-1$
                return dirName + "/" + namePart + "/RecordSetModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            case "FormModule": //$NON-NLS-1$
                if (englishType.equals("CommonForm")) //$NON-NLS-1$
                    return dirName + "/" + namePart + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
                if (formName == null || formName.isEmpty())
                    return "Error: formName must be supplied when moduleType=FormModule"; //$NON-NLS-1$
                return dirName + "/" + namePart + "/Forms/" + formName + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "CommandModule": //$NON-NLS-1$
                if (englishType.equals("CommonCommand")) //$NON-NLS-1$
                    return dirName + "/" + namePart + "/CommandModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
                if (commandName == null || commandName.isEmpty())
                    return "Error: commandName must be supplied when moduleType=CommandModule"; //$NON-NLS-1$
                return dirName + "/" + namePart + "/Commands/" + commandName + "/CommandModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            default:
                return "Error: unrecognized moduleType: " + moduleType + ". Valid values: ObjectModule, " //$NON-NLS-1$ //$NON-NLS-2$
                    + "ManagerModule, FormModule, CommandModule, RecordSetModule, Module"; //$NON-NLS-1$
        }
    }

    /**
     * Records the character pass in a response front matter.
     *
     * @param fm the front matter being built
     * @param fix what the pass changed; its {@code changed()} is already known to be true
     */
    private static void putCharacterFix(YamlFrontMatter fm, InvalidCharacters.Report fix)
    {
        fm.put("invalidCharactersReplaced", fix.count); //$NON-NLS-1$
        fm.put("invalidCharactersPositions", fix.positionsAsText()); //$NON-NLS-1$
    }

    /**
     * One line naming what the character pass changed and where.
     *
     * @param fix what the pass changed; its {@code changed()} is already known to be true
     * @return the line, without a trailing newline
     */
    private static String describeCharacterFix(InvalidCharacters.Report fix)
    {
        return "**" + fix.describe() + " Positions (line:column): " + fix.positionsAsText() + "**"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Passes text about to be written through the character pass, read as the module reads it where
     * the text lands, and folds what it changed into the report of the whole call.
     * <p>
     * A fragment is not a module: it may begin inside a string literal - a line of a multi-line
     * literal, or the middle of one - and the characters that stand there are data. The state at the
     * point comes from the module text that precedes it.
     * </p>
     *
     * @param text the text about to be written; may be <code>null</code>
     * @param contextBefore the module text that stands before the point where the text lands; empty
     *            for a text that stands for the whole module
     * @param enabled the caller's {@code normalizeInvalidCharacters} switch
     * @param target the report of the whole call, which what was changed is folded into
     * @param part the name the positions are measured in, or <code>null</code> when the text is the
     *            whole of what is written
     * @return the text to write
     */
    private static String normalizeWhereWritten(String text, String contextBefore, boolean enabled,
        InvalidCharacters.Report target, String part)
    {
        if (text == null || !enabled)
            return text;
        InvalidCharacters.Report fix = InvalidCharacters.normalize(text,
            InvalidCharacters.stateOf(contextBefore));
        target.merge(part, fix);
        return fix.changed() ? fix.text : text;
    }

    /**
     * The module text that stands before one of its lines.
     *
     * @param lines the module as it stands
     * @param beforeLine how many of its lines stand before the point, counted from zero
     * @return those lines joined by newlines and closed by one, so that the text ends at the start
     *         of a line; an empty string when no line stands before
     */
    private static String moduleTextBefore(List<String> lines, int beforeLine)
    {
        if (beforeLine <= 0)
            return ""; //$NON-NLS-1$
        return String.join("\n", lines.subList(0, Math.min(beforeLine, lines.size()))) + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Matches the line that opens a method, an asynchronous one included, in either language.
     */
    private static final Pattern WHOLE_METHOD_START = Pattern.compile(
        "^\\s*(?:(?:\u0410\u0441\u0438\u043D\u0445|Async)\\s+)?(?:\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430|\u0424\u0443\u043D\u043A\u0446\u0438\u044F|Procedure|Function)\\s+\\S+?\\s*\\(", //$NON-NLS-1$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

    /**
     * The lines of an insert, with one empty line added on each side where a whole method would
     * otherwise touch the module's code.
     * <p>
     * A whole method is text that, blank lines at its edges aside, begins with a header comment, a
     * compile directive or the line that opens a method, holds that opening line, and ends with the
     * line that closes a method. A side is taken when the module has a line there and the line is
     * not blank; the start and the end of the file are not taken. An insert that already begins or
     * ends with a blank line keeps that side as it is, and any other text is returned as split.
     * </p>
     *
     * @param source the inserted text, normalised to {@code \n}
     * @param lineBefore the module line just above the insert, or {@code null} at the start of the file
     * @param lineAfter the module line just below the insert, or {@code null} at the end of the file
     * @return the lines to insert
     */
    static List<String> separatedInsert(String source, String lineBefore, String lineAfter)
    {
        List<String> lines = splitSourceLines(source);
        if (!isWholeMethod(lines))
            return lines;
        List<String> result = new ArrayList<>(lines);
        if (isTaken(lineBefore) && !lines.get(0).trim().isEmpty())
            result.add(0, ""); //$NON-NLS-1$
        if (isTaken(lineAfter) && !lines.get(lines.size() - 1).trim().isEmpty())
            result.add(""); //$NON-NLS-1$
        return result;
    }

    /**
     * Whether a module line next to an insert is code the insert would touch.
     *
     * @param line the neighbouring line, or {@code null} past an end of the file
     * @return {@code true} when the line exists and is not blank
     */
    private static boolean isTaken(String line)
    {
        return line != null && !line.trim().isEmpty();
    }

    /**
     * Whether inserted lines are one or more whole methods.
     *
     * @param lines the inserted lines
     * @return {@code true} when, blank edges aside, they open with a comment, a directive or a method
     *         opening, hold a method opening and close with a method end
     */
    private static boolean isWholeMethod(List<String> lines)
    {
        int first = 0;
        while (first < lines.size() && lines.get(first).trim().isEmpty())
            first++;
        int last = lines.size() - 1;
        while (last >= first && lines.get(last).trim().isEmpty())
            last--;
        if (first > last || !BslModuleAccess.METHOD_END_PATTERN.matcher(lines.get(last)).find())
            return false;
        String opening = lines.get(first).trim();
        if (!opening.startsWith("//") && !opening.startsWith("&") //$NON-NLS-1$ //$NON-NLS-2$
            && !WHOLE_METHOD_START.matcher(opening).find())
            return false;
        for (int i = first; i <= last; i++)
        {
            if (WHOLE_METHOD_START.matcher(lines.get(i)).find())
                return true;
        }
        return false;
    }

    /**
     * Splits a source string into lines. A trailing newline does not produce an extra empty entry.
     *
     * @param source the source (assumed already normalised to {@code \n})
     * @return the lines, never {@code null}
     */
    private static List<String> splitSourceLines(String source)
    {
        if (source.isEmpty())
            return new ArrayList<>();
        String[] parts = source.split("\n", -1); //$NON-NLS-1$
        List<String> lines = new ArrayList<>(Arrays.asList(parts));
        if (source.endsWith("\n") && lines.size() > 1 && lines.get(lines.size() - 1).isEmpty()) //$NON-NLS-1$
            lines.remove(lines.size() - 1);
        return lines;
    }

    /**
     * Counts non-overlapping occurrences of {@code search} inside {@code text}.
     *
     * @param text haystack
     * @param search needle
     * @return the count
     */
    private static int countOccurrences(String text, String search)
    {
        int count = 0;
        int idx = 0;
        while (true)
        {
            int hit = text.indexOf(search, idx);
            if (hit < 0)
                break;
            count++;
            idx = hit + 1;
        }
        return count;
    }

    /**
     * Does the first non-blank line of {@code src} start with {@code //}?
     *
     * @param src source (any line endings)
     * @return true when the first non-blank line is a comment; false on null or all-blank input
     */
    private static boolean firstNonBlankIsComment(String src)
    {
        if (src == null)
            return false;
        String[] lines = src.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        for (String line : lines)
        {
            String t = line.trim();
            if (t.isEmpty())
                continue;
            return t.startsWith("//"); //$NON-NLS-1$
        }
        return false;
    }

    /**
     * Extends {@code start} upward over the contiguous {@code //} header-comment block directly
     * above it. A blank line between the comment and {@code start} stops the walk, so a
     * blank-separated section/region comment is never swallowed.
     *
     * @param lines the module lines
     * @param start the starting line index
     * @return the new start index (possibly the same)
     */
    private static int includeLeadingCommentBlock(List<String> lines, int start)
    {
        int s = start;
        for (int k = start - 1; k >= 0; k--)
        {
            if (lines.get(k).trim().startsWith("//")) //$NON-NLS-1$
                s = k;
            else
                break;
        }
        return s;
    }

    /**
     * Finds the inclusive span {@code [start, end]} of the method named {@code methodName} (matched
     * case-insensitively), including any preceding {@code &} compile-pragmas ({@code &НаКлиенте}
     * / {@code &НаСервере}). {@code #} region / preprocessor directives are NOT included - they
     * are structural and belong to the surrounding code, not the method.
     *
     * @param originalLines the module lines
     * @param methodName the method name to look for
     * @return {@code {start, end}} inclusive, or {@code null} when not found / unterminated
     */
    private static int[] findMethodSpan(List<String> originalLines, String methodName)
    {
        int total = originalLines.size();
        int methodStart = -1;
        for (int i = 0; i < total; i++)
        {
            Matcher m = BslModuleAccess.METHOD_START_PATTERN.matcher(originalLines.get(i));
            if (m.find() && m.group(1) != null && m.group(1).equalsIgnoreCase(methodName))
            {
                methodStart = i;
                break;
            }
        }
        if (methodStart < 0)
            return null;
        int directiveStart = methodStart;
        for (int k = methodStart - 1; k >= 0; k--)
        {
            String prevLine = originalLines.get(k).trim();
            // Only & compile pragmas (&НаКлиенте / &НаСервере / ...) are attached to
            // a method and travel with it. A # line is structural - a region directive
            // (#Область / #КонецОбласти) or a preprocessor block (#Если / #Тогда /
            // #КонецЕсли) - and belongs to the surrounding code: grabbing it would
            // delete the line and leave its closing half orphaned (row 41:
            // replace_method on the first method of a region ate the #Область line
            // and broke the region balance).
            if (prevLine.startsWith("&")) //$NON-NLS-1$
                directiveStart = k;
            else if (prevLine.isEmpty())
                continue;
            else
                break;
        }
        methodStart = directiveStart;
        for (int i = methodStart + 1; i < total; i++)
        {
            if (BslModuleAccess.METHOD_END_PATTERN.matcher(originalLines.get(i)).find())
                return new int[] {methodStart, i};
        }
        return null;
    }

    /**
     * Atomic multi-method replace. All-or-nothing: if any target is missing, the spec is malformed,
     * or two targets overlap, an error is returned and the caller writes nothing.
     *
     * @param originalLines the current module
     * @param methodsJson JSON array of {@code {methodName, source}} objects (aliases supported)
     * @param normalizeInvalidCharacters whether each entry's source is passed through
     *        {@link InvalidCharacters}
     * @param characterFix collects what that pass changed, per method
     * @return either the new lines or an error
     */
    private static ReplaceMethodsResult applyReplaceMethods(List<String> originalLines,
        String methodsJson, boolean normalizeInvalidCharacters, InvalidCharacters.Report characterFix)
    {
        if (methodsJson == null || methodsJson.trim().isEmpty())
        {
            return ReplaceMethodsResult.error(
                "Error: replaceMethods needs a 'methods' JSON array " //$NON-NLS-1$
                    + "[{\"methodName\":\"X\",\"source\":\"...\"}, ...]"); //$NON-NLS-1$
        }
        JsonArray arr;
        try
        {
            JsonElement parsed = JsonParser.parseString(methodsJson);
            if (!parsed.isJsonArray())
                return ReplaceMethodsResult.error("Error: 'methods' has to be a JSON array"); //$NON-NLS-1$
            arr = parsed.getAsJsonArray();
        }
        catch (Exception e)
        {
            return ReplaceMethodsResult
                .error("Error: 'methods' failed to parse as JSON: " + e.getMessage()); //$NON-NLS-1$
        }
        if (arr.size() == 0)
            return ReplaceMethodsResult.error("Error: 'methods' array has no entries"); //$NON-NLS-1$

        // Resolve every entry BEFORE touching anything.
        List<int[]> spans = new ArrayList<>();
        List<List<String>> sources = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (int i = 0; i < arr.size(); i++)
        {
            if (!arr.get(i).isJsonObject())
                return ReplaceMethodsResult.error("Error: methods[" + i + "] must be an object shaped " //$NON-NLS-1$ //$NON-NLS-2$
                    + "{methodName, source}"); //$NON-NLS-1$
            JsonObject obj = arr.get(i).getAsJsonObject();
            String name = memberString(obj, "methodName", "name"); //$NON-NLS-1$ //$NON-NLS-2$
            String src = memberString(obj, "source", "content", "sourceCode", "code", "text"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            if (name == null || name.trim().isEmpty())
                return ReplaceMethodsResult
                    .error("Error: methods[" + i + "] has no 'methodName'"); //$NON-NLS-1$ //$NON-NLS-2$
            if (src == null)
                return ReplaceMethodsResult.error(
                    "Error: methods[" + i + "] ('" + name + "') has no 'source'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (src.trim().isEmpty())
                return ReplaceMethodsResult.error("Error: methods[" + i + "] ('" + name //$NON-NLS-1$ //$NON-NLS-2$
                    + "') has an empty source - replaceMethods swaps out a method's body, " //$NON-NLS-1$
                    + "it will not delete a method"); //$NON-NLS-1$
            if (src.length() > MAX_SOURCE_LENGTH)
                return ReplaceMethodsResult
                    .error("Error: methods[" + i + "] source is longer than the maximum allowed"); //$NON-NLS-1$ //$NON-NLS-2$

            int[] span = findMethodSpan(originalLines, name.trim());
            if (span == null)
            {
                missing.add(name.trim());
                continue;
            }
            src = normalizeWhereWritten(src, moduleTextBefore(originalLines, span[0]),
                normalizeInvalidCharacters, characterFix, name.trim());
            if (firstNonBlankIsComment(src))
                span[0] = includeLeadingCommentBlock(originalLines, span[0]);
            spans.add(span);
            sources.add(splitSourceLines(src.replace("\r\n", "\n").replace("\r", "\n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            names.add(name.trim());
        }
        if (!missing.isEmpty())
        {
            return ReplaceMethodsResult.error("Error: method(s) missing from the module: " //$NON-NLS-1$
                + String.join(", ", missing) + " - nothing was written"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        // Apply replacements left-to-right (ascending start), rejecting overlaps.
        Integer[] order = new Integer[spans.size()];
        for (int i = 0; i < order.length; i++)
            order[i] = i;
        Arrays.sort(order, (a, b) -> Integer.compare(spans.get(a)[0], spans.get(b)[0]));

        List<String> newLines = new ArrayList<>();
        int cursor = 0;
        int prevEnd = -1;
        for (Integer oi : order)
        {
            int idx = oi;
            int start = spans.get(idx)[0];
            int end = spans.get(idx)[1];
            if (start <= prevEnd)
            {
                return ReplaceMethodsResult.error(
                    "Error: overlapping or duplicate target method '" + names.get(idx) //$NON-NLS-1$
                        + "' - nothing was written"); //$NON-NLS-1$
            }
            newLines.addAll(originalLines.subList(cursor, start));
            newLines.addAll(sources.get(idx));
            cursor = end + 1;
            prevEnd = end;
        }
        if (cursor < originalLines.size())
            newLines.addAll(originalLines.subList(cursor, originalLines.size()));
        return ReplaceMethodsResult.ok(newLines);
    }

    /**
     * Reads the first present key (in order) from a JSON object as a string.
     *
     * @param obj the object
     * @param keys candidate key names in priority order
     * @return the value, or {@code null} when no candidate is a string primitive
     */
    private static String memberString(JsonObject obj, String... keys)
    {
        for (String k : keys)
        {
            if (obj.has(k) && obj.get(k).isJsonPrimitive())
                return obj.get(k).getAsString();
        }
        return null;
    }

    // -- = --
    // Copying methods from another module
    // -- = --

    /**
     * Reads the names a copy request asks for, refusing a list the wire contract does not cover.
     * <p>
     * The list is checked before any module is resolved, so a malformed call touches no project and
     * reads no text. Duplicates are refused rather than collapsed: two copies of one method would
     * either be a mistake or a module a runtime rejects for declaring a name twice.
     * </p>
     *
     * @param raw the JSON array as the caller sent it; may be <code>null</code>
     * @param names receives the names, in request order
     * @return the refusal, or <code>null</code> when the list is valid
     */
    private static String readCopyNames(String raw, List<String> names)
    {
        if (raw == null || raw.trim().isEmpty())
        {
            return "Error: copyMethods needs a 'methodNames' JSON array of 1 to " //$NON-NLS-1$
                + MAX_COPY_METHODS + " names, e.g. [\"Build\",\"Apply\"]"; //$NON-NLS-1$
        }
        JsonArray array;
        try
        {
            JsonElement parsed = JsonParser.parseString(raw.trim());
            if (!parsed.isJsonArray())
            {
                return "Error: 'methodNames' has to be a JSON array of method names, " //$NON-NLS-1$
                    + "e.g. [\"Build\",\"Apply\"]"; //$NON-NLS-1$
            }
            array = parsed.getAsJsonArray();
        }
        catch (Exception e)
        {
            return "Error: 'methodNames' failed to parse as JSON: " + e.getMessage(); //$NON-NLS-1$
        }
        if (array.size() == 0)
        {
            return "Error: 'methodNames' array has no entries"; //$NON-NLS-1$
        }
        if (array.size() > MAX_COPY_METHODS)
        {
            return "Error: 'methodNames' holds " + array.size() + " names; one call copies at most " //$NON-NLS-1$ //$NON-NLS-2$
                + MAX_COPY_METHODS + ". Split the copy across more than one call."; //$NON-NLS-1$
        }
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < array.size(); i++)
        {
            JsonElement element = array.get(i);
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
            {
                return "Error: methodNames[" + i + "] is not a string - every entry names one method"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            String name = element.getAsString().trim();
            if (name.isEmpty())
            {
                return "Error: methodNames[" + i + "] is empty"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (!seen.add(name.toLowerCase(Locale.ROOT)))
            {
                return "Error: 'methodNames' names '" + name //$NON-NLS-1$
                    + "' twice (names match ignoring case)"; //$NON-NLS-1$
            }
            names.add(name);
        }
        return null;
    }

    /**
     * Copies named methods from a source module into the target module's text.
     * <p>
     * The source is read inside EDT and its text never leaves it: the caller names methods, not
     * lines. Every way this can end is decided before a line is added - a name the source does not
     * hold is reported and skipped, a name the source declares twice is refused as ambiguous
     * because the copy cannot guess which one was meant, an unterminated method is refused because
     * its span cannot be cut, and a name the target already declares refuses the whole call, since
     * a module with two methods of one name is rejected by the runtime. A copy that finds nothing at
     * all is a refusal, not a success with an empty list.
     * </p>
     * <p>
     * Each copied method carries its own attached {@code //} description and {@code &} directives;
     * the block is appended the way {@code append} mode appends a whole method, so it arrives
     * separated from the code above it. The result then walks the rest of the writer's road: the
     * preview, the syntax check, the shrink guard, the provider and the hash.
     * </p>
     *
     * @param project the project the target module belongs to
     * @param originalLines the target module as it stands
     * @param sourceProjectName the project the source module belongs to; blank means the target's
     * @param targetModulePath the target path, for the conflict message
     * @param sourceModulePath the source path under {@code src/}
     * @param methodNamesJson the JSON array of names
     * @param normalizeInvalidCharacters whether the copied text passes through the character pass
     * @param characterFix collects what that pass changed
     * @return the result: the new lines with the names copied and missing, or a refusal
     */
    private static CopyResult applyCopyMethods(IProject project, List<String> originalLines,
        String sourceProjectName, String targetModulePath, String sourceModulePath,
        String methodNamesJson, boolean normalizeInvalidCharacters,
        InvalidCharacters.Report characterFix)
    {
        List<String> names = new ArrayList<>();
        String nameProblem = readCopyNames(methodNamesJson, names);
        if (nameProblem != null)
        {
            return CopyResult.error(nameProblem);
        }
        if (sourceModulePath == null || sourceModulePath.trim().isEmpty())
        {
            return CopyResult.error("Error: sourceModulePath must be supplied for copyMethods mode - " //$NON-NLS-1$
                + "the module the methods are copied from."); //$NON-NLS-1$
        }
        String sourcePath = sourceModulePath.trim();
        while (sourcePath.regionMatches(true, 0, "src/", 0, 4) //$NON-NLS-1$
            || sourcePath.regionMatches(true, 0, "src\\", 0, 4)) //$NON-NLS-1$
        {
            sourcePath = sourcePath.substring(4);
        }
        if (sourcePath.indexOf('\\') >= 0)
        {
            return CopyResult.error("Error: sourceModulePath has to use forward slashes. The same " //$NON-NLS-1$
                + "path is '" + sourcePath.replace('\\', '/') + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (sourcePath.contains("..")) //$NON-NLS-1$
        {
            return CopyResult.error("Error: sourceModulePath is not allowed to contain '..'"); //$NON-NLS-1$
        }
        if (!sourcePath.endsWith(".bsl")) //$NON-NLS-1$
        {
            return CopyResult.error("Error: sourceModulePath is a path to a .bsl file inside the " //$NON-NLS-1$
                + "source project, such as CommonModules/<name>/Module.bsl. Got '" + sourcePath + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }

        IProject sourceProject = project;
        String sourceOwner = sourceProjectName == null ? null : sourceProjectName.trim();
        if (sourceOwner != null && !sourceOwner.isEmpty())
        {
            sourceProject = ProjectResolver.resolve(sourceOwner);
            if (sourceProject == null)
            {
                return CopyResult.error("Error: " + ProjectResolver.describeNotFound(sourceOwner)); //$NON-NLS-1$
            }
        }
        IFile sourceFile = sourceProject.getFile(new Path("src").append(sourcePath)); //$NON-NLS-1$
        ModuleTextSelection selection =
            ModuleTextSelection.select(sourceProject, sourcePath, sourceFile);
        if (selection.isAbsent())
        {
            return CopyResult.error("Error: no such module: src/" + sourcePath + " in project " //$NON-NLS-1$ //$NON-NLS-2$
                + sourceProject.getName() + ". Expected a path like " //$NON-NLS-1$
                + "'CommonModules/ModuleName/Module.bsl'. Nothing was written."); //$NON-NLS-1$
        }
        List<String> sourceLines;
        try
        {
            sourceLines = selection.lines();
        }
        catch (Exception e)
        {
            return CopyResult.error("Error: could not read the source module src/" + sourcePath //$NON-NLS-1$
                + ": " + TextSuggest.safeMessage(e) + ". Nothing was written."); //$NON-NLS-1$ //$NON-NLS-2$
        }

        Map<String, List<Integer>> sourceDeclarations = declarationsOf(sourceLines);
        Map<String, String> targetDeclarations = new LinkedHashMap<>();
        for (Map.Entry<String, List<Integer>> entry : declarationsOf(originalLines).entrySet())
        {
            targetDeclarations.put(entry.getKey(),
                declaredName(originalLines.get(entry.getValue().get(0))));
        }

        List<int[]> spans = new ArrayList<>();
        List<String> found = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<String> ambiguous = new ArrayList<>();
        List<String> unterminated = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        for (String name : names)
        {
            String key = name.toLowerCase(Locale.ROOT);
            List<Integer> declarations = sourceDeclarations.get(key);
            if (declarations == null)
            {
                missing.add(name);
                continue;
            }
            if (declarations.size() > 1)
            {
                ambiguous.add(name);
                continue;
            }
            String declared = declaredName(sourceLines.get(declarations.get(0)));
            String targetName = targetDeclarations.get(key);
            if (targetName != null)
            {
                conflicts.add(targetName);
                continue;
            }
            int[] span = findMethodSpan(sourceLines, declared);
            if (span == null)
            {
                unterminated.add(declared);
                continue;
            }
            spans.add(span);
            found.add(declared);
        }
        if (!ambiguous.isEmpty())
        {
            return CopyResult.error("Error: the source module src/" + sourcePath //$NON-NLS-1$
                + " declares " + String.join(", ", ambiguous) //$NON-NLS-1$
                + " more than once, so the copy cannot tell which method was meant. Nothing was " //$NON-NLS-1$
                + "written."); //$NON-NLS-1$
        }
        if (!unterminated.isEmpty())
        {
            return CopyResult.error("Error: the source module src/" + sourcePath //$NON-NLS-1$
                + " has no EndProcedure/EndFunction that closes " //$NON-NLS-1$
                + String.join(", ", unterminated) //$NON-NLS-1$
                + ", so its span cannot be cut. Nothing was written."); //$NON-NLS-1$
        }
        if (!conflicts.isEmpty())
        {
            return CopyResult.error("Error: src/" + targetModulePath //$NON-NLS-1$
                + " already declares " + String.join(", ", conflicts) //$NON-NLS-1$
                + " - a module with two methods of one name is rejected by the runtime, and the copy " //$NON-NLS-1$
                + "does not overwrite the method the target already has. Rename the target's method, " //$NON-NLS-1$
                + "or copy a different one. Nothing was written."); //$NON-NLS-1$
        }
        if (found.isEmpty())
        {
            return CopyResult.error("Error: none of the requested methods exist in src/" + sourcePath //$NON-NLS-1$
                + " (" + String.join(", ", missing) + "). Nothing was copied and nothing was written."); //$NON-NLS-1$ //$NON-NLS-2$
        }

        List<String> block = new ArrayList<>();
        for (int[] span : spans)
        {
            int start = includeLeadingCommentBlock(sourceLines, span[0]);
            if (!block.isEmpty())
            {
                block.add(""); //$NON-NLS-1$
            }
            block.addAll(sourceLines.subList(start, span[1] + 1));
        }
        String copiedText = String.join("\n", block); //$NON-NLS-1$
        if (copiedText.length() > MAX_SOURCE_LENGTH)
        {
            return CopyResult.error("Error: the copied methods are longer than the maximum one " //$NON-NLS-1$
                + "write allows (" + MAX_SOURCE_LENGTH + " characters). Copy fewer methods per call. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Nothing was written."); //$NON-NLS-1$
        }
        String normalized = normalizeWhereWritten(copiedText,
            moduleTextBefore(originalLines, originalLines.size()), normalizeInvalidCharacters,
            characterFix, "copy"); //$NON-NLS-1$
        List<String> newLines = new ArrayList<>(originalLines);
        newLines.addAll(separatedInsert(normalized,
            originalLines.isEmpty() ? null : originalLines.get(originalLines.size() - 1), null));
        return CopyResult.ok(newLines, found, missing);
    }

    /**
     * The method names a module declares, keyed by the lower-cased name, with every declaration
     * line in source order. A name declared twice answers two entries, which is what makes an
     * ambiguous copy a refusal rather than a guess.
     *
     * @param lines the module lines
     * @return the declarations; empty when the module declares nothing
     */
    private static Map<String, List<Integer>> declarationsOf(List<String> lines)
    {
        Map<String, List<Integer>> declarations = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++)
        {
            String name = declaredName(lines.get(i));
            if (name == null)
            {
                continue;
            }
            declarations.computeIfAbsent(name.toLowerCase(Locale.ROOT), key -> new ArrayList<>())
                .add(Integer.valueOf(i));
        }
        return declarations;
    }

    /**
     * The method a line declares, in the spelling the module uses.
     *
     * @param line one module line
     * @return the name, or <code>null</code> when the line declares no method
     */
    private static String declaredName(String line)
    {
        Matcher matcher = BslModuleAccess.METHOD_START_PATTERN.matcher(line);
        if (!matcher.find())
        {
            return null;
        }
        String name = matcher.group(1);
        return name == null || name.isEmpty() ? null : name;
    }

    /**
     * Names what a copy copied and what it could not find, in the response's front matter.
     *
     * @param fm the front matter being built
     * @param copied the names copied, in request order
     * @param missing the names the source does not hold
     */
    private static void putCopyNames(YamlFrontMatter fm, List<String> copied, List<String> missing)
    {
        fm.put("copiedMethods", String.join(", ", copied)); //$NON-NLS-1$ //$NON-NLS-2$
        if (!missing.isEmpty())
        {
            fm.put("missingMethods", String.join(", ", missing)); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Names what a copy took and what it could not find, in the answer's body.
     *
     * @param body the body being built
     * @param copied the names copied, in request order
     * @param missing the names the source does not hold
     * @param preview whether the answer is a preview, which has copied nothing yet
     */
    private static void appendCopyNotes(StringBuilder body, List<String> copied,
        List<String> missing, boolean preview)
    {
        body.append(preview ? "\n\n**Methods this copy would take (" : "\n\n**Copied methods (") //$NON-NLS-1$ //$NON-NLS-2$
            .append(copied.size()).append("): ").append(String.join(", ", copied)).append("**"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (!missing.isEmpty())
        {
            body.append("\n\n**Not found in the source module, so not copied: ") //$NON-NLS-1$
                .append(String.join(", ", missing)).append("**"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Outcome of {@link #applyCopyMethods}: the new target text with what was copied, or a refusal.
     */
    private static final class CopyResult
    {
        final List<String> newLines;
        final List<String> copied;
        final List<String> missing;
        final String error;

        private CopyResult(List<String> newLines, List<String> copied, List<String> missing,
            String error)
        {
            this.newLines = newLines;
            this.copied = copied;
            this.missing = missing;
            this.error = error;
        }

        static CopyResult error(String message)
        {
            return new CopyResult(null, new ArrayList<>(), new ArrayList<>(), message);
        }

        static CopyResult ok(List<String> lines, List<String> copied, List<String> missing)
        {
            return new CopyResult(lines, copied, missing, null);
        }
    }

    /**
     * Probes the file's first three bytes for a UTF-8 BOM. On any read failure, assumes the BOM is
     * present (BSL files conventionally carry one).
     *
     * @param file the file (must exist)
     * @return true when a BOM is detected (or on read error)
     */
    private boolean detectBom(IFile file)
    {
        try (InputStream is = file.getContents();
            BufferedInputStream bis = new BufferedInputStream(is))
        {
            byte[] bom = new byte[3];
            int read = bis.read(bom);
            return read == 3 && (bom[0] & 0xFF) == 0xEF && (bom[1] & 0xFF) == 0xBB
                && (bom[2] & 0xFF) == 0xBF;
        }
        catch (Exception e)
        {
            return true;
        }
    }

    /**
     * Writes the lines to the file, always terminating the content with a newline and preserving
     * (or adding) a UTF-8 BOM.
     * <p>
     * Reading normalises the module to {@code \n} so the editing above can address lines in one
     * form; this is where that is undone. Joining with {@code \n} and stopping there would convert
     * every module the plugin touches to LF while its neighbours stay CRLF - see
     * {@link LineDelimiters}.
     * </p>
     *
     * @param file target file
     * @param lines lines to write, joined with the delimiter the file already uses
     * @param withBom whether to prepend the BOM
     * @param fileExists whether the file already exists (create vs. setContents)
     * @return <code>false</code> when the file already holds exactly these bytes and was left
     *     untouched, <code>true</code> when it was written
     * @throws Exception on any I/O or workspace failure
     */
    private boolean writeFile(IFile file, List<String> lines, boolean withBom, boolean fileExists)
        throws Exception
    {
        String content = String.join("\n", lines); //$NON-NLS-1$
        if (!content.endsWith("\n")) //$NON-NLS-1$
            content = content + "\n"; //$NON-NLS-1$
        // Rewrite the assembled text rather than joining with the delimiter directly: a caller can
        // hand in a line that carries its own breaks, and joining would leave those behind as LF.
        content = LineDelimiters.rewrite(content, LineDelimiters.of(file));
        byte[] contentBytes = content.getBytes("UTF-8"); //$NON-NLS-1$
        byte[] output;
        if (withBom)
        {
            output = new byte[UTF8_BOM.length + contentBytes.length];
            System.arraycopy(UTF8_BOM, 0, output, 0, UTF8_BOM.length);
            System.arraycopy(contentBytes, 0, output, UTF8_BOM.length, contentBytes.length);
        }
        else
        {
            output = contentBytes;
        }
        if (fileExists && holdsExactly(file, output))
        {
            return false;
        }
        try (InputStream stream = new ByteArrayInputStream(output))
        {
            if (fileExists)
                file.setContents(stream, IResource.FORCE | IResource.KEEP_HISTORY, null);
            else
            {
                createParentFolders(file);
                file.create(stream, true, null);
            }
        }
        return true;
    }

    /**
     * Whether the file holds exactly the given bytes, both on disk and in the workspace.
     * <p>
     * A file out of sync with the workspace counts as different: its disk bytes may already be
     * the new text while the workspace and the EDT model still hold the old one, and only the
     * write brings them together. A file that cannot be read counts as different too, so the
     * write goes ahead as it did before.
     * </p>
     *
     * @param file the module file
     * @param bytes the content about to be written
     * @return <code>true</code> when the file is in sync and its content equals the bytes
     */
    private static boolean holdsExactly(IFile file, byte[] bytes)
    {
        if (!file.isSynchronized(IResource.DEPTH_ZERO))
        {
            return false;
        }
        try (InputStream in = file.getContents(true))
        {
            return Arrays.equals(in.readAllBytes(), bytes);
        }
        catch (Exception e)
        {
            Activator.logDebug("Could not compare " + file.getFullPath() + " before writing: " + e); //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }
    }

    /**
     * Recursively creates the parent folders of {@code file} as workspace IFolders.
     *
     * @param file the file whose parents are needed
     * @throws Exception on any workspace failure
     */
    private void createParentFolders(IFile file) throws Exception
    {
        IFolder parent = (IFolder)file.getParent();
        createFolder(parent);
    }

    /**
     * Recursively creates a folder and its ancestors.
     *
     * @param folder the folder to create
     * @throws Exception on any workspace failure
     */
    private void createFolder(IFolder folder) throws Exception
    {
        if (folder.exists())
            return;
        if (folder.getParent() instanceof IFolder && !folder.getParent().exists())
            createFolder((IFolder)folder.getParent());
        folder.create(true, true, null);
    }

    /**
     * Flushes the BM index for the written module so subsequent EDT-side reads see the new content.
     *
     * @param project the project
     * @param moduleFqn the module FQN (may be null/empty - skip)
     * @return the persistence outcome
     */
    private PersistenceResult forceExportModule(IProject project, String moduleFqn)
    {
        long start = System.currentTimeMillis();
        PersistenceResult result = new PersistenceResult();
        if (project == null || moduleFqn == null || moduleFqn.isEmpty())
        {
            result.ok = false;
            result.elapsedMs = System.currentTimeMillis() - start;
            result.detail = "skipped: project or moduleFqn was unavailable"; //$NON-NLS-1$
            return result;
        }
        IBmModelManager mgr = Activator.getDefault().getBmModelManager();
        if (mgr == null)
        {
            result.ok = false;
            result.elapsedMs = System.currentTimeMillis() - start;
            result.detail = "skipped: no IBmModelManager instance was available"; //$NON-NLS-1$
            return result;
        }
        BmExportHelper.Result r = BmExportHelper.forceExportAndWait(mgr, project, moduleFqn);
        result.ok = r.isOk() && !r.syncFlushPending;
        result.elapsedMs = r.totalMs;
        if (r.error != null)
            result.detail = r.error;
        else if (r.syncFlushPending)
        {
            result.detail = "forceExport succeeded, but the BM index sync did not confirm within the " //$NON-NLS-1$
                + "wait budget - the module change is already committed to BM and the save is wrapping " //$NON-NLS-1$
                + "up in the background. The .bsl file on disk already reflects it; subsequent " //$NON-NLS-1$
                + "EDT-side reads (validation / F7 / deploy) may lag briefly."; //$NON-NLS-1$
        }
        else if (!r.waitComputationOk)
        {
            result.detail = "forceExport succeeded, but waitComputation timed out (" + r.waitComputationMs //$NON-NLS-1$
                + " ms)"; //$NON-NLS-1$
        }
        return result;
    }

    /**
     * Derives the module FQN used to look up markers, preferring an explicit {@code objectName}.
     *
     * @param objectName explicit FQN, may be null
     * @param modulePath path under src/, may be null
     * @return the FQN, or null when neither yields one
     */
    private static String resolveFqnForValidation(String objectName, String modulePath)
    {
        if (objectName != null && !objectName.isEmpty())
            return objectName;
        if (modulePath == null || modulePath.isEmpty())
            return null;
        String[] parts = modulePath.replace('\\', '/').split("/"); //$NON-NLS-1$ //$NON-NLS-2$
        if (parts.length < 2)
            return null;
        String dirName = parts[0];
        String namePart = parts[1];
        String typePart = MetadataTypeCatalog.getTypeByDirectoryName(dirName);
        if (typePart == null)
            return null;
        return typePart + "." + namePart; //$NON-NLS-1$
    }

    /**
     * The address the support question is asked about for this write.
     * <p>
     * The validation FQN names the object a modulePath or objectName spells, but the configuration
     * root's directory ({@code Configuration/*.bsl} - the session module and its kin) names no
     * object type, so the validation FQN comes back empty there. The root is a metadata object the
     * registry holds a record for, and a write into one of its modules is judged by that record, so
     * the guard's address falls back to the one-segment {@code Configuration} for it.
     * </p>
     *
     * @param objectName explicit FQN from the call, may be null
     * @param modulePath path under src/, used when objectName is absent
     * @return the address to judge, or <code>null</code> when the write names no metadata object
     */
    private static String guardFqnOf(String objectName, String modulePath)
    {
        String fqn = resolveFqnForValidation(objectName, modulePath);
        if (fqn != null)
        {
            return fqn;
        }
        if (objectName != null && !objectName.isEmpty() || modulePath == null || modulePath.isEmpty())
        {
            return null;
        }
        String dir = modulePath.replace('\\', '/').split("/")[0]; //$NON-NLS-1$ //$NON-NLS-2$
        return "Configuration".equalsIgnoreCase(dir) ? "Configuration" : null; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The refusal's structured tag as one line of fields, for the response front matter.
     *
     * @param verdict a blocked verdict carrying a tag
     * @return the fields as {@code key=value} pairs, or <code>null</code> when there is no tag
     */
    private static String supportLockAsText(MetadataGuards.Verdict verdict)
    {
        if (verdict.tag == null || verdict.tag.data.isEmpty())
        {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> field : verdict.tag.data.entrySet())
        {
            if (sb.length() > 0)
            {
                sb.append(' ');
            }
            sb.append(MarkdownContainment.data(field.getKey())).append('=')
                .append(MarkdownContainment.data(String.valueOf(field.getValue())));
        }
        return sb.toString();
    }

    /**
     * Collects EDT markers for the freshly written module, polling up to three times so the index
     * has time to publish.
     *
     * @param project the project
     * @param objectName explicit FQN, may be null
     * @param modulePath path under src/, used when objectName is null
     * @return grouped markers, or null when the marker manager / FQN is unavailable
     */
    private FileMarkers.Grouped collectValidation(IProject project, String objectName,
        String modulePath)
    {
        try
        {
            IMarkerManager markerManager = Activator.getDefault().getMarkerManager();
            if (markerManager == null)
                return null;
            String fqn = resolveFqnForValidation(objectName, modulePath);
            if (fqn == null || fqn.isEmpty())
                return null;
            List<FileMarkers.MarkerInfo> markers = null;
            for (int attempt = 0; attempt < 3; attempt++)
            {
                if (attempt > 0)
                {
                    try
                    {
                        Thread.sleep(300);
                    }
                    catch (InterruptedException ie)
                    {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                markers = FileMarkers.getMarkersByObjectPresentation(markerManager, project, fqn,
                    null, 200);
                if (!markers.isEmpty())
                    break;
            }
            return FileMarkers.groupBySeverity(markers != null ? markers : new ArrayList<>());
        }
        catch (Exception e)
        {
            Activator.logWarning("validateAfterWrite step was skipped: " + e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Builds a short human hint from the grouped marker counts.
     *
     * @param g the grouped markers
     * @return the hint, never {@code null}
     */
    private static String buildValidationHint(FileMarkers.Grouped g)
    {
        if (g.isEmpty())
            return "Nothing to flag"; //$NON-NLS-1$
        StringBuilder sb = new StringBuilder();
        if (g.errorCount() > 0)
            sb.append(g.errorCount()).append(" error(s) - resolve these first. "); //$NON-NLS-1$
        if (g.warningCount() > 0)
            sb.append(g.warningCount()).append(" warning(s) - worth reviewing. "); //$NON-NLS-1$
        if (g.codeStyleCount() > 0)
            sb.append(g.codeStyleCount()).append(" style suggestion(s) - take or leave. "); //$NON-NLS-1$
        return sb.toString().trim();
    }

    /**
     * Finds method names declared more than once (case-insensitive - BSL method names are).
     * Commented-out declarations do not match: the leading {@code //} breaks the anchor.
     *
     * @param lines the module lines
     * @return the duplicate names in first-seen order
     */
    private static List<String> findDuplicateMethods(List<String> lines)
    {
        Map<String, String> firstSeen = new LinkedHashMap<>();
        LinkedHashSet<String> dups = new LinkedHashSet<>();
        for (String line : lines)
        {
            Matcher m = BslModuleAccess.METHOD_START_PATTERN.matcher(line);
            if (m.find())
            {
                String name = m.group(1);
                if (name == null || name.isEmpty())
                    continue;
                String key = name.toLowerCase(Locale.ROOT);
                if (firstSeen.containsKey(key))
                    dups.add(firstSeen.get(key));
                else
                    firstSeen.put(key, name);
            }
        }
        return new ArrayList<>(dups);
    }

    /**
     * Appends a {@code ## Validation} section to the body.
     *
     * @param body the body builder
     * @param g the grouped markers
     */
    private void appendValidationSection(StringBuilder body, FileMarkers.Grouped g)
    {
        if (g.isEmpty())
        {
            body.append("\n\n## Validation Findings\n\nNothing to flag."); //$NON-NLS-1$
            return;
        }
        body.append("\n\n## Validation Findings\n"); //$NON-NLS-1$
        appendMarkerList(body, "Errors", g.errors); //$NON-NLS-1$
        appendMarkerList(body, "Warnings", g.warnings); //$NON-NLS-1$
        appendMarkerList(body, "Style notes", g.codeStyle); //$NON-NLS-1$
    }

    /**
     * Appends a titled marker list to the body.
     *
     * @param body the body builder
     * @param title section title
     * @param list markers
     */
    private void appendMarkerList(StringBuilder body, String title,
        List<FileMarkers.MarkerInfo> list)
    {
        if (list.isEmpty())
            return;
        body.append("\n### ").append(MarkdownContainment.data(title)) //$NON-NLS-1$
            .append(" (").append(list.size()).append(")\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (FileMarkers.MarkerInfo m : list)
        {
            body.append("- "); //$NON-NLS-1$
            if (m.line > 0)
                body.append("L").append(m.line).append(" "); //$NON-NLS-1$ //$NON-NLS-2$
            body.append(MarkdownContainment.data(m.message));
            if (m.checkId != null && !m.checkId.isEmpty())
                body.append(" `").append(m.checkId).append("`"); //$NON-NLS-1$ //$NON-NLS-2$
            body.append("\n"); //$NON-NLS-1$
        }
    }

    /**
     * Normalises line endings and strips trailing CR/LF only (not spaces/tabs - the actualBlock
     * keeps meaningful trailing whitespace on its last line, so stripping it here would make the
     * comparison asymmetric).
     *
     * @param s raw expected text
     * @return the normalised text
     */
    private static String normalizeForCompare(String s)
    {
        String n = s.replace("\r\n", "\n").replace("\r", "\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        while (n.endsWith("\n") || n.endsWith("\r")) //$NON-NLS-1$ //$NON-NLS-2$
            n = n.substring(0, n.length() - 1);
        return n;
    }

    /**
     * Builds the verbatim "stale line numbers" error for the {@code replaceLines} drift guard.
     *
     * @param lineFrom 1-based start
     * @param lineTo 1-based end
     * @param expected the expected block (already normalised)
     * @param actual the actual block
     * @return the multi-line error string
     */
    private static String lineDriftError(int lineFrom, int lineTo, String expected, String actual)
    {
        return "Error: expectedText no longer matches what is currently on lines " + lineFrom //$NON-NLS-1$
            + "-" + lineTo + ". The module changed since you last read it (so the line numbers are stale) - the " //$NON-NLS-1$ //$NON-NLS-2$
            + "replaceLines edit was REJECTED to avoid overwriting the wrong lines. Re-read the " //$NON-NLS-1$
            + "module (get_module_structure / read_module_source / read_method_source), then retry " //$NON-NLS-1$
            + "with fresh line numbers and expectedText.\n" //$NON-NLS-1$
            + "--- expected (" + countLines(expected) + " lines) ---\n" //$NON-NLS-1$ //$NON-NLS-2$
            + truncateForError(expected) + "\n" //$NON-NLS-1$
            + "--- actual (" + countLines(actual) + " lines) ---\n" //$NON-NLS-1$ //$NON-NLS-2$
            + truncateForError(actual);
    }

    /**
     * Counts the lines in a string (an empty string is zero lines; otherwise one plus the number of
     * newlines).
     *
     * @param s the string
     * @return the line count
     */
    private static int countLines(String s)
    {
        if (s.isEmpty())
            return 0;
        int n = 1;
        for (int i = 0; i < s.length(); i++)
        {
            if (s.charAt(i) == '\n')
                n++;
        }
        return n;
    }

    /**
     * Truncates a string to 600 chars, appending a "+N more chars" note when it exceeds that.
     *
     * @param s the string
     * @return the original, or a truncated form with a suffix
     */
    private static String truncateForError(String s)
    {
        final int max = 600;
        if (s.length() <= max)
            return s;
        return s.substring(0, max) + "\n... [+" + (s.length() - max) + " more characters truncated]"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Outcome of {@link #applyReplaceMethods(List, String)}: either the new lines or an error.
     */
    private static final class ReplaceMethodsResult
    {
        final List<String> newLines;
        final String error;

        private ReplaceMethodsResult(List<String> newLines, String error)
        {
            this.newLines = newLines;
            this.error = error;
        }

        static ReplaceMethodsResult error(String msg)
        {
            return new ReplaceMethodsResult(null, msg);
        }

        static ReplaceMethodsResult ok(List<String> lines)
        {
            return new ReplaceMethodsResult(lines, null);
        }
    }

    /**
     * Puts on an answer where a provided module lives and what else its source says of it.
     *
     * @param fm the front matter
     * @param provided the module
     */
    private static void describeProvided(YamlFrontMatter fm, IModuleSource provided)
    {
        fm.put("source", provided.source()); //$NON-NLS-1$
        if (provided.containerPath() != null)
            fm.put("container", provided.containerPath()); //$NON-NLS-1$
        for (Map.Entry<String, String> field : provided.answerFields().entrySet())
            fm.put(field.getKey(), field.getValue());
    }

    /**
     * Outcome of {@link #forceExportModule(IProject, String)}: ok flag, elapsed time, optional
     * detail.
     */
    private static final class PersistenceResult
    {
        boolean ok;
        long elapsedMs;
        String detail;

        /**
         * The outcome of a write that has no index to flush.
         *
         * @param detail why there is none
         * @return an ok result carrying the reason
         */
        static PersistenceResult notApplicable(String detail)
        {
            PersistenceResult result = new PersistenceResult();
            result.ok = true;
            result.elapsedMs = 0;
            result.detail = detail;
            return result;
        }
    }
}
