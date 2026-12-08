/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The deletion decision is preview-only whenever dryRun is explicit, without relaxing confirmation
 * for an ordinary apply. This is a pure no-mutation seam: no workspace, UI or refactoring service is
 * entered by these assertions.
 */
public class MetadataObjectDeleterPreviewTest
{
    /** Explicit dryRun wins over either value of confirm. */
    @Test
    public void explicitDryRunAlwaysPreviews()
    {
        assertFalse(MetadataObjectDeleter.shouldApplyDeletion(false, true));
        assertFalse("dryRun must win even when deletion was confirmed", //$NON-NLS-1$
            MetadataObjectDeleter.shouldApplyDeletion(true, true));
    }

    /** Without dryRun the existing explicit-confirmation contract is unchanged. */
    @Test
    public void anOrdinaryApplyStillRequiresConfirmation()
    {
        assertFalse(MetadataObjectDeleter.shouldApplyDeletion(false, false));
        assertTrue(MetadataObjectDeleter.shouldApplyDeletion(true, false));
    }
}
