/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.mdreport;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.BasicCommand;
import com._1c.g5.v8.dt.metadata.mdclass.BasicFeature;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;

/**
 * The card of one nested element: the attribute, the tabular section, the form or the standard
 * attribute that an address names under its owner.
 * <p>
 * The owner's description is a different document with a different job - sections of tables, one
 * row per child. Here one child is the whole subject, so the card is built the other way round:
 * the child's own properties as rows, and its children - a tabular section's attributes - as the
 * one table under them. The rows are not a second idea of what matters about an attribute: they
 * are the very rows and columns the owner's tables are made of, read through the same code, so a
 * property reads the same in both places or the difference is a defect of one of them.
 * </p>
 * <p>
 * The heading is the address. An element is told apart from its owner by its address alone, and
 * an agent that reached the card through a search hit needs the address it can hand back.
 * </p>
 * <p>
 * Stateless and static, like the formatter it borrows from.
 * </p>
 */
final class NestedMetadataFormatter
{
    private static final String PROPERTIES = "Properties"; //$NON-NLS-1$

    private static final String ALL_PROPERTIES = "All Properties"; //$NON-NLS-1$

    private static final String ATTRIBUTES = "Attributes"; //$NON-NLS-1$

    private static final String PROPERTY_TABLE_HEADER = "Property"; //$NON-NLS-1$

    private static final String VALUE_TABLE_HEADER = "Value"; //$NON-NLS-1$

    private static final String NAME = "Name"; //$NON-NLS-1$

    private static final String SYNONYM = "Synonym"; //$NON-NLS-1$

    private static final String COMMENT = "Comment"; //$NON-NLS-1$

    private static final String TOOL_TIP = "Tool Tip"; //$NON-NLS-1$

    private static final String KIND = "Kind"; //$NON-NLS-1$

    private static final String STORAGE = "Storage"; //$NON-NLS-1$

    private static final String TYPE = "Type"; //$NON-NLS-1$

    private static final String GROUP = "Group"; //$NON-NLS-1$

    private static final String FORM_TYPE = "Form Type"; //$NON-NLS-1$

    /** What the storage row says of a standard attribute the model does not keep. */
    static final String DEFAULTS_NOT_SAVED =
        "Standard attribute with default properties, not saved in the model"; //$NON-NLS-1$

    /**
     * The model feature behind each property title that only some kinds of child carry. A title
     * whose feature a kind lacks is left out of its card rather than shown as a dash or a No:
     * a register dimension has no password mode, and saying "Password Mode: No" would be a fact
     * about nothing.
     */
    private static final Map<String, String> PROPERTY_FEATURES = new HashMap<>();

