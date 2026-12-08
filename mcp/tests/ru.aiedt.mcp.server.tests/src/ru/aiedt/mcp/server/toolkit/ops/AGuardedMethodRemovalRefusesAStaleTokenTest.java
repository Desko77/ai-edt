/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.modules.IModuleSource;
import ru.aiedt.mcp.server.support.modules.IModuleSourceProvider;
import ru.aiedt.mcp.server.support.modules.ModuleSources;

/**
 * Guarded method removal against a disposable in-memory module: the preview shows the exact span
 * and writes nothing; the apply only happens on the token the preview issued. A stale token, an
 * unrelated intervening edit, an ambiguous target or a provider refusal all leave the module
 * exactly as it was; a valid apply removes the span and a fresh read shows the neighbors intact.
 */
public class AGuardedMethodRemovalRefusesAStaleTokenTest
{
    private static final String PROJECT = "AiEdtMethodRemovalProbe"; //$NON-NLS-1$

    private static final String ADDRESS = "CommonModules/Disposal/Module.bsl"; //$NON-NLS-1$

    private static final String CRLF = "\r\n"; //$NON-NLS-1$

    private static final String MODULE = String.join(CRLF, List.of(
        "Процедура СоседняяСверху()", //$NON-NLS-1$
        "    Возврат;", //$NON-NLS-1$
        "КонецПроцедуры", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "// Описание удаляемой процедуры.", //$NON-NLS-1$
        "&НаСервере", //$NON-NLS-1$
        "Процедура Удаляемая(Параметр)", //$NON-NLS-1$
        "    Запрос.Текст = \"ВЫБРАТЬ 1\";", //$NON-NLS-1$
        "    Возврат;", //$NON-NLS-1$
        "КонецПроцедуры", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "// Чужой комментарий перед соседом.", //$NON-NLS-1$
        "Процедура СоседняяСнизу()", //$NON-NLS-1$
        "    Возврат;", //$NON-NLS-1$
        "КонецПроцедуры", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "Процедура УдаляемаяЕщё()", //$NON-NLS-1$
        "    Возврат;", //$NON-NLS-1$
        "КонецПроцедуры")); //$NON-NLS-1$

    private static final class Probe implements IModuleSourceProvider, IModuleSource
    {
        final List<String> lines = new ArrayList<>(List.of(MODULE.split("\r\n", -1))); //$NON-NLS-1$

        int writes;

        /** The provider's check throws, so the writer fails before the write step. */
        boolean throwInCheck;

        /** The provider applies the edit and then throws: a partial effect the caller cannot see. */
        boolean throwAfterApply;

        /** After a write, reading the module back fails. */
        boolean failReadAfterWrite;

        /** The writer reports an executed no-op, leaving the original module in place. */
        boolean leaveUnchangedOnWrite;

        /** lines() answers with the very list write() rewrites, as the SPI leaves it free to do. */
        boolean returnOwnLines;

        private boolean writtenSinceArm;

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
            return "CommonModule.Disposal"; //$NON-NLS-1$
        }

        @Override
        public List<String> lines()
        {
            if (failReadAfterWrite && writtenSinceArm)
            {
                throw new IllegalStateException("the probe cannot be read back"); //$NON-NLS-1$
            }
            return returnOwnLines ? lines : new ArrayList<>(lines);
        }

        @Override
        public IModuleSource.WriteCheck check(List<String> before, List<String> after,
            Map<String, String> options)
        {
            if (throwInCheck)
            {
                throw new IllegalStateException("the probe fails before the write"); //$NON-NLS-1$
            }
            IModuleSource.WriteCheck check = IModuleSource.WriteCheck.clear();
            if ("refuse".equals(options.get("probe"))) //$NON-NLS-1$ //$NON-NLS-2$
            {
                check.refusal = "the probe refuses this removal"; //$NON-NLS-1$
            }
            return check;
        }

