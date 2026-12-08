/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.modules.IModuleSource;
import ru.aiedt.mcp.server.support.modules.IModuleSourceProvider;
import ru.aiedt.mcp.server.support.modules.ModuleSources;

/**
 * The three verdicts of a module query scan, on module text a recording validator answers for:
 * an invalid query is reported invalid with its issues, a valid one valid, and the queries of one
 * module are validated independently - each recovered text reaches the validator as its own call,
 * so a temporary table declared in one query's package is not carried into another's execution.
 * <p>
 * The single-query tool's own resource lifecycle (a fresh Xtext resource per validation, unloaded
 * in a finally) is what makes that independence real; what this test pins is the module scan's
 * half of the contract - nothing here merges the queries into one package, reuses an answer, or
 * lets a second call see the first one's state.
 * </p>
 */
public class AModuleQueryScanClassifiesEachQueryIndependentlyTest
{
    private static final String PROJECT = "AiEdtQueryClassificationProbe"; //$NON-NLS-1$

    private static final String ADDRESS = "CommonModules/QueryReport/Module.bsl"; //$NON-NLS-1$

    /**
     * Two queries in one module. The first drops and creates a temporary table and is broken on
     * its own; the second reads that temporary table and is valid on its own. If the scan shared
     * statement state between them, the second would inherit the first's error or the first would
     * inherit the second's resolution of the table.
     */
    private static final List<String> MODULE = List.of(
        "Процедура ПервыйЗапрос()", //$NON-NLS-1$
        "    Запрос.Текст = \"ВЫБРАТЬ", //$NON-NLS-1$
        "        |Поместить ТоварыВо ВременнуюТаблицу", //$NON-NLS-1$
        "        |ИЗ Справочник.Товары", //$NON-NLS-1$
        "        |ГДЕ Ложное условие\";", //$NON-NLS-1$
        "КонецПроцедуры", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "Процедура ВторойЗапрос()", //$NON-NLS-1$
        "    Запрос.Текст = \"ВЫБРАТЬ * ИЗ ВременнаяТаблица\";", //$NON-NLS-1$
        "КонецПроцедуры"); //$NON-NLS-1$

    /** Answers the queries by their own text, and records every call it was asked. */
    private static final class RecordingValidator extends QueryValidator
    {
        final List<String> askedTexts = new ArrayList<>();

        @Override
        String validateResolved(IProject project, String queryText, boolean dcsMode)
        {
            askedTexts.add(queryText);
            JsonObject answer = new JsonObject();
            answer.addProperty("success", true); //$NON-NLS-1$
            // The first query's text is the broken one; the second resolves cleanly.
            boolean broken = queryText.contains("Ложное условие"); //$NON-NLS-1$
            answer.addProperty("valid", !broken); //$NON-NLS-1$
            answer.addProperty("errorCount", broken ? 2 : 0); //$NON-NLS-1$
            answer.addProperty("warningCount", 0); //$NON-NLS-1$
            if (broken)
            {
                JsonArray issues = new JsonArray();
                JsonObject issue = new JsonObject();
                issue.addProperty("severity", "ERROR"); //$NON-NLS-1$ //$NON-NLS-2$
                issue.addProperty("message", "Syntax error on line 4"); //$NON-NLS-1$
                issue.addProperty("line", 4); //$NON-NLS-1$
                issues.add(issue);
                answer.add("issues", issues); //$NON-NLS-1$
            }
            return answer.toString();
        }
    }

    private static final class Probe implements IModuleSourceProvider, IModuleSource
    {
        @Override
        public String kind()
        {
            return "ProbeModule"; //$NON-NLS-1$
        }

        @Override
        public IModuleSource locate(IProject candidate, String modulePath)
        {
            String path = modulePath.startsWith("src/") ? modulePath.substring(4) : modulePath; //$NON-NLS-1$
            return candidate == project && ADDRESS.equals(path) ? this : null;
        }

        @Override
        public List<IModuleSource> list(IProject candidate)
        {
            return List.of();
        }

        @Override
        public String coverage(java.util.Collection<IProject> projects, String what)
        {
            return null;
        }

