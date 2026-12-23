/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform;

import static org.junit.Assert.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.junit.Test;

/** Manual only: run with {@code -Dtest=OrdinaryFormLocatorBenchmark -DfailIfNoTests=false}. */
public class OrdinaryFormLocatorBenchmark
{
    private static final int OBJECTS_PER_TYPE = 1000;

    private static final int REPEATS = 5;

    @Test
    public void compareWalksOfTheSameLargeManagedProject() throws Exception
    {
        Path root = Files.createTempDirectory("aiedt-locator-benchmark"); //$NON-NLS-1$
        try
        {
            benchmark(Files.createDirectory(root.resolve("src"))); //$NON-NLS-1$
        }
        finally
        {
            OrdinaryFormLocatorTest.deleteTree(root);
        }
    }

    private static void benchmark(Path src) throws Exception
    {
        List<String> types = List.of("Catalogs", "Documents", "Reports", "DataProcessors"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (String type : types)
        {
            for (int i = 0; i < OBJECTS_PER_TYPE; i++)
            {
                Path object = src.resolve(type).resolve("Object" + i); //$NON-NLS-1$
                OrdinaryFormLocatorTest.put(object, "ObjectModule.bsl"); //$NON-NLS-1$
                OrdinaryFormLocatorTest.put(object, "ManagerModule.bsl"); //$NON-NLS-1$
                for (int j = 0; j < 3; j++)
                {
                    Path form = object.resolve("Forms/Form" + j); //$NON-NLS-1$
                    OrdinaryFormLocatorTest.put(form, "Form.form"); //$NON-NLS-1$
                    OrdinaryFormLocatorTest.put(form, "Module.bsl"); //$NON-NLS-1$
                }
                for (int j = 0; j < 4; j++)
                {
                    Path template = object.resolve("Templates/Template" + j + "/Resources"); //$NON-NLS-1$ //$NON-NLS-2$
                    OrdinaryFormLocatorTest.put(template, "Layout.mxl"); //$NON-NLS-1$
                    OrdinaryFormLocatorTest.put(template, "Data.xml"); //$NON-NLS-1$
                }
            }
        }
        long entries;
        try (var tree = Files.walk(src))
        {
            entries = tree.count();
        }
        // Warm both implementations once, and verify that the fixture has no ordinary forms.
        assertEquals(List.of(), OrdinaryFormLocatorTest.legacy(src));
        assertEquals(List.of(), OrdinaryFormLocatorTest.located(src));
        double[] legacy = new double[REPEATS];
        double[] directed = new double[REPEATS];
        for (int i = 0; i < REPEATS; i++)
        {
            // Alternate order so that neither always runs first.
            if (i % 2 == 0)
            {
                legacy[i] = measure(src, true);
                directed[i] = measure(src, false);
            }
            else
            {
                directed[i] = measure(src, false);
                legacy[i] = measure(src, true);
            }
        }
        System.out.printf(Locale.ROOT, "BENCH objects=%d entries=%d java=%s%n", //$NON-NLS-1$
            types.size() * OBJECTS_PER_TYPE, entries, Runtime.version());
        print("full walk", legacy); //$NON-NLS-1$
        print("directed walk", directed); //$NON-NLS-1$
    }

    private static double measure(Path src, boolean legacy) throws Exception
    {
        long started = System.nanoTime();
        var forms = legacy ? OrdinaryFormLocatorTest.legacy(src) : OrdinaryFormLocatorTest.located(src);
        double elapsed = (System.nanoTime() - started) / 1_000_000.0;
        assertEquals(List.of(), forms);
        return elapsed;
    }

    private static void print(String traversal, double[] times)
    {
        double[] ordered = times.clone();
        Arrays.sort(ordered);
        System.out.printf(Locale.ROOT, "BENCH %s ms=%s medianMs=%.1f%n", traversal, Arrays.toString(times), //$NON-NLS-1$
            ordered[REPEATS / 2]);
    }
}
