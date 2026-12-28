/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.junit.Test;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/**
 * A typed argument refusal that reaches the facade's per-operation error handler is the caller's
 * mistake to correct, not a server fault. It still answers as an error, but must not be logged at
 * ERROR with a stack trace - the level the background worker already uses for the same refusal.
 */
public class ATypedRefusalIsNotLoggedAsAnErrorTest
{
    @Test
    public void aTypedRefusalInAnswerForIsNotLoggedAsAnErrorWithAStackTrace()
    {
        List<IStatus> logged = new ArrayList<>();
        ILogListener listener = (status, plugin) -> {
            if (status.getSeverity() == IStatus.ERROR
                && String.valueOf(status.getMessage()).contains("edit_metadata")) //$NON-NLS-1$
            {
                synchronized (logged)
                {
                    logged.add(status);
                }
            }
        };
        Activator.getDefault().getLog().addLogListener(listener);
        String answer;
        try
        {
            answer = EditMetadataTool.answerFor("create_object", //$NON-NLS-1$
                new ArgumentValueRefusedException("server", "tru", "is not a boolean", "true or false")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        finally
        {
            Activator.getDefault().getLog().removeLogListener(listener);
        }

        assertTrue(answer, answer.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("server")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("tru")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Allowed form:")); //$NON-NLS-1$
        synchronized (logged)
        {
            assertFalse("a typed argument refusal must not be an ERROR entry: " + logged, //$NON-NLS-1$
                !logged.isEmpty());
        }
    }
}
