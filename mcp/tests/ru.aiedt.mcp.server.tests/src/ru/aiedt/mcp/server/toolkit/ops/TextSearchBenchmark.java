/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.IMcpTool;

/** Manual only: its name is outside the Tycho **\/*Test.java include. No timing assertions. */
public class TextSearchBenchmark
{
    private static final String QUERY = "MissingSyntheticNeedleForBslSearchPerformanceMeasurements" + "xyz";
    private static final int MODULES = 8192;
    private static final int REPEATS = 5;

    @Test
    public void scanTheSameSyntheticTreeWithEachImplementation() throws Exception
    {
        final String projectName = "AiEdtTextSearchBenchmark";
        Path directory = Files.createTempDirectory("aiedt-search-benchmark");
        var workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(projectName);
        try
        {
            String line = "// Синтетический модуль: AlphaBeta_GammaDelta 1234567890\r\n";
            String body = "\uFEFF" + line.repeat(512);
            for (int group = 0; group < MODULES / 64; group++)
            {
                Path folder = Files.createDirectories(directory.resolve("src/Group" + group));
                for (int i = 0; i < 64; i++)
                {
                    Files.writeString(folder.resolve("Module" + i + ".bsl"), body, StandardCharsets.UTF_8);
                }
            }
            var description = workspace.newProjectDescription(projectName);
            description.setLocation(new org.eclipse.core.runtime.Path(directory.toString()));
            project.create(description, new NullProgressMonitor());
            project.open(new NullProgressMonitor());
            Map<String, String> args = Map.of("projectName", projectName, "query", QUERY,
                "outputMode", "count", "timeoutSeconds", "120");
            List<Scenario> cases = List.of(
                new Scenario("baseline", historical("CodeTextSearcherBaseline"), 1),
                new Scenario("A", historical("CodeTextSearcherLiteralOnly"), 1),
                new Scenario("B/1", historical("CodeTextSearcherOneWorker"), 1),
                new Scenario("B/2", historical("CodeTextSearcherTwoWorkers"), 1),
                new Scenario("B/4", new CodeTextSearcher(), 1),
                new Scenario("B/8", historical("CodeTextSearcherEightWorkers"), 1),
                new Scenario("B/4 x two searches", new CodeTextSearcher(), 2));
            System.out.printf(Locale.ROOT, "BENCH modules=%d bytes=%d queryLength=%d logicalCpus=%d java=%s%n",
                MODULES, (long)MODULES * body.getBytes(StandardCharsets.UTF_8).length, QUERY.length(),
                Runtime.getRuntime().availableProcessors(), Runtime.version());
            for (Scenario scenario : cases)
            {
                scenario.measure(args); // warmup for every scenario; fixture is shared and not rewritten
            }
            double[][] elapsed = new double[cases.size()][REPEATS];
            for (int round = 0; round < REPEATS; round++)
            {
                // Rotate order, so the baseline does not always pay the first-run cost.
                for (int j = 0; j < cases.size(); j++)
                {
                    int index = (round + j) % cases.size();
                    elapsed[index][round] = cases.get(index).measure(args);
                }
            }
            for (int i = 0; i < cases.size(); i++)
            {
                double[] ordered = elapsed[i].clone();
                Arrays.sort(ordered);
                System.out.printf(Locale.ROOT, "BENCH %s ms=%s medianMs=%.1f%n", cases.get(i).name,
                    Arrays.toString(elapsed[i]), ordered[REPEATS / 2]);
            }
        }
        finally
        {
            if (project.exists())
            {
                project.delete(false, true, new NullProgressMonitor());
            }
            try (var tree = Files.walk(directory))
            {
                for (Path path : tree.sorted(Comparator.reverseOrder()).toList())
                {
                    Files.delete(path);
                }
            }
        }
    }

    private static IMcpTool historical(String simpleName) throws Exception
    {
        return (IMcpTool)Class.forName(TextSearchBenchmark.class.getPackageName() + "." + simpleName)
            .getDeclaredConstructor().newInstance();
    }

    private record Scenario(String name, IMcpTool searcher, int concurrentSearches)
    {
        double measure(Map<String, String> args) throws Exception
        {
            if (concurrentSearches == 1)
            {
                long start = System.nanoTime();
                check(searcher.execute(args));
                return (System.nanoTime() - start) / 1e6;
            }
            CountDownLatch start = new CountDownLatch(1);
            List<FutureTask<String>> calls = new ArrayList<>();
            for (int i = 0; i < concurrentSearches; i++)
            {
                FutureTask<String> call = new FutureTask<>(() ->
                {
                    start.await();
                    return searcher.execute(args);
                });
                calls.add(call);
                new Thread(call, "text-search-benchmark-caller").start();
            }
            long before = System.nanoTime();
            start.countDown();
            for (var call : calls)
            {
                check(call.get());
            }
            return (System.nanoTime() - before) / 1e6;
        }

        private static void check(String answer)
        {
            assertTrue(answer, answer.contains("**Total hits:** 0 across **0** modules"));
        }
    }
}