        @Override
        public boolean write(List<String> newLines)
        {
            if (leaveUnchangedOnWrite)
            {
                return false;
            }
            if (newLines.equals(lines))
            {
                return false;
            }
            lines.clear();
            lines.addAll(newLines);
            writes++;
            if (failReadAfterWrite)
            {
                writtenSinceArm = true;
            }
            if (throwAfterApply)
            {
                throw new IllegalStateException("the probe fails after applying the write"); //$NON-NLS-1$
            }
            return true;
        }
    }

    private static Path root;

    private static IProject project;

    private static final Probe PROBE = new Probe();

    @BeforeClass
    public static void aProjectWithADisposableModule() throws Exception
    {
        root = Files.createTempDirectory("aiedt-method-removal"); //$NON-NLS-1$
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

    private static JsonObject call(String... extra)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", PROJECT); //$NON-NLS-1$
        params.put("modulePath", ADDRESS); //$NON-NLS-1$
        params.put("methodName", "Удаляемая"); //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i + 1 < extra.length; i += 2)
        {
            params.put(extra[i], extra[i + 1]);
        }
        return JsonParser.parseString(new MethodRemover().execute(params)).getAsJsonObject();
    }

    /** Every test starts from the same disposable module, so no test depends on another. */
    private static void resetModule()
    {
        PROBE.lines.clear();
        PROBE.lines.addAll(List.of(MODULE.split("\r\n", -1))); //$NON-NLS-1$
        PROBE.throwInCheck = false;
        PROBE.throwAfterApply = false;
        PROBE.failReadAfterWrite = false;
        PROBE.leaveUnchangedOnWrite = false;
        PROBE.returnOwnLines = false;
        PROBE.writtenSinceArm = false;
    }

    private static String previewToken()
    {
        JsonObject preview = call("mode", "preview"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(preview.get("success").getAsBoolean());
        return preview.get("token").getAsString(); //$NON-NLS-1$
    }

    /** The preview names the exact span, attachments included, and writes nothing. */
    @Test
    public void thePreviewNamesTheSpanAndWritesNothing()
    {
        resetModule();
        int before = PROBE.writes;
        JsonObject preview = call("mode", "preview"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(preview.get("success").getAsBoolean());
        assertEquals("preview", preview.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(5, preview.get("startLine").getAsInt()); //$NON-NLS-1$
        // The span ends at the method's own last line: the blank after it stays.
        assertEquals(10, preview.get("endLine").getAsInt()); //$NON-NLS-1$
        assertTrue(preview.get("spanText").getAsString().contains("// Описание удаляемой процедуры.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(preview.get("spanText").getAsString().contains("&НаСервере")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(preview.get("token").getAsString().length() == 64);
        assertEquals(before, PROBE.writes);
        assertEquals(MODULE.split("\r\n", -1).length, PROBE.lines.size()); //$NON-NLS-1$
    }

    /** A valid apply removes the span; a fresh read shows the neighbors and their comment intact. */
    @Test
    public void aValidApplyRemovesTheSpanAndKeepsTheNeighbors()
    {
        resetModule();
        String token = previewToken();
        JsonObject applied = call("mode", "apply", "token", token); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(applied.toString(), applied.get("success").getAsBoolean());
        assertEquals("removed", applied.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(PROBE.lines.stream().noneMatch(l -> l.contains("Удаляемая(Параметр)"))); //$NON-NLS-1$
        assertTrue(PROBE.lines.stream().noneMatch(l -> l.contains("&НаСервере"))); //$NON-NLS-1$
        assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("СоседняяСверху"))); //$NON-NLS-1$
        assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("СоседняяСнизу"))); //$NON-NLS-1$
        assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("// Чужой комментарий перед соседом."))); //$NON-NLS-1$
        // The apply answers with the line count a fresh read would show.
        assertTrue(applied.get("remainingLines").getAsInt() == PROBE.lines.size()); //$NON-NLS-1$
        // A surviving method whose name only shares a prefix must not read as the removed one
        // still being there.
        assertTrue(applied.toString(), !applied.get("methodStillThere").getAsBoolean()); //$NON-NLS-1$
    }

    /** A stale token - any edit anywhere between preview and apply - leaves the module intact. */
    @Test
    public void aStaleTokenLeavesTheModuleIntact()
    {
        resetModule();
        String token = previewToken();
        // An unrelated intervening edit far from the target method.
        PROBE.lines.add(0, "// правка между превью и применением"); //$NON-NLS-1$
        int before = PROBE.writes;
        int linesBefore = PROBE.lines.size();
        JsonObject refused = call("mode", "apply", "token", token); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(refused.get("success").getAsBoolean());
        assertTrue(refused.get("error").getAsString().toLowerCase().contains("changed")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(before, PROBE.writes);
        assertEquals(linesBefore, PROBE.lines.size());
        assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("Удаляемая"))); //$NON-NLS-1$
        PROBE.lines.remove(0);
    }

    /** A missing token, or an unknown one, is a refusal before anything is touched. */
    @Test
    public void aMissingOrUnknownTokenRefuses()
    {
        resetModule();
        int before = PROBE.writes;
        JsonObject noToken = call("mode", "apply"); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(noToken.get("success").getAsBoolean());
        JsonObject wrongToken = call("mode", "apply", "token", "deadbeef"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertFalse(wrongToken.get("success").getAsBoolean());
        assertEquals(before, PROBE.writes);
    }

    /** A duplicate method name is an ambiguous target: refusal, not a guess. */
    @Test
    public void duplicateNamesRefuse()
    {
        resetModule();
        PROBE.lines.add("Процедура Удаляемая()"); //$NON-NLS-1$
        PROBE.lines.add("КонецПроцедуры"); //$NON-NLS-1$
        try
        {
            JsonObject refused = call("mode", "preview"); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(refused.get("success").getAsBoolean());
            assertTrue(refused.get("error").getAsString().toLowerCase().contains("ambiguous")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            resetModule();
        }
    }

    /** An operator failure (the provider's refusal) leaves the module exactly as it was. */
    @Test
    public void anOperatorFailureLeavesTheModuleIntact()
    {
        resetModule();
        String token = previewToken();
        int linesBefore = PROBE.lines.size();
        try
        {
            JsonObject refused = call("mode", "apply", "token", token, "probe", "refuse"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            assertFalse(refused.toString(), refused.get("success").getAsBoolean());
            assertEquals("refused", refused.has("status") //$NON-NLS-1$ //$NON-NLS-2$
                ? refused.get("status").getAsString() : null); //$NON-NLS-1$
            assertEquals(linesBefore, PROBE.lines.size());
            assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("Удаляемая"))); //$NON-NLS-1$
        }
        finally
        {
            resetModule();
        }
    }

    /** dryRun is not a remove_method argument: apply refuses it and nothing is written. */
    @Test
    public void anApplyWithDryRunIsRefusedAndWritesNothing()
    {
        resetModule();
        String token = previewToken();
        int before = PROBE.writes;
        JsonObject refused = call("mode", "apply", "token", token, "dryRun", "true"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertFalse(refused.toString(), refused.get("success").getAsBoolean());
        assertTrue(refused.get("error").getAsString().contains("dryRun")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(before, PROBE.writes);
        assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("Удаляемая"))); //$NON-NLS-1$
    }

    /** skipSyntaxCheck cannot switch the writer's syntax guard off through remove_method. */
    @Test
    public void anApplyWithSkipSyntaxCheckIsRefusedAndWritesNothing()
    {
        resetModule();
        String token = previewToken();
        int before = PROBE.writes;
        JsonObject refused = call("mode", "apply", "token", token, "skipSyntaxCheck", "true"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertFalse(refused.toString(), refused.get("success").getAsBoolean());
        assertTrue(refused.get("error").getAsString().contains("skipSyntaxCheck")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(before, PROBE.writes);
        assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("Удаляемая"))); //$NON-NLS-1$
    }

    /** A writer failure before the write is not a removal: the outcome is unknown, module intact. */
    @Test
    public void aWriterFailureBeforeTheWriteIsNotARemoval()
    {
        resetModule();
        String token = previewToken();
        int before = PROBE.writes;
        PROBE.throwInCheck = true;
        try
        {
            JsonObject answer = call("mode", "apply", "token", token); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse(answer.toString(), answer.get("success").getAsBoolean());
            assertEquals("unknown", answer.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(before, PROBE.writes);
            assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("Удаляемая"))); //$NON-NLS-1$
        }
        finally
        {
            resetModule();
        }
    }

    /** A writer failure after a partial effect is reported unknown, never as a confirmed removal. */
    @Test
    public void aWriterFailureAfterAPartialEffectIsReportedUnknown()
    {
        resetModule();
        String token = previewToken();
        PROBE.throwAfterApply = true;
        try
        {
            JsonObject answer = call("mode", "apply", "token", token); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse(answer.toString(), answer.get("success").getAsBoolean());
            assertEquals("unknown", answer.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            resetModule();
        }
    }

    /** A writer success without the requested edit is not a confirmed removal. */
    @Test
    public void anUnchangedReadbackIsReportedUnknownNotRemoved()
    {
        resetModule();
        String token = previewToken();
        PROBE.leaveUnchangedOnWrite = true;
        try
        {
            JsonObject answer = call("mode", "apply", "token", token); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse(answer.toString(), answer.get("success").getAsBoolean());
            assertEquals("unknown", answer.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(PROBE.lines.stream().anyMatch(l -> l.contains("Удаляемая(Параметр)"))); //$NON-NLS-1$
        }
        finally
        {
            resetModule();
        }
    }

    /** A fresh read that fails after the write leaves the outcome unknown, not removed. */
    @Test
    public void aFailedFreshReadIsReportedUnknownNotRemoved()
    {
        resetModule();
        String token = previewToken();
        PROBE.failReadAfterWrite = true;
        try
        {
            JsonObject answer = call("mode", "apply", "token", token); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse(answer.toString(), answer.get("success").getAsBoolean());
            assertEquals("unknown", answer.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            resetModule();
        }
    }

    /**
     * The expected text is taken before the write, so a provider that answers {@code lines()} with
     * the very list it rewrites - which {@code IModuleSource} allows - still confirms the removal.
     */
    @Test
    public void aProviderThatRewritesItsOwnLinesListStillConfirmsTheRemoval()
    {
        resetModule();
        PROBE.returnOwnLines = true;
        try
        {
            String token = previewToken();
            JsonObject applied = call("mode", "apply", "token", token); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(applied.toString(), applied.get("success").getAsBoolean());
            assertEquals("removed", applied.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(PROBE.lines.stream().noneMatch(l -> l.contains("Удаляемая(Параметр)"))); //$NON-NLS-1$
        }
        finally
        {
            PROBE.returnOwnLines = false;
            resetModule();
        }
    }
}
