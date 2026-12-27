/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.HashSet;
import java.util.Map;
import java.util.HashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** Fresh, disposable snapshot of the one supported local Tycho repository layout. */
final class LocalP2Snapshot implements AutoCloseable
{
    private static final long MAX_DESCRIPTOR_BYTES = 16L * 1024L * 1024L;

    private static final String FEATURE = "org.eclipse.update.feature"; //$NON-NLS-1$

    private final Path directory;
    private final String digest;

    private LocalP2Snapshot(Path directory, String digest)
    {
        this.directory = directory;
        this.digest = digest;
    }

    static LocalP2Snapshot create(URI selectedSource) throws Exception
    {
        if (selectedSource == null || !"file".equalsIgnoreCase(selectedSource.getScheme()) //$NON-NLS-1$
            || (selectedSource.getAuthority() != null && !selectedSource.getAuthority().isEmpty()))
        {
            throw new IOException("unsupported local repository address"); //$NON-NLS-1$
        }
        Path requestedSource = Path.of(selectedSource);
        if (Files.isSymbolicLink(requestedSource))
        {
            throw new IOException("local source is a symbolic link"); //$NON-NLS-1$
        }
        Path source = requestedSource.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS))
        {
            throw new IOException("local source is not a plain directory"); //$NON-NLS-1$
        }
        Path target = Files.createTempDirectory("aiedt-local-p2-"); //$NON-NLS-1$
        boolean keep = false;
        try
        {
            requireRegular(source.resolve("p2.index")); //$NON-NLS-1$
            requireRegular(source.resolve("content.jar")); //$NON-NLS-1$
            requireRegular(source.resolve("artifacts.jar")); //$NON-NLS-1$
            validateIndex(Files.readString(source.resolve("p2.index"))); //$NON-NLS-1$
            copyRegular(source, target, Path.of("p2.index")); //$NON-NLS-1$
            copyRegular(source, target, Path.of("content.jar")); //$NON-NLS-1$
            copyRegular(source, target, Path.of("artifacts.jar")); //$NON-NLS-1$

            String content = descriptor(target.resolve("content.jar"), "content.xml"); //$NON-NLS-1$
            String artifacts = descriptor(target.resolve("artifacts.jar"), "artifacts.xml"); //$NON-NLS-1$
            Set<String> metadataArtifacts = validateMetadata(content);
            Set<String> artifactKeys = validateArtifacts(artifacts);
            if (!metadataArtifacts.equals(artifactKeys))
            {
                throw new IOException("metadata and artifact descriptors do not match"); //$NON-NLS-1$
            }
            for (String key : artifactKeys)
            {
                String[] parts = key.split("\\|", -1); //$NON-NLS-1$
                String relative = ("osgi.bundle".equals(parts[0]) ? "plugins/" : "features/") //$NON-NLS-1$ //$NON-NLS-2$
                    + parts[1] + "_" + parts[2] + ".jar"; //$NON-NLS-1$ //$NON-NLS-2$
                Path path = safeRelative(target, relative);
                Path original = safeRelative(source, relative);
                requireRegular(original);
                copyRegular(source, target, target.relativize(path));
            }
            // Deliberately replace factory order in the disposable snapshot. No compressed or
            // composite descriptor is accepted, regardless of what the original p2.index named.
            Files.writeString(target.resolve("p2.index"), //$NON-NLS-1$
                "version=1\nmetadata.repository.factory.order=content.xml,\\!\n" //$NON-NLS-1$
                    + "artifact.repository.factory.order=artifacts.xml,\\!\n"); //$NON-NLS-1$
            Files.writeString(target.resolve("content.xml"), content); //$NON-NLS-1$
            Files.writeString(target.resolve("artifacts.xml"), artifacts); //$NON-NLS-1$
            Files.deleteIfExists(target.resolve("content.jar")); //$NON-NLS-1$
            Files.deleteIfExists(target.resolve("artifacts.jar")); //$NON-NLS-1$
            String digest = digestTree(target);
            keep = true;
            return new LocalP2Snapshot(target, digest);
        }
        finally
        {
            if (!keep)
            {
                deleteTree(target);
            }
        }
    }

    URI uri()
    {
        return directory.toUri();
    }

    String digest()
    {
        return digest;
    }

    boolean stillMatches(String expected)
    {
        try
        {
            return expected != null && expected.equals(digestTree(directory));
        }
        catch (IOException e)
        {
            return false;
        }
    }

    @Override
    public void close()
    {
        deleteTree(directory);
    }

    private static String descriptor(Path jar, String expectedName) throws IOException
    {
        try (ZipFile zip = new ZipFile(jar.toFile()))
        {
            if (zip.size() != 1)
            {
                throw new IOException("p2 descriptor archive must contain exactly one entry"); //$NON-NLS-1$
            }
            ZipEntry entry = zip.getEntry(expectedName);
            if (entry == null || entry.isDirectory() || entry.getSize() < 0L
                || entry.getSize() > MAX_DESCRIPTOR_BYTES)
            {
                throw new IOException("missing or oversized " + expectedName); //$NON-NLS-1$
            }
            try (InputStream input = zip.getInputStream(entry))
            {
                byte[] bytes = input.readNBytes((int)MAX_DESCRIPTOR_BYTES + 1);
                if (bytes.length > MAX_DESCRIPTOR_BYTES)
                {
                    throw new IOException("oversized " + expectedName); //$NON-NLS-1$
                }
                return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            }
        }
    }

    private static Set<String> validateMetadata(String xml) throws Exception
    {
        Document doc = parse(xml);
        Set<String> metadataArtifactKeys = new HashSet<>();
        Element root = doc.getDocumentElement();
        if (!"repository".equals(root.getTagName()) //$NON-NLS-1$
            || !"org.eclipse.equinox.internal.p2.metadata.repository.LocalMetadataRepository" //$NON-NLS-1$
                .equals(root.getAttribute("type"))) //$NON-NLS-1$
        {
            throw new IOException("unsupported metadata repository type"); //$NON-NLS-1$
        }
        String metadataVersion = processingInstructionVersion(doc, "metadataRepository"); //$NON-NLS-1$
        if (!("1.2.0".equals(metadataVersion) || "1.1.0".equals(metadataVersion))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw new IOException("unsupported metadata descriptor version"); //$NON-NLS-1$
        }
        if (!"1".equals(root.getAttribute("version"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw new IOException("unsupported metadata repository version"); //$NON-NLS-1$
        }
        requireOnlyDirect(root, Set.of("properties", "units")); //$NON-NLS-1$
        requireProperties(root, Set.of("p2.timestamp", "p2.compressed")); //$NON-NLS-1$
        requireContainerSizes(root, Map.of("units", doc.getElementsByTagName("unit").getLength())); //$NON-NLS-1$
        rejectReferences(doc);
        NodeList artifactReferences = doc.getElementsByTagName("artifact"); //$NON-NLS-1$
        for (int i = 0; i < artifactReferences.getLength(); i++)
        {
            Element artifact = (Element)artifactReferences.item(i);
            String classifier = artifact.getAttribute("classifier"); //$NON-NLS-1$
            if (!"osgi.bundle".equals(classifier) && !FEATURE.equals(classifier)) //$NON-NLS-1$
            {
                throw new IOException("unsupported metadata artifact classifier"); //$NON-NLS-1$
            }
            if (!artifact.getAttribute("id").matches("[A-Za-z0-9_.-]+") //$NON-NLS-1$
                || !artifact.getAttribute("version").matches("[A-Za-z0-9_.-]+")) //$NON-NLS-1$
            {
                throw new IOException("unsafe metadata artifact identity"); //$NON-NLS-1$
            }
            String id = artifact.getAttribute("id"); //$NON-NLS-1$
            String version = artifact.getAttribute("version"); //$NON-NLS-1$
            if (!metadataArtifactKeys.add(classifier + "|" + id + "|" + version)) //$NON-NLS-1$
            {
                throw new IOException("duplicate metadata artifact reference"); //$NON-NLS-1$
            }
        }
        int featureGroupUnits = 0;
        int featureJarUnits = 0;
        int categoryUnits = 0;
        NodeList units = doc.getElementsByTagName("unit"); //$NON-NLS-1$
        for (int i = 0; i < units.getLength(); i++)
        {
            Element unit = (Element)units.item(i);
            if (unit.hasAttribute("singleton")) //$NON-NLS-1$
            {
                if (!"false".equals(unit.getAttribute("singleton"))) //$NON-NLS-1$
                {
                    throw new IOException("unsupported installable unit shape"); //$NON-NLS-1$
                }
            }
            else if (!hasSupportedArtifact(unit, metadataArtifactKeys) && !hasCategoryMarker(unit))
            {
                throw new IOException("unsupported unit without singleton declaration"); //$NON-NLS-1$
            }
            if ("ru.aiedt.mcp.server.feature.feature.group".equals(unit.getAttribute("id"))) //$NON-NLS-1$ //$NON-NLS-2$
            {
                featureGroupUnits++;
            }
            if ("ru.aiedt.mcp.server.feature.feature.jar".equals(unit.getAttribute("id"))) //$NON-NLS-1$ //$NON-NLS-2$
            {
                featureJarUnits++;
            }
            if (hasCategoryMarker(unit))
            {
                categoryUnits++;
            }
            requireOnlyDirect(unit, Set.of("update", "properties", "provides", "requires", //$NON-NLS-1$ //$NON-NLS-2$
                "artifacts", "touchpoint", "touchpointData", "licenses", "copyright", "filter", //$NON-NLS-1$ //$NON-NLS-2$
                "instructions", "translation", "metaRequirements")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (featureGroupUnits != 1 || featureJarUnits != 1 || categoryUnits != 1)
        {
            throw new IOException("expected one feature group, feature jar and category unit"); //$NON-NLS-1$
        }
        return metadataArtifactKeys;
    }

    private static boolean hasSupportedArtifact(Element unit, Set<String> metadataArtifactKeys)
    {
        NodeList artifacts = unit.getElementsByTagName("artifact"); //$NON-NLS-1$
        if (artifacts.getLength() != 1)
        {
            return false;
        }
        Element artifact = (Element)artifacts.item(0);
        return metadataArtifactKeys.contains(artifact.getAttribute("classifier") + "|" //$NON-NLS-1$
            + artifact.getAttribute("id") + "|" + artifact.getAttribute("version")); //$NON-NLS-1$
    }

    private static boolean hasCategoryMarker(Element unit)
    {
        NodeList properties = unit.getElementsByTagName("property"); //$NON-NLS-1$
        for (int i = 0; i < properties.getLength(); i++)
        {
            Element property = (Element)properties.item(i);
            if ("org.eclipse.equinox.p2.type.category".equals(property.getAttribute("name")) //$NON-NLS-1$
                && "true".equalsIgnoreCase(property.getAttribute("value"))) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    private static void validateIndex(String text) throws IOException
    {
        Set<String> entries = new HashSet<>();
        Map<String, String> values = new HashMap<>();
        for (String line : text.split("\\R")) //$NON-NLS-1$
        {
            String value = line.trim();
            if (value.isEmpty() || value.startsWith("#")) //$NON-NLS-1$
            {
                continue;
            }
            int equals = value.indexOf('=');
            if (equals <= 0)
            {
                throw new IOException("invalid p2.index"); //$NON-NLS-1$
            }
            String key = value.substring(0, equals);
            String setting = value.substring(equals + 1);
            if (values.put(key, setting) != null)
            {
                throw new IOException("duplicate p2.index key"); //$NON-NLS-1$
            }
            if ("version".equals(key) && "1".equals(setting)) //$NON-NLS-1$
            {
                entries.add(key);
            }
            else if ("metadata.repository.factory.order".equals(key) //$NON-NLS-1$
                && "content.xml.xz,content.xml,\\!".equals(setting)) //$NON-NLS-1$
            {
                entries.add(key);
            }
            else if ("artifact.repository.factory.order".equals(key) //$NON-NLS-1$
                && "artifacts.xml.xz,artifacts.xml,\\!".equals(setting)) //$NON-NLS-1$
            {
                entries.add(key);
            }
            else
            {
                throw new IOException("unsupported p2.index entry"); //$NON-NLS-1$
            }
        }
        if (!entries.equals(Set.of("version", "metadata.repository.factory.order", //$NON-NLS-1$ //$NON-NLS-2$
            "artifact.repository.factory.order"))) //$NON-NLS-1$
        {
            throw new IOException("incomplete p2.index"); //$NON-NLS-1$
        }
    }

    private static Set<String> validateArtifacts(String xml) throws Exception
    {
        Document doc = parse(xml);
        Element root = doc.getDocumentElement();
        if (!"repository".equals(root.getTagName()) //$NON-NLS-1$
            || !"org.eclipse.equinox.p2.artifact.repository.simpleRepository" //$NON-NLS-1$
                .equals(root.getAttribute("type"))) //$NON-NLS-1$
        {
            throw new IOException("unsupported artifact repository type"); //$NON-NLS-1$
        }
        if (!"1.1.0".equals(processingInstructionVersion(doc, "artifactRepository"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw new IOException("unsupported artifact descriptor version"); //$NON-NLS-1$
        }
        if (!"1".equals(root.getAttribute("version"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw new IOException("unsupported artifact repository version"); //$NON-NLS-1$
        }
        requireOnlyDirect(root, Set.of("properties", "mappings", "artifacts")); //$NON-NLS-1$
        requireProperties(root, Set.of("p2.timestamp", "p2.compressed")); //$NON-NLS-1$
        requireContainerSizes(root, Map.of("mappings", doc.getElementsByTagName("rule").getLength(), //$NON-NLS-1$
            "artifacts", doc.getElementsByTagName("artifact").getLength())); //$NON-NLS-1$
        rejectReferences(doc);
        Set<String> result = new HashSet<>();
        Map<String, String> mappings = new HashMap<>();
        Set<String> descriptorArtifactKeys = new HashSet<>();
        NodeList mappingNodes = doc.getElementsByTagName("rule"); //$NON-NLS-1$
        for (int i = 0; i < mappingNodes.getLength(); i++)
        {
            Element rule = (Element)mappingNodes.item(i);
            String filter = rule.getAttribute("filter").replace(" ", ""); //$NON-NLS-1$ //$NON-NLS-2$
            String output = rule.getAttribute("output"); //$NON-NLS-1$
            if ("(&(classifier=osgi.bundle))".equals(filter) //$NON-NLS-1$
                && "${repoUrl}/plugins/${id}_${version}.jar".equals(output)) //$NON-NLS-1$
            {
                if (mappings.putIfAbsent("osgi.bundle", output) != null) //$NON-NLS-1$
                {
                    throw new IOException("duplicate bundle artifact mapping"); //$NON-NLS-1$
                }
            }
            else if ("(&(classifier=org.eclipse.update.feature))".equals(filter) //$NON-NLS-1$
                && "${repoUrl}/features/${id}_${version}.jar".equals(output)) //$NON-NLS-1$
            {
                if (mappings.putIfAbsent(FEATURE, output) != null)
                {
                    throw new IOException("duplicate feature artifact mapping"); //$NON-NLS-1$
                }
            }
            else if ("(&(classifier=binary))".equals(filter) //$NON-NLS-1$
                && "${repoUrl}/binary/${id}_${version}".equals(output)) //$NON-NLS-1$
            {
                if (mappings.putIfAbsent("binary", output) != null) //$NON-NLS-1$
                {
                    throw new IOException("duplicate binary artifact mapping"); //$NON-NLS-1$
                }
            }
            else
            {
                throw new IOException("unsupported artifact mapping"); //$NON-NLS-1$
            }
        }
        if (!mappings.keySet().equals(Set.of("osgi.bundle", FEATURE, "binary"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw new IOException("missing required local artifact mappings"); //$NON-NLS-1$
        }
        NodeList entries = doc.getElementsByTagName("artifact"); //$NON-NLS-1$
        for (int i = 0; i < entries.getLength(); i++)
        {
            Element artifact = (Element)entries.item(i);
            String classifier = artifact.getAttribute("classifier"); //$NON-NLS-1$
            String id = artifact.getAttribute("id"); //$NON-NLS-1$
            String version = artifact.getAttribute("version"); //$NON-NLS-1$
            if (!descriptorArtifactKeys.add(classifier + "|" + id + "|" + version)) //$NON-NLS-1$
            {
                throw new IOException("duplicate artifact descriptor entry"); //$NON-NLS-1$
            }
            if (id.isBlank() || version.isBlank() || !id.matches("[A-Za-z0-9_.-]+") //$NON-NLS-1$
                || !version.matches("[A-Za-z0-9_.-]+")) //$NON-NLS-1$
            {
                throw new IOException("unsafe artifact identity"); //$NON-NLS-1$
            }
            requireOnlyDirect(artifact, Set.of("properties")); //$NON-NLS-1$
            if ("osgi.bundle".equals(classifier)) //$NON-NLS-1$
            {
                if (artifact.hasAttribute("format") //$NON-NLS-1$
                    && !"jar".equals(artifact.getAttribute("format"))) //$NON-NLS-1$
                {
                    throw new IOException("unsupported bundle artifact format"); //$NON-NLS-1$
                }
                result.add(classifier + "|" + id + "|" + version); //$NON-NLS-1$
            }
            else if (FEATURE.equals(classifier))
            {
                if (artifact.hasAttribute("format") //$NON-NLS-1$
                    && !"jar".equals(artifact.getAttribute("format"))) //$NON-NLS-1$
                {
                    throw new IOException("unsupported feature artifact format"); //$NON-NLS-1$
                }
                result.add(classifier + "|" + id + "|" + version); //$NON-NLS-1$
            }
            else if ("binary".equals(classifier)) //$NON-NLS-1$
            {
                throw new IOException("binary artifacts are outside the supported Tycho layout"); //$NON-NLS-1$
            }
            else
            {
                throw new IOException("unsupported artifact classifier"); //$NON-NLS-1$
            }
        }
        NodeList repositoryUrls = doc.getElementsByTagName("property"); //$NON-NLS-1$
        for (int i = 0; i < repositoryUrls.getLength(); i++)
        {
            Element property = (Element)repositoryUrls.item(i);
            if ("p2.compressed".equals(property.getAttribute("name")) //$NON-NLS-1$
                && !"true".equalsIgnoreCase(property.getAttribute("value"))) //$NON-NLS-1$
            {
                throw new IOException("unsupported artifact repository compression mode"); //$NON-NLS-1$
            }
        }
        if (result.isEmpty())
        {
            throw new IOException("artifact repository is empty"); //$NON-NLS-1$
        }
        return result;
    }

    private static void rejectReferences(Document doc) throws IOException
    {
        NodeList all = doc.getElementsByTagName("*"); //$NON-NLS-1$
        for (int i = 0; i < all.getLength(); i++)
        {
            Node node = all.item(i);
            String name = node.getNodeName().toLowerCase(Locale.ROOT);
            if ("child".equals(name) || "repositoryreference".equals(name) //$NON-NLS-1$ //$NON-NLS-2$
                || "repositoryreferences".equals(name) || "compositerepository".equals(name)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                throw new IOException("composite or referenced p2 repository is unsupported"); //$NON-NLS-1$
            }
            if (node instanceof Element)
            {
                Element element = (Element)node;
                for (String attribute : new String[] {"href", "location", "url", "uri"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                {
                    if (element.hasAttribute(attribute))
                    {
                        String value = element.getAttribute(attribute);
                        if (!(("uri".equals(attribute) || "url".equals(attribute)) //$NON-NLS-1$ //$NON-NLS-2$
                            && value.equals("%25licenseURL")) //$NON-NLS-1$
                            || value.contains("://") || value.contains("..")) //$NON-NLS-1$ //$NON-NLS-2$
                        {
                            throw new IOException("external or relative p2 reference is unsupported"); //$NON-NLS-1$
                        }
                    }
                }
            }
        }
    }

    private static void requireOnlyDirect(Element parent, Set<String> allowed) throws IOException
    {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++)
        {
            Node child = children.item(i);
            if (child instanceof Element && !allowed.contains(child.getNodeName()))
            {
                throw new IOException("unsupported p2 descriptor element: " + child.getNodeName()); //$NON-NLS-1$
            }
        }
    }

    private static void requireProperties(Element root, Set<String> allowed) throws IOException
    {
        Element properties = null;
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++)
        {
            Node child = children.item(i);
            if (child instanceof Element && "properties".equals(child.getNodeName())) //$NON-NLS-1$
            {
                if (properties != null)
                {
                    throw new IOException("duplicate root properties container"); //$NON-NLS-1$
                }
                properties = (Element)child;
            }
        }
        if (properties == null)
        {
            throw new IOException("missing root properties container"); //$NON-NLS-1$
        }
        Set<String> found = new HashSet<>();
        NodeList entries = properties.getChildNodes();
        for (int i = 0; i < entries.getLength(); i++)
        {
            Node child = entries.item(i);
            if (!(child instanceof Element))
            {
                continue;
            }
            if (!"property".equals(child.getNodeName())) //$NON-NLS-1$
            {
                throw new IOException("unsupported repository property element"); //$NON-NLS-1$
            }
            Element entry = (Element)child;
            String name = entry.getAttribute("name"); //$NON-NLS-1$
            if (!allowed.contains(name) || !found.add(name))
            {
                throw new IOException("unsupported repository property"); //$NON-NLS-1$
            }
        }
        if (!found.equals(allowed))
        {
            throw new IOException("missing repository property"); //$NON-NLS-1$
        }
    }

    private static void requireContainerSizes(Element root, Map<String, Integer> expected)
        throws IOException
    {
        for (Map.Entry<String, Integer> entry : expected.entrySet())
        {
            Element container = null;
            NodeList children = root.getChildNodes();
            for (int i = 0; i < children.getLength(); i++)
            {
                Node child = children.item(i);
                if (child instanceof Element && entry.getKey().equals(child.getNodeName()))
                {
                    if (container != null)
                    {
                        throw new IOException("duplicate repository container"); //$NON-NLS-1$
                    }
                    container = (Element)child;
                }
            }
            if (container == null)
            {
                throw new IOException("missing repository container"); //$NON-NLS-1$
            }
            String size = container.getAttribute("size"); //$NON-NLS-1$
            try
            {
                if (Integer.parseInt(size) != entry.getValue().intValue())
                {
                    throw new IOException("repository descriptor size mismatch"); //$NON-NLS-1$
                }
            }
            catch (NumberFormatException e)
            {
                throw new IOException("invalid repository descriptor size"); //$NON-NLS-1$
            }
        }
    }

    private static Document parse(String xml) throws Exception
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); //$NON-NLS-1$
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false); //$NON-NLS-1$
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false); //$NON-NLS-1$
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); //$NON-NLS-1$
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, ""); //$NON-NLS-1$
        return factory.newDocumentBuilder().parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
    }

    private static String processingInstructionVersion(Document document, String target)
    {
        NodeList nodes = document.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++)
        {
            Node node = nodes.item(i);
            if (node.getNodeType() == Node.PROCESSING_INSTRUCTION_NODE
                && target.equals(node.getNodeName()))
            {
                java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("(?:^|\\s)version=['\"]([^'\"]+)['\"]") //$NON-NLS-1$
                    .matcher(node.getNodeValue());
                return matcher.find() ? matcher.group(1) : null;
            }
        }
        return null;
    }

    private static Path safeRelative(Path root, String relative) throws IOException
    {
        Path value = Path.of(relative);
        if (value.isAbsolute() || relative.contains("..") || relative.contains(":") //$NON-NLS-1$ //$NON-NLS-2$
            || relative.contains("\\")) //$NON-NLS-1$
        {
            throw new IOException("artifact path escapes local repository"); //$NON-NLS-1$
        }
        Path resolved = root.resolve(value).normalize();
        if (!resolved.startsWith(root.normalize()))
        {
            throw new IOException("artifact path escapes local repository"); //$NON-NLS-1$
        }
        return resolved;
    }

    private static void requireRegular(Path path) throws IOException
    {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
        {
            throw new IOException("repository contains a missing or linked file: " + path.getFileName()); //$NON-NLS-1$
        }
        Path parent = path.getParent();
        while (parent != null)
        {
            if (Files.isSymbolicLink(parent))
            {
                throw new IOException("repository path traverses a symbolic link"); //$NON-NLS-1$
            }
            parent = parent.getParent();
        }
    }

    private static void copyRegular(Path root, Path target, Path relative) throws IOException
    {
        Path source = safeRelative(root, relative.toString().replace('\\', '/'));
        requireRegular(source);
        Path destination = safeRelative(target, relative.toString().replace('\\', '/'));
        Files.createDirectories(destination.getParent());
        Files.copy(source, destination, StandardCopyOption.COPY_ATTRIBUTES);
        requireRegular(destination);
        Path realRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path realSource = source.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!realSource.startsWith(realRoot))
        {
            Files.deleteIfExists(destination);
            throw new IOException("repository file escaped its root"); //$NON-NLS-1$
        }
    }

    private static String digestTree(Path root) throws IOException
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256"); //$NON-NLS-1$
            List<Path> files = new ArrayList<>();
            try (java.util.stream.Stream<Path> stream = Files.walk(root))
            {
                stream.forEach(files::add);
            }
            files.sort(Comparator.comparing(path -> root.relativize(path).toString()));
            for (Path file : files)
            {
                if (Files.isSymbolicLink(file))
                {
                    throw new IOException("snapshot contains a link"); //$NON-NLS-1$
                }
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                {
                    digest.update(root.relativize(file).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    try (InputStream input = Files.newInputStream(file))
                    {
                        byte[] buffer = new byte[8192];
                        int count;
                        while ((count = input.read(buffer)) >= 0)
                        {
                            digest.update(buffer, 0, count);
                        }
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteTree(Path path)
    {
        if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS))
        {
            return;
        }
        try (java.util.stream.Stream<Path> stream = Files.walk(path))
        {
            stream.sorted(Comparator.reverseOrder()).forEach(entry -> {
                try
                {
                    Files.deleteIfExists(entry);
                }
                catch (IOException ignored)
                {
                    // Best effort cleanup; the caller reports operation failure independently.
                }
            });
        }
        catch (IOException ignored)
        {
            // Best effort cleanup.
        }
    }
}
