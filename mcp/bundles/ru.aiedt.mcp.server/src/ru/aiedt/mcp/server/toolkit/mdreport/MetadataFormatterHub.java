/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.mdreport;

import java.util.Set;
import java.util.function.Function;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/**
 * The way in to the markdown a metadata object is described by.
 * <p>
 * The name is a leftover and says more than it should. There is no registry: nothing registers, nothing
 * is looked up, and there is no second formatter to choose between - every metadata object of every type
 * is written by the same code, because that code reads the model rather than knowing the types. What is
 * left is one method, kept exactly as it is because the tools that answer {@code get_metadata_details}
 * and {@code ai_context} call it by name, and the wider overload beside it that narrows an answer down
 * to the sections a caller asked for.
 * </p>
 * <p>
 * That makes this class the whole of the package's surface. Everything behind it is package private and
 * free to change; this signature is not.
 * </p>
 */
public final class MetadataFormatterHub
{
    private MetadataFormatterHub()
    {
        // utility
    }

    /**
     * Describes a metadata object in markdown.
     *
     * @param object the object; may be <code>null</code>, which is reported rather than thrown
     * @param full <code>true</code> to dump every property the model holds and widen the attribute
     *            tables, <code>false</code> for the name, the synonym and the comment
     * @param language which language to prefer out of a synonym; may be <code>null</code> or unknown, in
     *            which case whichever synonym the object carries is used
     * @return the markdown, never <code>null</code>. It opens at heading level 2: the callers put it under
     *         a heading of their own, so it must not open one
     */
    public static String format(MdObject object, boolean full, String language)
    {
        return MetadataFormatter.format(object, full, language);
    }

    /**
     * Describes part of a metadata object in markdown, or says what its parts are.
     *
     * @param object the object; may be <code>null</code>, which is reported rather than thrown
     * @param full <code>true</code> to dump every property the model holds and widen the attribute
     *            tables, <code>false</code> for the name, the synonym and the comment
     * @param language which language to prefer out of a synonym; may be <code>null</code> or unknown, in
     *            which case whichever synonym the object carries is used
     * @param sections the section headings to keep, matched without regard to case, spaces, hyphens or
     *            underscores; <code>null</code> or empty returns every section
     * @param outline <code>true</code> to answer with the section map alone - each section against the
     *            number of rows it holds - so a caller can pick a part before reading it
     * @return the markdown, never <code>null</code>. It opens at heading level 2: the callers put it under
     *         a heading of their own, so it must not open one
     */
    public static String format(MdObject object, boolean full, String language, Set<String> sections,
        boolean outline)
    {
        return MetadataFormatter.format(object, full, language, sections, outline);
    }

    /**
     * Describes part of a metadata object with the support mode of the object and of each of its
     * forms.
     *
     * @param object the object; may be <code>null</code>
     * @param full <code>true</code> to dump every property the model holds
     * @param language which language to prefer out of a synonym; may be <code>null</code>
     * @param sections the section headings to keep; <code>null</code> or empty returns every section
     * @param outline <code>true</code> to answer with the section map alone
     * @param supportMode the support mode of a metadata object, <code>null</code> for one that has
     *            none; <code>null</code> as a whole when the project is not on support
     * @return the markdown, never <code>null</code>
     */
    public static String format(MdObject object, boolean full, String language, Set<String> sections,
        boolean outline, Function<MdObject, String> supportMode)
    {
        return MetadataFormatter.format(object, full, language, sections, outline, supportMode);
    }

    /**
     * Describes one nested element of a metadata object: the attribute, the tabular section, the
     * form or the standard attribute that an address names under its owner.
     * <p>
     * The owner's description stays what it is. This is the element on its own, under its own
     * address: compact by default, every property with {@code full}, and a tabular section's
     * attributes in both.
     * </p>
     *
     * @param child the element; may be a plain model object, which a standard attribute is
     * @param address the full address, written as the heading
     * @param kind the canonical English kind the address names the element by, for example
     *            {@code Attribute}; may be <code>null</code>
     * @param defaults <code>true</code> for a standard attribute the model does not store, shown
     *            with the platform defaults and marked so
     * @param full <code>true</code> to dump every property the model holds
     * @param language which language to prefer out of a synonym; may be <code>null</code>
     * @param sections the section headings to keep; <code>null</code> or empty returns every section
     * @param outline <code>true</code> to answer with the section map alone
     * @return the markdown, never <code>null</code>. It opens at heading level 2
     */
    public static String formatNested(org.eclipse.emf.ecore.EObject child, String address, String kind,
        boolean defaults, boolean full, String language, Set<String> sections, boolean outline)
    {
        return NestedMetadataFormatter.format(child, address, kind, defaults, full, language, sections,
            outline);
    }
}