    static
    {
        PROPERTY_FEATURES.put(TYPE, "type"); //$NON-NLS-1$
        PROPERTY_FEATURES.put("Indexing", "indexing"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Fill Checking", "fillChecking"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Full Text Search", "fullTextSearch"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Password Mode", "passwordMode"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Multi Line", "multiLine"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Quick Choice", "quickChoice"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Create On Input", "createOnInput"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Fill Value", "fillValue"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Data History", "dataHistory"); //$NON-NLS-1$ //$NON-NLS-2$
        // A tabular section's own rows, as its owner's table writes them. The kinds that lack the
        // property lack the feature too, so the generator never produces the row and this agrees.
        PROPERTY_FEATURES.put("Use", "use"); //$NON-NLS-1$ //$NON-NLS-2$
        PROPERTY_FEATURES.put("Line Number Length", "lineNumberLength"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private NestedMetadataFormatter()
    {
        // utility
    }

    /**
     * Writes the card of a nested element.
     * <p>
     * Compact: the kind, the name, the synonym, the comment, the tooltip, and the properties the
     * element's own table shows for it - the wide attribute columns for an attribute, the tabular
     * section's own rows for a tabular section, the group for a command, the form type for a form.
     * Full: every property the model stores on top of that. A tabular section lists its attributes
     * in both. {@code outline} answers the section map alone and {@code sections} keeps the named
     * sections, exactly as for a top-level object.
     * </p>
     *
     * @param child the element, not <code>null</code>
     * @param address the full address, as the heading
     * @param kind the canonical English kind the address names it by, for example {@code Attribute}
     * @param defaults <code>true</code> for a standard attribute the model does not store, shown
     *            with the platform defaults
     * @param full whether to dump every property the model holds
     * @param language which language to prefer out of a synonym; may be <code>null</code>
     * @param sections the section headings to keep; <code>null</code> or empty writes every section
     * @param outline <code>true</code> to answer with the section map alone
     * @return the markdown, never <code>null</code>. It opens at heading level 2
     */
    static String format(EObject child, String address, String kind, boolean defaults, boolean full,
        String language, Set<String> sections, boolean outline)
    {
        MarkdownWriter out = new MarkdownWriter();
        out.selectSections(sections, outline);
        out.addressHeader(address);

        Set<String> written = new HashSet<>();
        out.sectionHeader(full ? ALL_PROPERTIES : PROPERTIES);
        out.tableHeader(PROPERTY_TABLE_HEADER, VALUE_TABLE_HEADER);
        out.row(KIND, kindOf(kind, child));
        written.add(KIND);
        if (defaults)
        {
            out.row(STORAGE, DEFAULTS_NOT_SAVED);
            written.add(STORAGE);
        }
        identityRows(out, child, language, written);
        // The same rows in both views - the element's own table cells, read the way its owner's
        // table reads them - so a property never reads differently in the two. The full view adds
        // every other stored property under them.
        typeRow(out, child, written);
        notableRows(out, child, language, written);
        if (full)
        {
            for (String[] row : MetadataFormatter.allPropertyRows(child, language))
            {
                if (written.add(row[0]))
                {
                    out.row(row);
                }
            }
        }

        if (child instanceof BasicTabularSection)
        {
            List<String[]> rows =
                MetadataFormatter.tabularSectionAttributeRows((BasicTabularSection)child, full, language);
            if (!rows.isEmpty())
            {
                out.sectionHeader(ATTRIBUTES);
                out.tableHeader(MetadataFormatter.attributeColumns(full));
                for (String[] row : rows)
                {
                    out.row(row);
                }
            }
        }
        return out.toString() + MetadataFormatter.unknownSectionNote(out);
    }

    /**
     * The rows every element has: its name, its synonym, its comment and its tooltip.
     *
     * @param out where to write
     * @param child the element, not <code>null</code>
     * @param language the preferred language
     * @param written the titles written so far, which this adds to
     */
    private static void identityRows(MarkdownWriter out, EObject child, String language,
        Set<String> written)
    {
        out.row(NAME, text(child, "name")); //$NON-NLS-1$
        written.add(NAME);
        // Always, even when there is none: an empty cell says the synonym is missing, which is
        // worth saying - the same rule as the basic properties of a top-level object.
        out.row(SYNONYM, MetadataFormatter.localizedText(child, "synonym", language)); //$NON-NLS-1$
        written.add(SYNONYM);
        String comment = text(child, "comment"); //$NON-NLS-1$
        if (comment != null && !comment.isEmpty())
        {
            out.row(COMMENT, comment);
            written.add(COMMENT);
        }
        String toolTip = MetadataFormatter.localizedText(child, "toolTip", language); //$NON-NLS-1$
        if (!toolTip.isEmpty())
        {
            out.row(TOOL_TIP, toolTip);
            written.add(TOOL_TIP);
        }
    }

    /**
     * The rows a kind of element is worth knowing for, beyond its identity: the same cells its
     * owner's table shows for it, turned on their side.
     *
     * @param out where to write
     * @param child the element, not <code>null</code>
     * @param language the preferred language
     * @param written the titles written so far, which this adds to
     */
    private static void notableRows(MarkdownWriter out, EObject child, String language,
        Set<String> written)
    {
        List<String[]> properties = null;
        if (child instanceof BasicFeature)
        {
            properties = MetadataFormatter.attributeProperties((BasicFeature)child, true, language);
        }
        else if (child instanceof StandardAttribute)
        {
            properties = MetadataFormatter.standardAttributeProperties((StandardAttribute)child, language);
        }
        else if (child instanceof BasicTabularSection)
        {
            properties = MetadataFormatter.tabularSectionProperties((BasicTabularSection)child, language);
        }
        if (properties != null)
        {
            for (String[] property : properties)
            {
                if (carries(child, property[0]) && written.add(property[0]))
                {
                    out.row(property);
                }
            }
        }
        if (child instanceof BasicCommand)
        {
            out.row(GROUP, MetadataFormatter.formatCommandGroup(((BasicCommand)child).getGroup()));
            written.add(GROUP);
        }
        if (child instanceof BasicForm)
        {
            out.row(FORM_TYPE, MetadataFormatter.formatEnum(((BasicForm)child).getFormType()));
            written.add(FORM_TYPE);
        }
    }

    /**
     * The type row of an attribute.
     * <p>
     * A type is a containment reference, so the full property dump leaves it out as a child - and
     * the type is the first thing worth knowing about an attribute. It is read through the typed
     * getter the attribute table reads it through, never through {@code eGet}: the feature is
     * declared by the mcore {@code Field} the attribute extends, and asking a stored object for a
     * feature of another package by name fails inside EMF's feature-ID derivation. The attribute's
     * other table properties carry the same title, so this comes first and they skip it.
     * </p>
     *
     * @param out where to write
     * @param child the element, not <code>null</code>
     * @param written the titles written so far, which this adds to
     */
    private static void typeRow(MarkdownWriter out, EObject child, Set<String> written)
    {
        if (child instanceof BasicFeature)
        {
            out.row(TYPE, MetadataFormatter.formatType(((BasicFeature)child).getType()));
            written.add(TYPE);
        }
    }

    /**
     * The kind row: the address kind, and the model type beside it when the two differ.
     *
     * @param kind the canonical English kind of the address
     * @param child the element, not <code>null</code>
     * @return the cell text
     */
    private static String kindOf(String kind, EObject child)
    {
        String modelType = child.eClass().getName();
        if (kind == null || kind.isEmpty() || kind.equals(modelType))
        {
            return modelType;
        }
        return kind + " (" + modelType + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whether the element's type declares the feature behind a property title.
     *
     * @param child the element, not <code>null</code>
     * @param title the property title
     * @return <code>true</code> when the feature is there to read
     */
    private static boolean carries(EObject child, String title)
    {
        String name = PROPERTY_FEATURES.get(title);
        return name != null && feature(child, name) != null;
    }

    private static EStructuralFeature feature(EObject child, String name)
    {
        return child.eClass().getEStructuralFeature(name);
    }

    /**
     * The text of a plain string feature of an element - a name, a comment.
     *
     * @param child the element, not <code>null</code>
     * @param featureName the feature, for example {@code comment}
     * @return its text, or <code>null</code> when the element has no such feature or holds nothing
     */
    private static String text(EObject child, String featureName)
    {
        EStructuralFeature feature = feature(child, featureName);
        if (feature == null)
        {
            return null;
        }
        Object value = child.eGet(feature);
        return value == null ? null : value.toString();
    }
}
