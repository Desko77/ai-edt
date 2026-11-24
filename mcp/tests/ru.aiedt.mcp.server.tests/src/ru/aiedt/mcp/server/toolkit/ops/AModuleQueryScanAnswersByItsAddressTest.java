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
import java.util.Collection;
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
 * The module query scanner answers by a module address: one snapshot is read, each recoverable
 * query is reported with its place, and a scan that checked nothing says so instead of passing as
 * validation. The probe project carries no EDT model, so per-query validation is honestly not
 * checked here - which is exactly the verdict this test pins, together with narrowing to a method
 * and the refusal for a method the module does not declare.
 */
public class AModuleQueryScanAnswersByItsAddressTest
{
    private static final String PROJECT = "AiEdtModuleQueryProbe"; //$NON-NLS-1$

    private static final String ADDRESS = "CommonModules/QueryBuilder/Module.bsl"; //$NON-NLS-1$

    private static final class Probe implements IModuleSourceProvider, IModuleSource
    {
        final List<String> lines = new ArrayList<>(List.of(
            "Процедура ПодборТоваров()", //$NON-NLS-1$
            "    Запрос = Новый Запрос;", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ", //$NON-NLS-1$
            "        |ИЗ Справочник.Товары", //$NON-NLS-1$
            "        |ГДЕ Ссылка = &Ссылка\";", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Процедура Динамическая(ИмяТаблицы)", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ * ИЗ \" + ИмяТаблицы;", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Процедура БезЗапросов()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры")); //$NON-NLS-1$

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
            return candidate == project ? List.of(this) : List.of();
        }

        @Override
        public String coverage(Collection<IProject> projects, String what)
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
            return "CommonModule.QueryBuilder"; //$NON-NLS-1$
        }

        @Override
        public List<String> lines()
        {
            return new ArrayList<>(lines);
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
        root = Files.createTempDirectory("aiedt-module-query"); //$NON-NLS-1$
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

    private static JsonObject answer(String... extra)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", PROJECT); //$NON-NLS-1$
        params.put("modulePath", ADDRESS); //$NON-NLS-1$
        for (int i = 0; i + 1 < extra.length; i += 2)
        {
            params.put(extra[i], extra[i + 1]);
        }
        return JsonParser.parseString(new ModuleQueryValidator().execute(params)).getAsJsonObject();
    }

    /** Each recoverable query is one entry with its place; a dynamic one is not checked, not silent. */
    @Test
    public void everyRecoverableQueryIsReportedWithItsPlace()
    {
        JsonObject whole = answer();
        assertTrue(whole.get("success").getAsBoolean());
        JsonArray queries = whole.getAsJsonArray("queries");
        assertEquals(2, queries.size());
        JsonObject first = queries.get(0).getAsJsonObject();
        assertEquals("ПодборТоваров", first.getAsJsonObject("location").get("methodName").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(3, first.getAsJsonObject("location").get("startLine").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(5, first.getAsJsonObject("location").get("endLine").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(first.get("queryText").getAsString().contains("ИЗ Справочник.Товары")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject second = queries.get(1).getAsJsonObject();
        assertEquals("notChecked", second.get("verdict").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(second.get("reason").getAsString().length() > 0);
        // The probe project carries no EDT model, so the static query cannot be confirmed either:
        // it is not checked with the reason, never valid.
        assertTrue(first.get("verdict").getAsString(), //$NON-NLS-1$
            "notChecked".equals(first.get("verdict").getAsString())); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, whole.getAsJsonObject("counts").get("notChecked").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, whole.getAsJsonObject("counts").get("valid").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, whole.getAsJsonObject("counts").get("invalid").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Narrowing to a method scans only that method's span. */
    @Test
    public void narrowingToAMethodScansOnlyItsSpan()
    {
        JsonObject narrowed = answer("methodName", "Динамическая"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonArray queries = narrowed.getAsJsonArray("queries");
        assertEquals(1, queries.size());
        assertEquals("Динамическая", //$NON-NLS-1$
            queries.get(0).getAsJsonObject().getAsJsonObject("location").get("methodName") //$NON-NLS-1$ //$NON-NLS-2$
                .getAsString());
        assertTrue(narrowed.get("scannedMethodName").getAsString().equals("Динамическая")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** An empty scan is never a successful validation: it says it checked nothing. */
    @Test
    public void anEmptyScanDoesNotPassAsValidation()
    {
        JsonObject empty = answer("methodName", "БезЗапросов"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(empty.get("success").getAsBoolean());
        assertEquals(0, empty.getAsJsonArray("queries").size());
        assertTrue(empty.has("note"));
        assertTrue(empty.get("note").getAsString(), //$NON-NLS-1$
            empty.get("note").getAsString().contains("no statically recoverable")); //$NON-NLS-1$
        assertTrue("an empty scan must not claim validity", !empty.has("allValid")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A method the module does not declare is a refusal that names what is there. */
    @Test
    public void anUnknownMethodIsRefusedWithTheDeclaredOnes()
    {
        JsonObject refused = answer("methodName", "НетТакой"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(!refused.get("success").getAsBoolean());
        assertTrue(refused.get("error").getAsString().contains("НетТакой")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refused.get("error").getAsString().contains("ПодборТоваров")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
