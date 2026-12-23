/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeNoException;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class OrdinaryFormLocatorTest
{
    private Path root;

    @Before
    public void createFixtureDirectory() throws IOException
    {
        root = Files.createTempDirectory("aiedt-locator-test"); //$NON-NLS-1$
    }

    @After
    public void removeFixtureDirectory() throws IOException
    {
        if (root != null)
        {
            deleteTree(root);
        }
    }

    static void deleteTree(Path root) throws IOException
    {
        List<Path> paths;
        try (var tree = Files.walk(root))
        {
            paths = tree.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : paths)
        {
            Files.delete(path);
        }
    }

    @Test
    public void findsTheSamePathsAndFqnsInTheSameOrderAsTheFullWalk() throws IOException
    {
        Path src = Files.createDirectory(root.resolve("src")); //$NON-NLS-1$
        put(src, "Documents/Orders/Forms/Picker/Form.oform"); //$NON-NLS-1$
        put(src, "CommonForms/Selection/Form.oform"); //$NON-NLS-1$
        put(src, "CommonForms/Selection/Forms/Nested/Form.oform"); //$NON-NLS-1$
        put(src, "Catalogs/Products/Forms/Zeta/Form.oform"); //$NON-NLS-1$
        put(src, "Catalogs/Products/Forms/Alpha/Form.oform"); //$NON-NLS-1$
        put(src, "Catalogs/Products/Forms/Managed/Form.form"); //$NON-NLS-1$
        put(src, "UnknownType/NotAnObject/Forms/Picker/Form.oform"); //$NON-NLS-1$
        put(src, "Catalogs/Products/Forms/Extra/Depth/Form.oform"); //$NON-NLS-1$
        put(src, "Catalogs/Products/Templates/Picker/Form.oform"); //$NON-NLS-1$
        put(src, "Catalogs/NoForms/Forms"); //$NON-NLS-1$
        put(src, "Catalogs/Products/Forms/NotADirectory"); //$NON-NLS-1$
        put(src, "Catalogs/NotAnObjectDirectory"); //$NON-NLS-1$
        put(src, "AccumulationRegisters"); //$NON-NLS-1$
        put(src, "CommonForms/NotAFormDirectory"); //$NON-NLS-1$
        put(src, "Documents/WrongCase/forms/Picker/Form.oform"); //$NON-NLS-1$
        put(src, "CommonForms/WrongCase/form.oform"); //$NON-NLS-1$
        // The old walk matched entries by name, not by whether the container is a regular file.
        Files.createDirectories(src.resolve("CommonForms/ContainerDirectory/Form.oform")); //$NON-NLS-1$

        List<Form> actual = located(src);
        assertEquals(legacy(src), actual);
        assertEquals(List.of("Catalog.Products.Form.Alpha", "Catalog.Products.Form.Zeta", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonForm.ContainerDirectory", "CommonForm.Selection", "CommonForm.Selection.Form.Nested", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Document.Orders.Form.Picker"), //$NON-NLS-1$
            actual.stream().map(Form::fqn).toList());
    }

    @Test
    public void doesNotMatchTheWrongCaseOfCommonFormsEvenOnWindows() throws IOException
    {
        Path src = Files.createDirectory(root.resolve("src")); //$NON-NLS-1$
        put(src, "commonforms/Picker/Form.oform"); //$NON-NLS-1$
        assertEquals(List.of(), legacy(src));
        assertEquals(List.of(), located(src));
    }

    @Test
    public void followsAWindowsJunctionOnAFormPathLikeTheFullWalk() throws Exception
    {
        Path src = Files.createDirectory(root.resolve("src")); //$NON-NLS-1$
        Path target = Files.createDirectory(root.resolve("target")); //$NON-NLS-1$
        put(target, "Selection/Form.oform"); //$NON-NLS-1$
        Path junction = src.resolve("CommonForms"); //$NON-NLS-1$
        try
        {
            createWindowsJunction(src, "CommonForms", "..\\target"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(List.of(new Form("CommonForm.Selection", junction.resolve("Selection/Form.oform"))), //$NON-NLS-1$ //$NON-NLS-2$
                legacy(src));
            assertEquals(legacy(src), located(src));
        }
        finally
        {
            Files.deleteIfExists(junction);
        }
    }

    @Test(timeout = 10000)
    public void aJunctionToAnAncestorDoesNotMakeTheScanUnbounded() throws Exception
    {
        Path src = Files.createDirectory(root.resolve("src")); //$NON-NLS-1$
        put(src, "Selection/Form.oform"); //$NON-NLS-1$
        Path junction = src.resolve("CommonForms"); //$NON-NLS-1$
        try
        {
            createWindowsJunction(src, "CommonForms", "."); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(List.of(new Form("CommonForm.Selection", junction.resolve("Selection/Form.oform"))), //$NON-NLS-1$ //$NON-NLS-2$
                located(src));
        }
        finally
        {
            Files.deleteIfExists(junction);
        }
    }

    static List<Form> located(Path src) throws IOException
    {
        return OrdinaryFormLocator.locate(projectAt(src.getParent())).stream()
            .map(form -> new Form(form.fqn(), form.file())).toList();
    }

    static List<Form> legacy(Path src) throws IOException
    {
        try (var walk = Files.walk(src))
        {
            return walk.filter(path -> OrdinaryFormLocator.FILE_NAME.equals(path.getFileName().toString())).sorted()
                .map(path -> new Form(OrdinaryFormLocator.fqnOf(src, path), path))
                .filter(form -> form.fqn() != null).toList();
        }
    }

    private static IProject projectAt(Path directory)
    {
        var location = new org.eclipse.core.runtime.Path(directory.toString());
        return (IProject)Proxy.newProxyInstance(IProject.class.getClassLoader(), new Class<?>[] { IProject.class },
            (proxy, method, args) -> {
                if (method.getName().equals("getLocation")) //$NON-NLS-1$
                {
                    return location;
                }
                throw new UnsupportedOperationException(method.getName());
            });
    }

    static void put(Path root, String relative) throws IOException
    {
        Path path = root.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.createFile(path);
    }

    private static void createWindowsJunction(Path directory, String name, String target) throws InterruptedException
    {
        assumeTrue("Junctions are a Windows filesystem feature", java.io.File.separatorChar == '\\'); //$NON-NLS-1$
        try
        {
            // Fixed relative fixture names avoid quoting paths from the environment in cmd.exe.
            Process process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", name, target) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                .directory(directory.toFile()).redirectErrorStream(true).start();
            String result = new String(process.getInputStream().readAllBytes(), java.nio.charset.Charset.defaultCharset());
            assumeTrue("Could not create a junction: " + result, process.waitFor() == 0); //$NON-NLS-1$
        }
        catch (IOException e)
        {
            assumeNoException("Could not create a Windows junction", e); //$NON-NLS-1$
        }
    }

    record Form(String fqn, Path path) { }
}
