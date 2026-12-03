/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.ops.MethodRemovalPlans.Plan;
import ru.aiedt.mcp.server.toolkit.ops.MethodRemover.WriteOutcome;

/**
 * The write contract of {@link MethodRemover}. Core writer controls are built explicitly, while
 * provider-owned options still reach {@code IModuleSource.check}. Only an executed write can read
 * as a removal: a refusal, an exception, a preview or an answer outside the contract never does.
 */
public class MethodRemoverWriteContractTest
{
    private static Map<String, String> request(Map<String, String> params)
    {
        return MethodRemover.writeRequest(params, "Proj", "CommonModules/Disposal/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            new Plan("Удаляемая", 5, 10), "Процедура Удаляемая()", true, false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static WriteOutcome classify(String answer)
    {
        return MethodRemover.classifyWriteAnswer(answer);
    }

    /** The writer request carries the address, the edit plan and the declared options. */
    @Test
    public void theWriteRequestIsAnExplicitCoreAllowlist()
    {
        Map<String, String> write = request(Map.of());
        assertEquals(ModuleSourceWriter.MODE_DELETE_LINES, write.get("mode")); //$NON-NLS-1$
        assertEquals("Proj", write.get("projectName")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("CommonModules/Disposal/Module.bsl", write.get("modulePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("5", write.get("lineFrom")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("10", write.get("lineTo")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Процедура Удаляемая()", write.get("expectedText")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("true", write.get("validateAfterWrite")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("false", write.get("confirmFullReplace")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(write.toString(), 8, write.size());
    }

    /** Provider-owned options survive without acquiring control over the core writer. */
    @Test
    public void providerOptionsSurviveTheCoreBoundary()
    {
        Map<String, String> params = new HashMap<>();
        params.put("probe", "refuse"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("handlerChanges", "refuse"); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, String> write = request(params);
        assertEquals("refuse", write.get("probe")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("refuse", write.get("handlerChanges")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(write.toString(), 10, write.size());
    }

    /** No caller value can replace a writer-owned control or smuggle an unsupported mode. */
    @Test
    public void callerValuesCannotControlCoreWriterBehavior()
    {
        Map<String, String> params = new HashMap<>();
        params.put("mode", ModuleSourceWriter.MODE_REPLACE); //$NON-NLS-1$
        params.put("projectName", "Other"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "CommonModules/Other/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("lineFrom", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("lineTo", "999"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedText", "wrong"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", "Other"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("source", "replacement"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("content", "replacement"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("dryRun", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("skipSyntaxCheck", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("normalizeInvalidCharacters", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectName", "CommonModule.Other"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("token", "caller-token"); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, String> write = request(params);
        assertEquals(ModuleSourceWriter.MODE_DELETE_LINES, write.get("mode")); //$NON-NLS-1$
        assertEquals("Proj", write.get("projectName")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("CommonModules/Disposal/Module.bsl", write.get("modulePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("5", write.get("lineFrom")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("10", write.get("lineTo")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Процедура Удаляемая()", write.get("expectedText")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(write.toString(), write.containsKey("dryRun")); //$NON-NLS-1$
        assertFalse(write.toString(), write.containsKey("skipSyntaxCheck")); //$NON-NLS-1$
        assertFalse(write.toString(), write.containsKey("source")); //$NON-NLS-1$
        assertFalse(write.toString(), write.containsKey("content")); //$NON-NLS-1$
        assertFalse(write.toString(), write.containsKey("normalizeInvalidCharacters")); //$NON-NLS-1$
        assertFalse(write.toString(), write.containsKey("objectName")); //$NON-NLS-1$
        assertFalse(write.toString(), write.containsKey("token")); //$NON-NLS-1$
        assertEquals(write.toString(), 8, write.size());
    }

    /** The writer's documented refusal - an "Error:" answer - reads as refused, nothing written. */
    @Test
    public void anErrorAnswerIsARefusal()
    {
        assertEquals(WriteOutcome.REFUSED, classify("Error: the module has no method named 'X'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(WriteOutcome.REFUSED, classify("tool: write_module_source\nstatus: error")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The writer's exception contract is not a refusal: the write's effect is unknown. */
    @Test
    public void anExceptionAnswerIsNotARefusal()
    {
        assertEquals(WriteOutcome.FAILED, classify("Failed while writing the file: disk full")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A preview answer is not an executed write, however successful it reads. */
    @Test
    public void aPreviewAnswerIsNotAnExecutedWrite()
    {
        assertEquals(WriteOutcome.PREVIEW, classify(
            "tool: write_module_source\nstatus: preview\ndryRun: true\n\n## Preview (Dry Run)")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Only the writer's executed-write contract classifies as executed. */
    @Test
    public void anExecutedWriteAnswerIsExecuted()
    {
        assertEquals(WriteOutcome.EXECUTED, classify(
            "tool: write_module_source\nmode: deleteLines\nstatus: success\nlinesAfter: 3\nsyntaxCheck: passed")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Anything outside the documented contracts cannot establish the result. */
    @Test
    public void anUnrecognizedAnswerCannotEstablishTheResult()
    {
        assertEquals(WriteOutcome.FAILED, classify("")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(WriteOutcome.FAILED, classify(null)); //$NON-NLS-1$
        assertEquals(WriteOutcome.FAILED, classify("something else")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
