package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.*;
import java.util.Map;
import org.junit.Test;

import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/** Public preflight contracts do not require a launched client or an infobase. */
public class AVanessaScenarioDefaultsToTestManagerTest
{
    @Test public void schemaDocumentsManagerDefaultForArbitraryScenarios()
    {
        assertFalse(new VanessaTool().getInputSchema().contains("Start as test manager (default false)"));
    }
    @Test public void malformedAddinRefusesBeforeRuntimeLookup()
    {
        try
        {
            new VanessaTool().execute(Map.of("vanessaExt", "perhaps"));
            fail("a vanessaExt value outside the boolean spellings must be refused");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("vanessaExt"));
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:"));
        }
    }
    @Test public void timeoutIsDocumentedAsObservationNotProcessKill()
    {
        assertTrue(new VanessaTool().getInputSchema().contains("observation deadline"));
    }
    @Test public void schemaExposesExplicitAddinForAllInputModes()
    {
        assertTrue(new VanessaTool().getInputSchema().contains("\"vanessaExt\""));
    }
}
