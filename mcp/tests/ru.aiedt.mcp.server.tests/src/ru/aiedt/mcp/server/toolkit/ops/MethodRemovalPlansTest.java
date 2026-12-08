/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.ops.MethodRemovalPlans.Outcome;
import ru.aiedt.mcp.server.toolkit.ops.MethodRemovalPlans.Plan;

/**
 * Unit tests for {@link MethodRemovalPlans}, the pure planner behind guarded method removal. The
 * span it previews is exactly what an apply would delete: the method, its unambiguously attached
 * description and annotations, and nothing else - comments, neighbors and structural directives
 * stay. The token it returns changes when anything in the module changes.
 */
public class MethodRemovalPlansTest
{
    private static Outcome plan(String... lines)
    {
        return MethodRemovalPlans.plan(List.of(lines), "Удаляемая"); //$NON-NLS-1$
    }

    /** The preview span covers the method alone when nothing is attached. */
    @Test
    public void aBareMethodSpansItself()
    {
        Outcome outcome = plan("Процедура Первая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(5, outcome.plan().startLine);
        assertEquals(7, outcome.plan().endLine);
    }

    /** An unambiguously attached description and annotations travel with the method. */
    @Test
    public void attachedDescriptionAndAnnotationsTravel()
    {
        Outcome outcome = plan("Процедура Первая()", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "// Описание удаляемой.", //$NON-NLS-1$
            "// Вторая строка описания.", //$NON-NLS-1$
            "&НаСервере", //$NON-NLS-1$
            "Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(4, outcome.plan().startLine);
        assertEquals(9, outcome.plan().endLine);
    }

    /** A blank line between the comment and the method separates them: the comment stays. */
    @Test
    public void aBlankSeparatedCommentStays()
    {
        Outcome outcome = plan("// Чужой комментарий над областью.", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(3, outcome.plan().startLine);
    }

    /** A comment separated from a directive by a blank line is not the method's: it stays. */
    @Test
    public void aCommentAboveABlankBeforeADirectiveStays()
    {
        Outcome outcome = plan("// Чужой комментарий, отделённый пустой строкой.", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "&НаСервере", //$NON-NLS-1$
            "Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(3, outcome.plan().startLine);
        assertEquals(6, outcome.plan().endLine);
    }

    /** Blanks between the directives of one group are admitted: the whole group travels. */
    @Test
    public void blanksBetweenDirectivesStillTravel()
    {
        Outcome outcome = plan("&НаСервере", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "&НаКлиенте", //$NON-NLS-1$
            "Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(1, outcome.plan().startLine);
        assertEquals(6, outcome.plan().endLine);
    }

    /** A comment above a blank before a multi-directive group still stays out of the span. */
    @Test
    public void aCommentAboveABlankBeforeADirectiveGroupStays()
    {
        Outcome outcome = plan("// Чужой комментарий, отделённый пустой строкой.", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "&НаСервере", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "&НаКлиенте", //$NON-NLS-1$
            "Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(3, outcome.plan().startLine);
        assertEquals(8, outcome.plan().endLine);
    }

    /** Region and preprocessor directives are structural: never part of the method's span. */
    @Test
    public void regionDirectivesAreStructural()
    {
        Outcome outcome = plan("#Область Служебное", //$NON-NLS-1$
            "Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "#КонецОбласти"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(2, outcome.plan().startLine);
        assertEquals(4, outcome.plan().endLine);
    }

    /** A trailing blank is not part of the span: the span ends at the method's own last line. */
    @Test
    public void aTrailingBlankIsNotPartOfTheSpan()
    {
        Outcome outcome = plan("Процедура Первая()", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Процедура Последняя()", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(4, outcome.plan().startLine);
        assertEquals(6, outcome.plan().endLine);
    }

    /** The last method's trailing blank is swallowed when nothing follows it. */
    @Test
    public void theLastMethodKeepsItsSpanTightWhenNoBlankFollows()
    {
        Outcome outcome = plan("Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "Процедура Соседняя()", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(outcome.found());
        assertEquals(1, outcome.plan().startLine);
        assertEquals(3, outcome.plan().endLine);
    }

    /** Duplicate method names are an ambiguous target: refusal, not a guess. */
    @Test
    public void duplicateNamesRefuse()
    {
        Outcome outcome = MethodRemovalPlans.plan(List.of("Процедура Удаляемая()", //$NON-NLS-1$
            "КонецПроцедуры", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Функция Удаляемая()", //$NON-NLS-1$
            "КонецФункции"), "Удаляемая"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(outcome.toString(), outcome.duplicate());
        assertNull(outcome.plan());
    }

    /** A missing method is not found, and the outcome says so. */
    @Test
    public void aMissingMethodIsNotFound()
    {
        Outcome outcome = MethodRemovalPlans.plan(List.of("Процедура Другая()", //$NON-NLS-1$
            "КонецПроцедуры"), "Удаляемая"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(outcome.notFound());
    }

    /** A method whose end cannot be found is refused rather than half-planned. */
    @Test
    public void anUnterminatedMethodRefuses()
    {
        Outcome outcome = MethodRemovalPlans.plan(List.of("Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;"), "Удаляемая"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(outcome.unterminated());
    }

    /** The token identifies the whole snapshot: any edit anywhere changes it. */
    @Test
    public void theTokenCoversTheWholeSnapshot()
    {
        List<String> before = List.of("Процедура Удаляемая()", "    Возврат;", //$NON-NLS-1$ //$NON-NLS-2$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(MethodRemovalPlans.snapshotToken(before),
            MethodRemovalPlans.snapshotToken(before));
        // An edit far from the method still changes the token.
        List<String> edited = List.of("// новая первая строка", //$NON-NLS-1$
            "Процедура Удаляемая()", "    Возврат;", "КонецПроцедуры"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNotEquals(MethodRemovalPlans.snapshotToken(before),
            MethodRemovalPlans.snapshotToken(edited));
        assertNotNull(MethodRemovalPlans.snapshotToken(before));
        assertEquals(64, MethodRemovalPlans.snapshotToken(before).length());
    }

    /** The span text is exactly the lines the span covers, so a caller can see what leaves. */
    @Test
    public void theSpanTextIsTheExactSpan()
    {
        Outcome outcome = plan("Процедура Удаляемая()", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        Plan span = outcome.plan();
        assertEquals("Процедура Удаляемая()\n    Возврат;\nКонецПроцедуры", //$NON-NLS-1$
            MethodRemovalPlans.spanText(List.of("Процедура Удаляемая()", "    Возврат;", //$NON-NLS-1$ //$NON-NLS-2$
                "КонецПроцедуры"), span));
    }
}
