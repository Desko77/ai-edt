/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;

import ru.aiedt.mcp.server.Activator;

/**
 * The synonym EDT derives from a metadata identifier when the caller gives none.
 * <p>
 * One rule for every creation path in every bundle: split CamelCase into words, keep acronyms
 * whole, and remove the configuration's own {@code namePrefix} from the start of the name when
 * text remains after it. The name itself is never changed. The object's own synonym map is
 * written by the caller (the metadata constructor uses {@code applyMdObjectSynonym}); this helper
 * only resolves the text, so a holder that is not an {@code MdObject} (a predefined item's
 * presentation) applies the same rule.
 * </p>
 */
public final class MetadataSynonym
{
    /** The source of a synonym the caller stated explicitly; the shared answer vocabulary. */
    public static final String SOURCE_EXPLICIT = "explicit"; //$NON-NLS-1$
    /** The source of a synonym formed from the object's name; the shared answer vocabulary. */
    public static final String SOURCE_GENERATED = "generated"; //$NON-NLS-1$

    private MetadataSynonym()
    {
        // Read through the static entry points.
    }

    /**
     * Generates a synonym from a metadata identifier: split CamelCase into words at a small letter
     * or a digit, keep the first word as-is, lowercase the first letter of each following ordinary
     * word, and preserve acronyms (runs of capitals such as "ЭП" / "НДС"). Examples:
     * "СуммаДокумента" -> "Сумма документа", "АдресЭП" -> "Адрес ЭП",
     * "НомерТелефонаБезКодов" -> "Номер телефона без кодов", "ФормаСписка" -> "Форма списка",
     * "СуммаНДС" -> "Сумма НДС". The digit boundary is the ordinary-form generator's long-standing
     * rule, kept here so both bundles agree; the EDT wizard's own digit behaviour is not asserted.
     * <p>Limitation: two adjacent acronyms cannot be separated without a dictionary - e.g.
     * "НДСЭП" stays "НДСЭП". Underscores are kept as written.
     */
    public static String generatedFromName(String name)
    {
        if (name == null || name.isEmpty())
        {
            return name;
        }
        StringBuilder sb = new StringBuilder(name.length() + 8);
        for (int i = 0; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (i > 0 && Character.isUpperCase(c))
            {
                char prev = name.charAt(i - 1);
                char next = (i + 1 < name.length()) ? name.charAt(i + 1) : '\0';
                boolean wordStart = Character.isLowerCase(prev) || Character.isDigit(prev)
                    || (Character.isUpperCase(prev) && next != '\0' && Character.isLowerCase(next));
                if (wordStart)
                {
                    sb.append(' ');
                    // Lowercase the first letter of an ordinary word; keep the
                    // capital when it starts an acronym (next char also capital).
                    if (next != '\0' && Character.isLowerCase(next))
                    {
                        sb.append(Character.toLowerCase(c));
                    }
                    else
                    {
                        sb.append(c);
                    }
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /**
     * Generates a synonym from a metadata name with the configuration's name prefix removed from
     * the front of the name. Removing a prefix is the only transformation made to the name: the
     * name itself is never changed, and a name that consists of the prefix alone, starts with a
     * different prefix, or is given without a configuration keeps every character it had.
     *
     * @param name the metadata identifier
     * @param configuration the configuration whose {@code namePrefix} applies; may be
     *            <code>null</code>
     * @return the generated synonym
     */
    public static String generatedFromName(String name, Configuration configuration)
    {
        return generatedFromName(nameWithoutPrefix(name, configuration));
    }

    /**
     * Generates a synonym from a metadata name, reading the name prefix from the project's
     * configuration.
     *
     * @param name the metadata identifier
     * @param project the project whose configuration is asked; may be <code>null</code>
     * @return the generated synonym
     */
    public static String generatedFromName(String name, IProject project)
    {
        return generatedFromName(name, configurationOf(project));
    }

    /**
     * The name a synonym is generated from: the name with the configuration's own
     * {@code namePrefix} removed when the name starts with it and text remains. Any other prefix -
     * another configuration's, an empty or whitespace-only one, none - is kept verbatim; a name
     * shorter than the prefix is kept whole.
     *
     * @param name the metadata identifier; may be <code>null</code>
     * @param configuration the configuration holding {@code namePrefix}; may be <code>null</code>
     * @return the name for synonym generation, never changed otherwise
     */
    public static String nameWithoutPrefix(String name, Configuration configuration)
    {
        if (name == null || configuration == null)
        {
            return name;
        }
        String prefix = configuration.getNamePrefix();
        if (prefix == null || prefix.trim().isEmpty())
        {
            return name;
        }
        if (name.startsWith(prefix) && name.length() > prefix.length())
        {
            return name.substring(prefix.length());
        }
        return name;
    }

    /**
     * The configuration the project holds, or <code>null</code> when there is no project, no
     * provider or no configuration.
     *
     * @param project the project; may be <code>null</code>
     * @return the configuration, or <code>null</code>
     */
    public static Configuration configurationOf(IProject project)
    {
        Activator activator = Activator.getDefault();
        IConfigurationProvider provider = activator == null ? null : activator.getConfigurationProvider();
        return provider != null && project != null ? provider.getConfiguration(project) : null;
    }
}
