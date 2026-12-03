/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;

/**
 * The exact span a guarded method removal would delete, and the token that ties a preview to the
 * snapshot it was taken from.
 * <p>
 * The span covers the method itself, its unambiguously attached description comments and
 * {@code &} compile directives - lines that stand directly above the declaration with no blank
 * line in the way, with blanks admitted only between directives the way the writer admits them.
 * {@code #} region and preprocessor lines are structural and never travel with a method: deleting
 * one would orphan its closing half. The span ends at the method's own last line, so a blank
 * after it survives. A method the module declares twice is an ambiguous target, and a method
 * whose end cannot be found is refused rather than half-planned.
 * </p>
 * <p>
 * The snapshot token is a SHA-256 over the whole module text, so any edit anywhere - not only
 * inside the span - makes a previewed token stale. This is a pure planner: it computes and
 * describes, it never writes.
 * </p>
 */
public final class MethodRemovalPlans
{
    private MethodRemovalPlans()
    {
    }

    /** The removal plan for one method: what would leave, and from where. */
    public static final class Plan
    {
        /** The method name as the module declares it. */
        public final String methodName;

        /** The first line of the span, 1-based, attachments included. */
        public final int startLine;

        /** The last line of the span, 1-based, inclusive. */
        public final int endLine;

        Plan(String methodName, int startLine, int endLine)
        {
            this.methodName = methodName;
            this.startLine = startLine;
            this.endLine = endLine;
        }
    }

    /** What planning one method produced: a plan, or the reason there is none. */
    public static final class Outcome
    {
        private final Plan plan;

        private final String refusal;

        private Outcome(Plan plan, String refusal)
        {
            this.plan = plan;
            this.refusal = refusal;
        }

        /**
         * @return whether a plan came out
         */
        public boolean found()
        {
            return plan != null;
        }

        /**
         * @return the plan, or {@code null} when planning refused
         */
        public Plan plan()
        {
            return plan;
        }

        /**
         * @return the refusal wording, or {@code null} when a plan came out
         */
        public String refusal()
        {
            return refusal;
        }

        /**
         * @return whether the method is absent from the module
         */
        public boolean notFound()
        {
            return refusal != null && refusal.contains("declares no method"); //$NON-NLS-1$
        }

        /**
         * @return whether the name is declared more than once, an ambiguous target
         */
        public boolean duplicate()
        {
            return refusal != null && refusal.contains("ambiguous"); //$NON-NLS-1$
        }

        /**
         * @return whether the method's end could not be found
         */
        public boolean unterminated()
        {
            return refusal != null && refusal.contains("closes"); //$NON-NLS-1$
        }
    }

    /**
     * Plans the removal of one method from a module snapshot.
     *
     * @param lines the module lines, no line terminators
     * @param methodName the method name, matched case-insensitively as BSL matches it
     * @return the plan, or the refusal that says why there is none
     */
    public static Outcome plan(List<String> lines, String methodName)
    {
        int declared = 0;
        int declaration = -1;
        for (int i = 0; i < lines.size(); i++)
        {
            Matcher header = BslModuleAccess.METHOD_START_PATTERN.matcher(lines.get(i));
            if (header.find() && header.group(1) != null
                && header.group(1).equalsIgnoreCase(methodName))
            {
                declared++;
                declaration = i;
            }
        }
        if (declared == 0)
        {
            return new Outcome(null, "the module declares no method '" + methodName + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (declared > 1)
        {
            return new Outcome(null, "the name '" + methodName + "' is ambiguous: the module " //$NON-NLS-1$ //$NON-NLS-2$
                + "declares it " + declared + " times, and removal refuses to guess which one"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        int start = attachmentStart(lines, declaration);
        int end = -1;
        for (int i = declaration + 1; i < lines.size(); i++)
        {
            if (BslModuleAccess.METHOD_END_PATTERN.matcher(lines.get(i)).find())
            {
                end = i;
                break;
            }
        }
        if (end < 0)
        {
            return new Outcome(null, "no EndProcedure/EndFunction closes method '" + methodName //$NON-NLS-1$
                + "', so its span cannot be known and nothing is removed"); //$NON-NLS-1$
        }

        // The span ends at the method's own last line. A trailing blank is deliberately left
        // alone: the write's expected-text net normalizes trailing blank lines away, so a span
        // that ended in one could not be verified against what the module actually holds, and an
        // unverifiable span is a span the guard cannot hold.
        return new Outcome(new Plan(methodName, start + 1, end + 1), null);
    }

    /**
     * The exact text of a span, as the caller would see it leave.
     *
     * @param lines the module lines the plan was computed from
     * @param plan the plan
     * @return the span's lines joined with {@code \n}
     */
    public static String spanText(List<String> lines, Plan plan)
    {
        return String.join("\n", lines.subList(plan.startLine - 1, plan.endLine)); //$NON-NLS-1$
    }

    /**
     * A token that identifies the whole module snapshot.
     *
     * @param lines the module lines, no line terminators
     * @return the SHA-256 of the joined text, as 64 hexadecimal characters
     */
    public static String snapshotToken(List<String> lines)
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256"); //$NON-NLS-1$
            byte[] hash = digest.digest(String.join("\n", lines) //$NON-NLS-1$
                .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        }
        catch (NoSuchAlgorithmException e)
        {
            // SHA-256 is mandated by the Java specification; a JVM without it cannot answer at all.
            throw new IllegalStateException("SHA-256 is not available", e); //$NON-NLS-1$
        }
    }

    /**
     * Walks upward from the declaration over what unambiguously belongs to the method: its
     * description comments and {@code &} directives. {@code #} lines are structural and stop the
     * walk; a blank line stops it too, except between directives, the way the writer's span walk
     * admits them.
     *
     * @param lines the module lines
     * @param declaration the declaration line's index
     * @return the span's starting index, attachments included
     */
    private static int attachmentStart(List<String> lines, int declaration)
    {
        int start = declaration;
        boolean previousWasDirective = false;
        boolean blankAfterDirective = false;
        for (int k = declaration - 1; k >= 0; k--)
        {
            String line = lines.get(k).trim();
            if (line.isEmpty() && previousWasDirective)
            {
                // Only another directive may continue the group across this blank.
                blankAfterDirective = true;
                continue;
            }
            if (line.startsWith("//")) //$NON-NLS-1$
            {
                if (blankAfterDirective)
                {
                    // A comment above the blank does not belong to the directive group below it.
                    break;
                }
                start = k;
                previousWasDirective = false;
            }
            else if (line.startsWith("&")) //$NON-NLS-1$
            {
                start = k;
                previousWasDirective = true;
                blankAfterDirective = false;
            }
            else
            {
                break;
            }
        }
        return start;
    }
}
