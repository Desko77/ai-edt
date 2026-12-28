/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Runs work driven by a caller-supplied regular expression on a worker thread with a bounded stack,
 * so a {@link StackOverflowError} ends that thread rather than escaping the tool call.
 * <p>
 * Java's regex engine recurses for a repeated group: {@code (a|a)*$} descends once per character.
 * On a long enough line it exhausts the thread's stack, which no {@code catch (Exception)} sees and
 * no time budget prevents - the stack runs out in milliseconds, before the clock is read. The same
 * work on a worker thread lets the tool catch exactly the stack overflow at that boundary and
 * answer with its ordinary refusal, while the caller's stack stays whole.
 * </p>
 * <p>
 * The worker gets an explicit stack of the JVM's usual default size. That keeps an ordinary
 * pattern on a long line matching as it did before, and keeps the limit the same wherever the tool
 * call runs; a larger stack would only let a pathological pattern recurse further before the
 * unavoidable refusal.
 * </p>
 */
final class RegexStackGuard
{
    /**
     * The stack given to the scanning thread: one megabyte, the usual HotSpot default for a
     * Windows or Linux thread.
     */
    static final long STACK_BYTES = 1L << 20;

    private RegexStackGuard()
    {
        // Utility.
    }

    /**
     * The outcome of one guarded run: either the value the body returned or the throwable that
     * ended it.
     *
     * @param <T> the value type
     */
    static final class Outcome<T>
    {
        final T value;

        final Throwable failure;

        Outcome(T value, Throwable failure)
        {
            this.value = value;
            this.failure = failure;
        }
    }

    /**
     * Work that can fail with a checked exception as well - a regex scan reads Eclipse resources.
     *
     * @param <T> the value type
     */
    @FunctionalInterface
    interface Body<T>
    {
        /**
         * @return the value the caller needs
         * @throws Exception when the work fails
         */
        T run() throws Exception;
    }

    /**
     * Compiles a search pattern. The tools run it through {@link #run} like matching, so a stack
     * overflow in the pattern parser is caught at the same boundary. A test can pass a compiler
     * that throws the error without building a pattern that exhausts the stack.
     */
    @FunctionalInterface
    interface PatternCompiler
    {
        /**
         * @param expression the regular-expression text
         * @param flags the pattern flags
         * @return the compiled pattern
         */
        Pattern compile(String expression, int flags);
    }

    /**
     * Constructs a daemon worker on the guarded stack, without starting it.
     *
     * @param name the thread name
     * @param task the work to run
     * @return the unstarted worker
     */
    static Thread newWorker(String name, Runnable task)
    {
        Thread worker = new Thread(null, task, name, STACK_BYTES);
        worker.setDaemon(true);
        return worker;
    }

    /**
     * Runs the body on a fresh worker thread with {@link #STACK_BYTES} of stack and waits for it.
     * <p>
     * Any throwable is carried back: the tool decides what a stack overflow means and rethrows
     * everything else unchanged. The caller's interrupt flag is restored after an interrupted
     * wait, and the worker is interrupted so a scan already under way stops at its next checkpoint.
     * </p>
     *
     * @param threadName the worker's name, for a thread dump
     * @param body the work to run
     * @return its value or the throwable that ended it
     * @param <T> the value type
     */
    static <T> Outcome<T> run(String threadName, Body<T> body)
    {
        final AtomicReference<Outcome<T>> slot = new AtomicReference<>();
        Thread worker = newWorker(threadName, () ->
        {
            try
            {
                slot.set(new Outcome<>(body.run(), null));
            }
            catch (Throwable failure)
            {
                // Kept for the caller: the stack overflow this thread exists for, or any other
                // failure the caller rethrows on its own thread.
                slot.set(new Outcome<>(null, failure));
            }
        });
        boolean interrupted = false;
        worker.start();
        while (true)
        {
            try
            {
                worker.join();
                break;
            }
            catch (InterruptedException e)
            {
                interrupted = true;
                worker.interrupt();
            }
        }
        if (interrupted)
        {
            Thread.currentThread().interrupt();
        }
        Outcome<T> outcome = slot.get();
        return outcome != null ? outcome : new Outcome<>(null,
            new IllegalStateException("Regex search worker returned no outcome")); //$NON-NLS-1$
    }

    /**
     * The ordinary tool refusal for a scan whose caller-supplied regex ran out of stack.
     * <p>
     * It opens with {@code Error:} so the router marks the result {@code isError}, names the
     * argument that carried the pattern, states both causes the caller can act on, names the
     * module when one was being matched, and says what to change. It deliberately does not print
     * the JVM exception class: the agent needs the cause and the next step, not the internals.
     * </p>
     *
     * @param argument the argument that carried the pattern
     * @param module the module or schema being matched when the stack ran out, or {@code null}
     * @param narrowHint the tool's own arguments for narrowing the search area
     * @return the refusal text
     */
    static String stackOverflowRefusal(String argument, String module, String narrowHint)
    {
        StringBuilder message = new StringBuilder();
        message.append("Error: the regular expression in argument '").append(argument) //$NON-NLS-1$
            .append("' is too complex for the text being searched, or the text is too large for this pattern: matching ran out of stack"); //$NON-NLS-1$
        if (module != null && !module.isEmpty())
        {
            message.append(" while scanning ").append(module); //$NON-NLS-1$
        }
        message.append(". Simplify the pattern (avoid nested or repeated groups that recurse once per character), or narrow the search area with ") //$NON-NLS-1$
            .append(narrowHint).append(", then try again."); //$NON-NLS-1$
        return message.toString();
    }

    /**
     * Turns a failure carried back by {@link #run} into the throwable the calling thread can raise.
     *
     * @param failure the throwable the body ended with
     * @return a runtime exception or an error to throw; a checked exception is wrapped
     */
    static RuntimeException unchecked(Throwable failure)
    {
        if (failure instanceof RuntimeException)
        {
            return (RuntimeException)failure;
        }
        if (failure instanceof Error)
        {
            throw (Error)failure;
        }
        return new IllegalStateException(failure);
    }
}