        @Override
        public String source()
        {
            return "probe"; //$NON-NLS-1$
        }

        @Override
        public String modulePath()
        {
            return ADDRESS;
        }

        @Override
        public String containerPath()
        {
            return null;
        }

        @Override
        public String fqn()
        {
            return "CommonModule.QueryReport"; //$NON-NLS-1$
        }

        @Override
        public List<String> lines()
        {
            return new ArrayList<>(MODULE);
        }

        @Override
        public boolean write(List<String> newLines)
        {
            return false;
        }
    }

    private static Path root;

    private static IProject project;

    private static final Probe PROBE = new Probe();

    @BeforeClass
    public static void aProjectWithAProvidedQueryModule() throws Exception
    {
        root = Files.createTempDirectory("aiedt-query-classification"); //$NON-NLS-1$
        Path projectDir = root.resolve(PROJECT);
        Files.createDirectories(projectDir);
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        project = workspace.getRoot().getProject(PROJECT);
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(projectDir.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
        ModuleSources.register(PROBE);
    }

    @AfterClass
    public static void theProjectGoes() throws Exception
    {
        ModuleSources.unregister(PROBE);
        if (project != null && project.exists())
        {
            project.delete(false, true, new NullProgressMonitor());
        }
        if (root != null)
        {
            try (var walk = Files.walk(root))
            {
                walk.sorted(java.util.Comparator.reverseOrder()).map(Path::toFile)
                    .forEach(java.io.File::delete);
            }
        }
    }

    private static JsonObject scanWith(RecordingValidator validator)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", PROJECT); //$NON-NLS-1$
        params.put("modulePath", ADDRESS); //$NON-NLS-1$
        return JsonParser.parseString(
            new ModuleQueryValidator(validator).execute(params)).getAsJsonObject();
    }

    /** A broken query is invalid with its issues; a clean one is valid. */
    @Test
    public void anInvalidQueryIsReportedInvalidWithItsIssues()
    {
        RecordingValidator validator = new RecordingValidator();
        JsonObject answer = scanWith(validator);
        assertTrue(answer.get("success").getAsBoolean());
        JsonArray queries = answer.getAsJsonArray("queries");
        assertEquals(2, queries.size());
        JsonObject broken = queries.get(0).getAsJsonObject();
        assertEquals("invalid", broken.get("verdict").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, broken.get("errorCount").getAsInt()); //$NON-NLS-1$
        assertTrue(broken.get("issues").toString().contains("Syntax error")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject clean = queries.get(1).getAsJsonObject();
        assertEquals("valid", clean.get("verdict").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject counts = answer.getAsJsonObject("counts");
        assertEquals(1, counts.get("valid").getAsInt()); //$NON-NLS-1$
        assertEquals(1, counts.get("invalid").getAsInt()); //$NON-NLS-1$
        assertEquals(0, counts.get("notChecked").getAsInt()); //$NON-NLS-1$
    }

    /**
     * Each recovered query is validated as its own call with its own exact text: the temporary
     * table of the first query's package never travels into the second's execution, and a second
     * scan of the same module starts from a clean slate rather than the first scan's answers.
     */
    @Test
    public void eachQueryIsItsOwnValidationWithItsOwnText()
    {
        RecordingValidator validator = new RecordingValidator();
        scanWith(validator);
        scanWith(validator);
        assertEquals(4, validator.askedTexts.size());
        // The exact recovered texts, one per query per scan - nothing merged, nothing reused.
        assertTrue(validator.askedTexts.get(0), validator.askedTexts.get(0).startsWith("ВЫБРАТЬ")); //$NON-NLS-1$
        assertEquals(validator.askedTexts.get(0), validator.askedTexts.get(2));
        assertTrue(validator.askedTexts.get(1), //$NON-NLS-1$
            validator.askedTexts.get(1).contains("ИЗ ВременнаяТаблица")); //$NON-NLS-1$
        assertEquals(validator.askedTexts.get(1), validator.askedTexts.get(3));
        // The two queries of one scan never arrive as one call.
        assertTrue(validator.askedTexts.get(0).length() != validator.askedTexts.get(1).length());
    }
}
