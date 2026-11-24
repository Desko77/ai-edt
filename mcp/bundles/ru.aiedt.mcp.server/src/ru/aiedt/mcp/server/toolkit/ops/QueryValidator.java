/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.xtext.parser.IParseResult;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.ui.resource.IResourceSetProvider;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.IResourceValidator;
import org.eclipse.xtext.validation.Issue;

import com._1c.g5.v8.dt.ql.dcs.resource.QlDcsResource;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.ProjectStateGuard;
import ru.aiedt.mcp.server.support.QlValidator;
import ru.aiedt.mcp.server.support.QueryResultSchema;
import ru.aiedt.mcp.server.support.UiSync;

/**
 * Validates 1C:Enterprise query language text against the QlDcs parser bundled with EDT. Reports both
 * the syntax errors the parser raises and the semantic issues the validator finds, plus a curated set
 * of common-mistake hints. Optionally applies conservative typo fixes before validating.
 */
public class QueryValidator
    implements IMcpTool
{
    public static final String NAME = "validate_query"; //$NON-NLS-1$

    private static final URI QLDCS_LOOKUP_URI = URI.createURI("/nopr/querywizard_validate.qldcs"); //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Validate 1C query text in a project, returning syntax and semantic errors with " //$NON-NLS-1$
            + "line numbers. Run it before the query is executed against an infobase and before " //$NON-NLS-1$
            + "that query is written into code that executes it. dcsMode accepts data composition " //$NON-NLS-1$
            + "(DCS) query syntax. hints flags SQL keywords and УБЫВАНИЕ used instead of 1C QL, " //$NON-NLS-1$
            + "and is empty for a correct query. describeResult=true names each result table's " //$NON-NLS-1$
            + "columns and types; an asterisk expands to its fields."; //$NON-NLS-1$
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "Name of the EDT project to work in", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("queryText", //$NON-NLS-1$
                "Query text to validate (required). The full text of the 1C query, e.g. 'SELECT Ref " //$NON-NLS-1$
                    + "FROM Catalog.Products WHERE Description LIKE &SearchString'", //$NON-NLS-1$
                true)
            .booleanProperty("dcsMode", //$NON-NLS-1$
                "DCS (Data Composition System) mode. Set to true for queries used in data composition " //$NON-NLS-1$
                    + "schemas. Allows additional DCS-specific syntax. Default: false") //$NON-NLS-1$
            .booleanProperty("describeResult", //$NON-NLS-1$
                "Also report what the query returns: one entry per result table with its column " //$NON-NLS-1$
                    + "names and types, so you do not have to read them off the query text. " //$NON-NLS-1$
                    + "SELECT * and T.* are expanded into the fields they stand for, named in " //$NON-NLS-1$
                    + "the language the query names its tables in. To list the tables and " //$NON-NLS-1$
                    + "fields of an object without writing a query, use describe_db_tables. " //$NON-NLS-1$
                    + "Temporary-table statements are counted but produce no table, and " //$NON-NLS-1$
                    + "packageIndex is the real ВыполнитьПакет() position. A column whose type " //$NON-NLS-1$
                    + "cannot be determined is reported without one rather than guessed. Skipped " //$NON-NLS-1$
                    + "when the query has errors - describe an invalid query and the answer would " //$NON-NLS-1$
                    + "describe something you are not going to run. Default: false.") //$NON-NLS-1$
            .booleanProperty("fix", //$NON-NLS-1$
                "Auto-fix obvious syntax errors: keyword typos (ВЫБРАТ -> ВЫБРАТЬ), empty trailing " //$NON-NLS-1$
                    + "WHERE removal. Conservative - never changes semantics. Returns fixedQuery in " //$NON-NLS-1$
                    + "response. Default: false.") //$NON-NLS-1$
            .booleanProperty("fixedOnly", //$NON-NLS-1$
                "When fix=true, return only the fixed query text without diagnostics. Default: false.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String queryText = JsonUtils.extractStringArgument(params, "queryText"); //$NON-NLS-1$
        boolean dcsMode = JsonUtils.extractBooleanArgument(params, "dcsMode", false); //$NON-NLS-1$
        boolean fix = JsonUtils.extractBooleanArgument(params, "fix", false); //$NON-NLS-1$
        boolean fixedOnly = JsonUtils.extractBooleanArgument(params, "fixedOnly", false); //$NON-NLS-1$
        boolean describeResult =
            JsonUtils.extractBooleanArgument(params, "describeResult", false); //$NON-NLS-1$

        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        if (queryText == null || queryText.isEmpty())
        {
            return ToolResult.error("queryText is required").toJson(); //$NON-NLS-1$
        }

        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }

        if (fix)
        {
            QueryFixResult fixResult = applyConservativeFixes(queryText);
            if (fixedOnly)
            {
                return ToolResult.success()
                    .put("fix", true) //$NON-NLS-1$
                    .put("fixedQuery", fixResult.fixedQuery) //$NON-NLS-1$
                    .put("fixesApplied", fixResult.fixesApplied) //$NON-NLS-1$
                    .toJson();
            }
            String validation =
                validateQuery(project, fixResult.fixedQuery, dcsMode, describeResult);
            try
            {
                JsonObject obj = JsonParser.parseString(validation).getAsJsonObject();
                obj.addProperty("fix", true); //$NON-NLS-1$
                obj.addProperty("fixedQuery", fixResult.fixedQuery); //$NON-NLS-1$
                obj.addProperty("originalQuery", queryText); //$NON-NLS-1$
                JsonArray fixesArray = new JsonArray();
                for (Map<String, String> fixEntry : fixResult.fixesApplied)
                {
                    JsonObject fixObj = new JsonObject();
                    for (Map.Entry<String, String> entry : fixEntry.entrySet())
                    {
                        fixObj.addProperty(entry.getKey(), entry.getValue());
                    }
                    fixesArray.add(fixObj);
                }
                obj.add("fixesApplied", fixesArray); //$NON-NLS-1$
                obj.addProperty("fixable", !fixResult.fixesApplied.isEmpty()); //$NON-NLS-1$
                return obj.toString();
            }
            catch (Exception e)
            {
                return validation;
            }
        }

        return validateQuery(project, queryText, dcsMode, describeResult);
    }

    private static QueryFixResult applyConservativeFixes(String queryText)
    {
        QueryFixResult result = new QueryFixResult();
        String current = queryText;

        Map<String, String> typos = new LinkedHashMap<>();
        typos.put("ВЫБРАТ ", "ВЫБРАТЬ "); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("ВЫБРОТЬ ", "ВЫБРАТЬ "); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("ГЬДЕ ", "ГДЕ "); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("ГДЕЕ ", "ГДЕ "); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("СОЕДЕНИ", "СОЕДИНЕНИ"); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("ЛЕВО СОЕД", "ЛЕВОЕ СОЕД"); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("ОБЪЕДИНИ ", "ОБЪЕДИНИТЬ "); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("ИСТЬ ", "ЕСТЬ "); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("УПОРЯДОЧИТ ", "УПОРЯДОЧИТЬ "); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("СГРУПИРОВАТЬ", "СГРУППИРОВАТЬ"); //$NON-NLS-1$ //$NON-NLS-2$
        typos.put("ИМЕЮЩИИ ", "ИМЕЮЩИЕ "); //$NON-NLS-1$ //$NON-NLS-2$

        for (Map.Entry<String, String> entry : typos.entrySet())
        {
            String key = entry.getKey();
            String value = entry.getValue();
            if (current.contains(key))
            {
                String fixed = replaceOutsideStringLiterals(current, key, value);
                // Record a fix only if the typo was actually in a code span (not only inside a
                // literal/comment), so a literal-only match does not advertise a phantom fix.
                if (!fixed.equals(current))
                {
                    current = fixed;
                    Map<String, String> fixMap = new LinkedHashMap<>();
                    fixMap.put("rule", "TYPO_KEYWORD"); //$NON-NLS-1$ //$NON-NLS-2$
                    fixMap.put("from", key.trim()); //$NON-NLS-1$
                    fixMap.put("to", value.trim()); //$NON-NLS-1$
                    result.fixesApplied.add(fixMap);
                }
            }
        }

        Pattern emptyWherePattern = Pattern.compile("(\\bГДЕ\\s*$|\\bWHERE\\s*$)", //$NON-NLS-1$
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
        Matcher m = emptyWherePattern.matcher(current);
        if (m.find())
        {
            current = current.substring(0, m.start()).trim();
            Map<String, String> fixMap = new LinkedHashMap<>();
            fixMap.put("rule", "EMPTY_WHERE"); //$NON-NLS-1$ //$NON-NLS-2$
            fixMap.put("description", "Removed empty trailing WHERE/ГДЕ"); //$NON-NLS-1$ //$NON-NLS-2$
            result.fixesApplied.add(fixMap);
        }

        result.fixedQuery = current;
        return result;
    }

    /**
     * Replaces every occurrence of {@code literal} with {@code replacement} in the parts of the query
     * that are NOT inside a string literal or a {@code //} line comment, so a typo that happens to
     * match a keyword (for example СГРУППИРОВАТЬ inside {@code "..."}) - or a quote that happens to
     * sit inside a comment - does not corrupt data. 1C query string literals are {@code "..."} with
     * {@code ""} as an escaped quote.
     *
     * @param text the query text
     * @param literal the substring to replace
     * @param replacement the replacement
     * @return the text with replacements applied only in code spans
     */
    private static String replaceOutsideStringLiterals(String text, String literal, String replacement)
    {
        // Match either a // line comment or a "..." string literal; replacement runs only in the gaps.
        Pattern skip = Pattern.compile("//[^\\n]*|\"(?:[^\"]|\"\")*\""); //$NON-NLS-1$
        Matcher m = skip.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        int last = 0;
        while (m.find())
        {
            out.append(text.substring(last, m.start()).replace(literal, replacement));
            out.append(m.group());
            last = m.end();
        }
        out.append(text.substring(last).replace(literal, replacement));
        return out.toString();
    }

    /**
     * Validates one query text against an already-resolved project.
     * <p>
     * Package-private on purpose: the module query scanner calls it once per recovered query, so
     * every query a module holds is checked through exactly the path {@code validate_query}
     * checks a single one - the model choice, the guards and the settling of issues are the same
     * code, not a copy of it.
     * </p>
     *
     * @param project the resolved project
     * @param queryText the query
     * @param dcsMode whether to parse it as a data composition query
     * @return the validation answer, in the tool's JSON shape
     */
    String validateResolved(IProject project, String queryText, boolean dcsMode)
    {
        return validateQuery(project, queryText, dcsMode, false);
    }

    private String validateQuery(IProject project, String queryText, boolean dcsMode,
        boolean describeResult)
    {
        try
        {
            return UiSync.call(() -> doValidateQuery(project, queryText, dcsMode, describeResult));
        }
        catch (UiSync.UiBusyException e)
        {
            return ToolResult.error(e.getMessage()).put("tag", e.tag()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * What one model said about the query: the issues it raised, or why it could not be asked.
     */
    private static final class Collected
    {
        private final List<QueryIssue> issues;

        private final String failure;

        /**
         * Whether the parser itself objected, as opposed to the checker that resolves names.
         * <p>
         * The other model is consulted to settle errors about objects it might hold and this one
         * might not. It cannot settle a query that does not parse: the text is the same text in
         * both models. Refusing to answer over an unreachable second model in that case withholds
         * a diagnostic nothing was ever going to change.
         * </p>
         */
        private final boolean parserObjected;

        /** The query's sources as this model resolved them, empty when it could not be read. */
        private final QlValidator.QueryLayout layout;

        private Collected(List<QueryIssue> issues, String failure, boolean parserObjected,
            QlValidator.QueryLayout layout)
        {
            this.issues = issues;
            this.failure = failure;
            this.parserObjected = parserObjected;
            this.layout = layout;
        }

        static Collected of(List<QueryIssue> issues, boolean parserObjected,
            QlValidator.QueryLayout layout)
        {
            return new Collected(issues, null, parserObjected, layout);
        }

        static Collected failed(String failure)
        {
            return new Collected(null, failure, false, new QlValidator.QueryLayout());
        }

        int errors()
        {
            if (issues == null)
            {
                return Integer.MAX_VALUE;
            }
            int errors = 0;
            for (QueryIssue issue : issues)
            {
                if ("ERROR".equals(issue.severity)) //$NON-NLS-1$
                {
                    errors++;
                }
            }
            return errors;
        }
    }

    private String doValidateQuery(IProject asked, String queryText, boolean dcsMode,
        boolean describeResult)
    {
        // Neither model can answer every query an extension can ask, so both are asked and the
        // answer that accounts for the query is the one returned.
        //
        // The extension's own view holds what it declares and not what it inherits, so a borrowed
        // object's standard fields are missing from it - measured, EDT 2026.2.0.289:
        //
        //   ВЫБРАТЬ Ссылка, Наименование ИЗ Справочник._ДемоКонтрагенты
        //     named as the extension        ERROR  Поле 'Наименование' не найдено
        //     named as the configuration    valid
        //
        // Sending every query to the configuration instead was the first fix, and it broke the
        // other half: the configuration has never held the objects an extension declares itself,
        // so an extension's own register came back as "table not found" - measured on the same
        // stand, and reported from a live project where the query it rejected runs in production.
        // The claim that the configuration's model "holds both" was asserted rather than measured,
        // and the four cases checked at the time could not have caught it.
        //
        // So: ask the extension, and only if it raised errors ask the configuration too. The
        // configuration's answer is taken ONLY when it is clean.
        //
        // Ranking the two by how many diagnostics each produced was the first attempt and it is
        // unsound: fewer complaints is not more understanding. A model that cannot find the table
        // never looks at the fields, so it can answer with one "table not found" while the model
        // that did find it reports a real error per bad field - and counting would then prefer the
        // one that resolved nothing, and name it in resolvedInProject as the authority.
        //
        // Clean or not clean has no such failure mode. Neither model clean means the query names
        // objects only one of them holds - a borrowed object's non-adopted attribute beside the
        // extension's own table, say - and then the two answers are settled place by place: a
        // diagnostic of the named project stands unless the other model is silent at that very
        // place and the source its field's alias names resolved in the other model. An invented
        // field survives that (both models report it), an error about the extension's own object
        // survives it (the other model cannot resolve its table), and the other model's complaints
        // about the extension's objects never enter the answer - resolvedInProjects names both.
        // Refuse while the model is still being built, instead of answering from a half-built
        // one. Measured: for the first seconds after EDT restarts, a query naming a table that
        // certainly exists comes back "table not found", which is indistinguishable from a real
        // mistake in the query. Neither /health nor the project listing reports this state: both
        // answer ready while the answer is wrong.
        String notReady = ProjectStateGuard.checkReadyOrError(asked);
        if (notReady != null)
        {
            // Known and left as it is: a query that does not parse would get a settled verdict
            // here if it were parsed first, and instead it is told the project is building.
            // Parsing needs no model and could run ahead of this, but splitting the parse from
            // the check that follows it buys a better-worded refusal, not a truer one - this
            // answer is honest either way, and the caller sees the syntax error a moment later.
            return ToolResult.error(notReady).toJson();
        }
        // Ready when asked is not the same as ready throughout. The gate above is a reading taken
        // before the work; between it and the last line of the check the model can start being
        // rebuilt, and the answer would then come off a model in motion.
        //
        // Reading readiness a second time afterwards would not catch it: a model can go ready,
        // building, ready again while a query is being checked, and both readings say ready. What
        // separates them is the record of the transitions in between, so the check runs under a
        // watch that records every one.
        //
        // The order below is the whole of it, and it is the reverse of the obvious one. The watch
        // goes on FIRST and readiness is read UNDER it, so that a build starting in between is
        // caught by one or the other: read first and a build that starts before the listener is
        // registered is announced to nobody, and the check runs to the end believing the model
        // stood still. And the answer is composed inside the watch too, because describing the
        // result reads the model again after the issues are collected.
        try (ProjectStateGuard.ModelWatch watch = ProjectStateGuard.watchModel(asked))
        {
            if (watch == null)
            {
                // Not knowing whether the model held still is not the same as knowing it did.
                // Readiness was granted above, so this is something coming apart underneath rather
                // than an ordinary not-ready project, and an unwatched answer is exactly the kind
                // this whole path exists to stop shipping.
                return ToolResult
                    .error("Cannot tell whether this project's model is holding still, so the" //$NON-NLS-1$
                        + " query was not checked against it. Try again in a moment.") //$NON-NLS-1$
                    .toJson();
            }
            for (int pass = 0; pass < 2; pass++)
            {
                watch.reset();
                String movedSinceTheGate = ProjectStateGuard.checkReadyOrError(asked);
                if (movedSinceTheGate != null)
                {
                    return ToolResult.error(movedSinceTheGate).toJson();
                }
                Attempt attempt = attempt(asked, queryText, dcsMode, describeResult, pass > 0, watch);
                if (attempt.failure != null)
                {
                    return attempt.failure;
                }
                if (!attempt.moved)
                {
                    return attempt.answer;
                }
            }
            // Twice in a row is not a coincidence to retry past. Something is actively rebuilding
            // this project, and an answer taken now would say more about the timing than about the
            // query.
            return ToolResult
                .error("The model kept changing while the query was being checked." //$NON-NLS-1$
                    + " Wait for the build to settle and try again.") //$NON-NLS-1$
                .toJson();
        }
    }

    /**
     * One pass of the check: the named project's model, and the other one when its answer would be
     * used.
     * <p>
     * The other model gets exactly the treatment the named one gets - a watch opened before its
     * readiness is read, a refusal when it cannot be watched, and the answer composed while the
     * watch is still open, because describing a result reads that model again. Guarding one side
     * and not the other would leave the same hole in half the calls.
     * </p>
     *
     * @param asked the project the caller named.
     * @param queryText the query.
     * @param dcsMode whether to parse it as a data composition query.
     * @param describeResult whether to describe the result columns.
     * @param checkedAgain whether this is the pass taken after a model moved.
     * @param askedWatch the watch on the named project, already open.
     * @return the composed answer, a refusal, or word that a model moved and the pass is void.
     */
    private Attempt attempt(IProject asked, String queryText, boolean dcsMode,
        boolean describeResult, boolean checkedAgain, ProjectStateGuard.ModelWatch askedWatch)
    {
        Attempt attempt = new Attempt();
        Collected here = collectIssues(asked, queryText, dcsMode);
        if (here.failure != null)
        {
            attempt.failure = here.failure;
            return attempt;
        }
        QlValidator.Companion companion = QlValidator.companionOf(asked);
        if (here.errors() == 0 || here.parserObjected
            || companion.kind == QlValidator.Companion.Kind.NONE)
        {
            // Either nothing needs confirming, or there is no other model and none is wanted: a
            // configuration project holds its own objects, so its errors are settled where they
            // were found.
            attempt.answer =
                buildResult(asked, asked, queryText, here.issues, dcsMode, describeResult, checkedAgain,
                    null);
            attempt.moved = askedWatch.moved();
            return attempt;
        }
        // The other model is reached for here, and not earlier, because only here would its answer
        // be used: a clean answer from the named project settles the question on its own.
        //
        // And when it is reached for and cannot answer, the call is refused rather than answered.
        // The errors above are exactly the ones this model exists to confirm or overturn - a query
        // naming an inherited field fails in an extension and passes in its parent - so reporting
        // them as valid=false would state as settled the one thing that was not established. That
        // holds for every way of not reaching it: closed, missing, unknowable, still building, or
        // moving while it was asked.
        if (companion.kind != QlValidator.Companion.Kind.READY_TO_ASK)
        {
            attempt.failure = unconfirmed(companion.why);
            return attempt;
        }
        IProject alternative = companion.project;
        try (ProjectStateGuard.ModelWatch other = ProjectStateGuard.watchModel(alternative))
        {
            if (other == null)
            {
                attempt.failure = unconfirmed(
                    "Cannot tell whether that model is holding still. Try again in a moment."); //$NON-NLS-1$
                return attempt;
            }
            String notReady = ProjectStateGuard.checkReadyOrError(alternative);
            if (notReady != null)
            {
                attempt.failure = unconfirmed(notReady);
                return attempt;
            }
            Collected above = collectIssues(alternative, queryText, dcsMode);
            if (above.failure != null)
            {
                // It was there, it was ready, and asking it still did not work. The errors found in
                // the named project remain unconfirmed all the same.
                attempt.failure = unconfirmed("That model could not be asked."); //$NON-NLS-1$
                return attempt;
            }
            if (above.errors() == 0)
            {
                attempt.answer = buildResult(alternative, asked, queryText, above.issues, dcsMode,
                    describeResult, checkedAgain, null);
            }
            else
            {
                // Neither model clean: the query names objects only one of them holds. The answers
                // are settled place by place - every diagnostic of the named project kept unless
                // the other model is silent at that very place and the source its field's alias
                // names resolved there. The other model's own complaints, which are about the
                // objects the named project declares itself, enter the answer nowhere.
                attempt.answer = buildResult(asked, asked, queryText,
                    settledIssues(here.issues, above.issues, here.layout, above.layout), dcsMode,
                    describeResult, checkedAgain,
                    List.of(asked.getName(), alternative.getName()));
            }
            attempt.moved = other.moved() || askedWatch.moved();
            return attempt;
        }
    }

    /**
     * Refuses a query whose errors could not be confirmed against the model that holds the objects
     * it names.
     *
     * @param why what stopped that model from being asked.
     * @return the refusal, as the tool returns it.
     */
    private static String unconfirmed(String why)
    {
        return ToolResult
            .error("This query could not be confirmed against the model that holds the objects it" //$NON-NLS-1$
                + " names. " + why) //$NON-NLS-1$
            .toJson();
    }

    /**
     * What one pass of the check produced.
     */
    private static final class Attempt
    {
        /** The composed answer, when nothing moved under it. */
        String answer;

        /** A refusal that ends the call, or <code>null</code>. */
        String failure;

        /** Whether a model moved while this pass ran, which makes the answer void. */
        boolean moved;
    }

    /**
     * Asks one model about the query.
     *
     * @param project the model to ask.
     * @param queryText the query.
     * @param dcsMode whether to parse it as a data composition query.
     * @return the issues it raised, or the reason it could not be asked.
     */
    private Collected collectIssues(IProject project, String queryText, boolean dcsMode)
    {
        XtextResource resource = null;
        try
        {
            IResourceServiceProvider rsp =
                IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(QLDCS_LOOKUP_URI);
            if (rsp == null)
            {
                return Collected.failed(ToolResult
                    .error("QlDcs language support not available. Please ensure the QL plugin is installed.") //$NON-NLS-1$
                    .toJson());
            }

            IResourceSetProvider resourceSetProvider = rsp.get(IResourceSetProvider.class);
            if (resourceSetProvider == null)
            {
                return Collected.failed(
                    ToolResult.error("Error: no resource-set provider is registered for this project").toJson()); //$NON-NLS-1$
            }

            ResourceSet resourceSet = resourceSetProvider.get(project);
            URI resourceUri = URI.createPlatformResourceURI(
                "/" + project.getName() + "/mcp_validate_query_" + System.currentTimeMillis() + ".qldcs", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            // Held as a plain Resource until the kind is known: casting the call itself would let a
            // ClassCastException escape with the resource already in the set and the field still
            // null, so the finally below would have nothing to clean up and the set would keep it
            // for the life of the project.
            Resource created = resourceSet.createResource(resourceUri);
            if (!(created instanceof XtextResource))
            {
                if (created != null)
                {
                    resourceSet.getResources().remove(created);
                }
                return Collected.failed(ToolResult.error("Error: the query resource is not an Xtext resource (" //$NON-NLS-1$
                    + (created == null ? "nothing was created" : created.getClass().getName()) + ")").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
            }
            resource = (XtextResource)created;

            if (resource instanceof QlDcsResource)
            {
                QlDcsResource qlResource = (QlDcsResource)resource;
                qlResource.addOptions("DcsValidationModeOption", dcsMode); //$NON-NLS-1$
                qlResource.setPreComputeAnnounceAlias(dcsMode);
            }

            try (InputStream is = new ByteArrayInputStream(queryText.getBytes(StandardCharsets.UTF_8)))
            {
                resource.load(is, null);
            }

            QlValidator.QueryLayout layout = QlValidator.layoutOf(resource);

            // Asked of the parser directly. The resource's error list is not syntax alone -
            // linking diagnostics land there too, and reading it as "the text does not parse"
            // would treat an unresolved name as settled and skip the model that resolves it,
            // which is the exact false verdict this whole path exists to stop.
            IParseResult parsed = resource.getParseResult();
            boolean parserObjected = parsed != null && parsed.hasSyntaxErrors();

            List<QueryIssue> issues = new ArrayList<>();
            for (Resource.Diagnostic error : resource.getErrors())
            {
                issues.add(new QueryIssue("ERROR", error.getMessage(), error.getLine(), error.getColumn(), -1, //$NON-NLS-1$
                    null));
            }
            for (Resource.Diagnostic warning : resource.getWarnings())
            {
                issues.add(
                    new QueryIssue("WARNING", warning.getMessage(), warning.getLine(), warning.getColumn(), -1, //$NON-NLS-1$
                        null));
            }

            IResourceValidator validator = rsp.get(IResourceValidator.class);
            if (validator == null)
            {
                if (parserObjected)
                {
                    // The parser already settled this one, and nothing the missing checker would
                    // have said could unsettle it. Returning a generic failure here threw away an
                    // answer the caller can act on.
                    return Collected.of(issues, true, layout);
                }
                // Nothing settled, and nothing to report: a generic failure is the honest shape.
                return Collected.failed(
                    ToolResult.error("Error: no query validator is registered for this project").toJson()); //$NON-NLS-1$
            }
            List<Issue> validationIssues = validator.validate(resource, CheckMode.ALL, CancelIndicator.NullImpl);
            // The sources' tables are set while the validator links the resource, so the layout is
            // read again once it has: read before, no alias of this model resolves, and a merge
            // with the other model settles nothing.
            layout = QlValidator.layoutOf(resource);
            for (Issue issue : validationIssues)
            {
                String severity;
                switch (issue.getSeverity())
                {
                case ERROR:
                    severity = "ERROR"; //$NON-NLS-1$
                    break;
                case WARNING:
                    severity = "WARNING"; //$NON-NLS-1$
                    break;
                case INFO:
                    severity = "INFO"; //$NON-NLS-1$
                    break;
                default:
                    severity = "WARNING"; //$NON-NLS-1$
                    break;
                }
                Integer lineNumber = issue.getLineNumber();
                Integer column = issue.getColumn();
                Integer offset = issue.getOffset();
                issues.add(new QueryIssue(severity, issue.getMessage(),
                    lineNumber != null ? lineNumber.intValue() : -1,
                    column != null ? column.intValue() : -1,
                    offset != null ? offset.intValue() : -1,
                    issue.getCode()));
            }

            return Collected.of(oneIssuePerPlace(issues), parserObjected, layout);
        }
        catch (IOException e)
        {
            Activator.logError("Error: the query text could not be loaded into a resource", e); //$NON-NLS-1$
            return Collected.failed(
                ToolResult.error("Error: could not load the query text: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Activator.logError("Error: the query could not be validated", e); //$NON-NLS-1$
            return Collected.failed(ToolResult.error("Query rejected: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
        finally
        {
            if (resource != null)
            {
                ResourceSet rs = resource.getResourceSet();
                try
                {
                    resource.unload();
                }
                catch (Exception e)
                {
                    Activator.logError("Error unloading validation resource", e); //$NON-NLS-1$
                }
                // Remove from the set even if unload() threw, so a failing unload does not leak the
                // resource. Guarded so a throwing remove cannot mask the validation result.
                if (rs != null)
                {
                    try
                    {
                        rs.getResources().remove(resource);
                    }
                    catch (Exception e)
                    {
                        Activator.logError("Error removing validation resource from set", e); //$NON-NLS-1$
                    }
                }
            }
        }
    }

    /**
     * Adds what the query returns to the reply.
     * <p>
     * Only for a query that passed: describing a broken one would report the shape of something the
     * caller is not going to run, and a caller reading columns off a failed validation is worse off
     * than one reading none.
     * </p>
     * <p>
     * A failure to describe is reported in the reply rather than raised. The validation result is
     * the answer to the question that was asked; the schema is an extra, and losing the extra must
     * not cost the answer.
     * </p>
     *
     * @param result the reply being built
     * @param project the project the query runs against
     * @param queryText the query
     * @param issues what validation found
     */
    private static void appendResultSchema(JsonObject result, IProject project, String queryText,
        List<QueryIssue> issues, boolean dcsMode)
    {
        boolean hasErrors = issues.stream().anyMatch(i -> "ERROR".equals(i.severity)); //$NON-NLS-1$
        if (hasErrors)
        {
            result.addProperty("resultSchemaSkipped", //$NON-NLS-1$
                "the query has errors - fix them and ask again"); //$NON-NLS-1$
            return;
        }

        QueryResultSchema.Result described =
            QueryResultSchema.describe(project, queryText, dcsMode);
        if (described.error != null)
        {
            result.addProperty("resultSchemaError", described.error); //$NON-NLS-1$
            return;
        }

        JsonArray tables = new JsonArray();
        for (QueryResultSchema.ResultTable table : described.tables)
        {
            JsonObject tableObj = new JsonObject();
            tableObj.addProperty("packageIndex", table.packageIndex); //$NON-NLS-1$
            JsonArray columns = new JsonArray();
            for (QueryResultSchema.Column column : table.columns)
            {
                JsonObject columnObj = new JsonObject();
                columnObj.addProperty("name", column.name); //$NON-NLS-1$
                if (!column.types.isEmpty())
                {
                    JsonArray types = new JsonArray();
                    for (String type : column.types)
                    {
                        types.add(type);
                    }
                    columnObj.add("types", types); //$NON-NLS-1$
                }
                columns.add(columnObj);
            }
            tableObj.add("columns", columns); //$NON-NLS-1$
            tables.add(tableObj);
        }
        result.add("resultTables", tables); //$NON-NLS-1$
        if (described.temporaryTables > 0)
        {
            // Worth saying out loud: these consume ВыполнитьПакет() slots without returning
            // anything, which is why the indexes above can have gaps.
            result.addProperty("temporaryTableStatements", described.temporaryTables); //$NON-NLS-1$
        }
    }

    private String buildResult(IProject project, IProject asked, String queryText,
        List<QueryIssue> issues, boolean dcsMode, boolean describeResult, boolean checkedAgain,
        List<String> resolvedInProjects)
    {
        JsonObject result = new JsonObject();
        result.addProperty("success", true); //$NON-NLS-1$
        result.addProperty("valid", issues.isEmpty()); //$NON-NLS-1$
        result.addProperty("dcsMode", dcsMode); //$NON-NLS-1$
        // The model that ACTUALLY answered, not the one a rule sent the query to. Both are asked
        // for an extension, and which one accounted for the query is the single most useful thing
        // in the reply when an object is reported missing: it says whether to look at the query or
        // at where the object lives.
        if (project != null && asked != null && !project.equals(asked))
        {
            result.addProperty("resolvedInProject", project.getName()); //$NON-NLS-1$
        }
        if (resolvedInProjects != null)
        {
            // A settled answer drawn from both models names both, for the same reason the single
            // field names its one: a caller told "valid" has to know which models vouched.
            JsonArray models = new JsonArray();
            for (String name : resolvedInProjects)
            {
                models.add(name);
            }
            result.add("resolvedInProjects", models); //$NON-NLS-1$
        }
        if (checkedAgain)
        {
            // The first pass ran while the model was being rebuilt and was thrown away. This is the
            // second one, taken after it settled - worth saying, because it is the difference
            // between an answer about the query and an answer about the timing.
            result.addProperty("recheckedAfterTheModelMoved", Boolean.TRUE); //$NON-NLS-1$
        }
        result.addProperty("errorCount", //$NON-NLS-1$
            issues.stream().filter(i -> "ERROR".equals(i.severity)).count()); //$NON-NLS-1$
        result.addProperty("warningCount", //$NON-NLS-1$
            issues.stream().filter(i -> "WARNING".equals(i.severity)).count()); //$NON-NLS-1$
        result.addProperty("infoCount", issues.stream().filter(i -> "INFO".equals(i.severity)).count()); //$NON-NLS-1$ //$NON-NLS-2$

        if (describeResult)
        {
            appendResultSchema(result, project, queryText, issues, dcsMode);
        }

        if (!issues.isEmpty())
        {
            JsonArray issuesArray = new JsonArray();
            for (QueryIssue issue : issues)
            {
                JsonObject issueObj = new JsonObject();
                issueObj.addProperty("severity", issue.severity); //$NON-NLS-1$
                issueObj.addProperty("message", issue.message); //$NON-NLS-1$
                if (issue.line > 0)
                {
                    issueObj.addProperty("line", issue.line); //$NON-NLS-1$
                }
                if (issue.column > 0)
                {
                    issueObj.addProperty("column", issue.column); //$NON-NLS-1$
                }
                if (issue.offset >= 0)
                {
                    issueObj.addProperty("offset", issue.offset); //$NON-NLS-1$
                }
                issuesArray.add(issueObj);
            }
            result.add("issues", issuesArray); //$NON-NLS-1$
        }
        else
        {
            result.add("issues", new JsonArray()); //$NON-NLS-1$
        }

        result.add("hints", computeQueryHints(queryText)); //$NON-NLS-1$
        return result.toString();
    }

    private JsonArray computeQueryHints(String queryText)
    {
        JsonArray hints = new JsonArray();
        if (queryText == null || queryText.isEmpty())
        {
            return hints;
        }

        String scrubbed =
            queryText.replaceAll("\"(?:[^\"]|\"\")*\"", " ").replaceAll("(?iuU)\\bКАК\\s+[\\p{L}_]\\w*", " "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        addWordHint(hints, scrubbed, "LIMIT", "1C QL has no LIMIT - use ВЫБРАТЬ ПЕРВЫЕ N right after ВЫБРАТЬ"); //$NON-NLS-1$ //$NON-NLS-2$
        addWordHint(hints, scrubbed, "SELECT", "SQL keyword - 1C QL uses ВЫБРАТЬ"); //$NON-NLS-1$ //$NON-NLS-2$
        addWordHint(hints, scrubbed, "WHERE", "SQL keyword - 1C QL uses ГДЕ"); //$NON-NLS-1$ //$NON-NLS-2$
        addWordHint(hints, scrubbed, "HAVING", "SQL keyword - 1C QL uses ИМЕЮЩИЕ"); //$NON-NLS-1$ //$NON-NLS-2$
        addWordHint(hints, scrubbed, "DISTINCT", "SQL keyword - 1C QL uses РАЗЛИЧНЫЕ"); //$NON-NLS-1$ //$NON-NLS-2$
        addWordHint(hints, scrubbed, "JOIN", "SQL keyword - 1C QL uses СОЕДИНЕНИЕ (ЛЕВОЕ / ВНУТРЕННЕЕ / ПОЛНОЕ)"); //$NON-NLS-1$ //$NON-NLS-2$
        addWordHint(hints, scrubbed, "UNION", "SQL keyword - 1C QL uses ОБЪЕДИНИТЬ / ОБЪЕДИНИТЬ ВСЕ"); //$NON-NLS-1$ //$NON-NLS-2$
        addPhraseHint(hints, scrubbed, "ORDER\\s+BY", "ORDER BY", "1C QL uses УПОРЯДОЧИТЬ ПО"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        addPhraseHint(hints, scrubbed, "GROUP\\s+BY", "GROUP BY", "1C QL uses СГРУППИРОВАТЬ ПО"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        addPhraseHint(hints, scrubbed, "IS\\s+NULL", "IS NULL", "1C QL uses ЕСТЬ NULL"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        addWordHint(hints, scrubbed, "УБЫВАНИЕ", "the descending keyword is УБЫВ, not УБЫВАНИЕ"); //$NON-NLS-1$ //$NON-NLS-2$
        addWordHint(hints, scrubbed, "ВОЗРАСТАНИЕ", "the ascending keyword is ВОЗР, not ВОЗРАСТАНИЕ"); //$NON-NLS-1$ //$NON-NLS-2$

        return hints;
    }

    private static void addWordHint(JsonArray hints, String text, String word, String hint)
    {
        Pattern p = Pattern.compile("\\b" + Pattern.quote(word) + "\\b", //$NON-NLS-1$ //$NON-NLS-2$
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS | Pattern.UNICODE_CASE);
        if (p.matcher(text).find())
        {
            JsonObject obj = new JsonObject();
            obj.addProperty("found", word); //$NON-NLS-1$
            obj.addProperty("hint", hint); //$NON-NLS-1$
            hints.add(obj);
        }
    }

    private static void addPhraseHint(JsonArray hints, String text, String regex, String label, String hint)
    {
        Pattern p = Pattern.compile("\\b" + regex + "\\b", //$NON-NLS-1$ //$NON-NLS-2$
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS | Pattern.UNICODE_CASE);
        if (p.matcher(text).find())
        {
            JsonObject obj = new JsonObject();
            obj.addProperty("found", label); //$NON-NLS-1$
            obj.addProperty("hint", hint); //$NON-NLS-1$
            hints.add(obj);
        }
    }

    private static class QueryFixResult
    {
        String fixedQuery;
        List<Map<String, String>> fixesApplied = new ArrayList<>();
    }

    /**
     * One issue per place: the resource's copy and the validator's copy of one finding share a
     * severity, a line, a column and a message, and answering with both reports every place twice
     * and doubles every count. When they do, the record that carries an offset is the one kept -
     * it is the one a caller can turn back into a position in the text.
     *
     * @param raw the issues as collected
     * @return the issues, one per place, in collection order
     */
    static List<QueryIssue> oneIssuePerPlace(List<QueryIssue> raw)
    {
        Map<String, QueryIssue> byPlace = new LinkedHashMap<>();
        for (QueryIssue issue : raw)
        {
            String key = issue.severity + "\u0000" + issue.line + "\u0000" + issue.column //$NON-NLS-1$
                + "\u0000" + issue.message; //$NON-NLS-1$
            QueryIssue seen = byPlace.get(key);
            if (seen == null || (seen.offset < 0 && issue.offset >= 0))
            {
                byPlace.put(key, issue);
            }
        }
        return new ArrayList<>(byPlace.values());
    }

    /**
     * Settles the named project's issues against the other model's answer, place by place, for a
     * query neither model accounts for whole.
     * <p>
     * Delegates the keeping and the dropping to
     * {@link QlValidator#standsAfterMerging(QlValidator.QlIssue, List, List,
     * QlValidator.QueryLayout)}: a missing-field error is
     * dropped only when the other model said nothing at its very place and the source its field's
     * alias names resolved in the other model's parse of the query scope that declares the alias.
     * Every other finding, and everything the named model said about its own objects, stands.
     * </p>
     *
     * @param askedIssues what the named project reported
     * @param otherIssues what the other model reported
     * @param askedLayout the query's sources as the named project resolved them
     * @param otherLayout the query's sources as the other model resolved them
     * @return the issues that belong in the settled answer, in report order
     */
    static List<QueryIssue> settledIssues(List<QueryIssue> askedIssues, List<QueryIssue> otherIssues,
        QlValidator.QueryLayout askedLayout, QlValidator.QueryLayout otherLayout)
    {
        List<QlValidator.At> otherPlaces = new ArrayList<>();
        for (QueryIssue other : otherIssues)
        {
            otherPlaces.add(QlValidator.At.of(other.offset, other.line, other.column));
        }
        QlValidator.QueryLayout sites = askedLayout != null ? askedLayout : new QlValidator.QueryLayout();
        QlValidator.QueryLayout elsewhere =
            otherLayout != null ? otherLayout : new QlValidator.QueryLayout();
        List<QueryIssue> kept = new ArrayList<>();
        for (QueryIssue issue : askedIssues)
        {
            QlValidator.QlIssue asQl = new QlValidator.QlIssue(issue.severity, issue.message,
                issue.line, issue.column, issue.offset, issue.code);
            if (QlValidator.standsAfterMerging(asQl, otherPlaces, sites.sites, elsewhere))
            {
                kept.add(issue);
            }
        }
        return kept;
    }

    static class QueryIssue
    {
        final String severity;
        final String message;
        final int line;
        final int column;
        final int offset;

        /**
         * What kind of diagnostic this is, in a form that does not change with the language. Read
         * by the settle rule, which may drop a missing-field error and nothing else; a diagnostic
         * with no code is never dropped.
         */
        final String code;

        QueryIssue(String severity, String message, int line, int column, int offset, String code)
        {
            this.severity = severity;
            this.message = message;
            this.line = line;
            this.column = column;
            this.offset = offset;
            this.code = code;
        }
    }
}
