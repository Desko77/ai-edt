/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;

import ru.aiedt.mcp.server.Activator;

/**
 * Asks what a new release breaks in an extension, object by object.
 * <p>
 * <b>An extension breaks against a release differently from a configuration.</b> A configuration is
 * merged and the conflicts are visible in the comparison; an extension is either applied by the
 * platform or refused whole, and the reason arrives as one message about the first thing that went
 * wrong. So the useful thing to do beforehand is to enumerate what an extension is coupled to and
 * check each coupling separately, which is what this does.
 * </p>
 * <p>
 * <b>What it cannot do, said here rather than discovered later.</b> Finding nothing does not mean
 * the extension applies. Only the platform loading it says that. This reads declarations: an object
 * an extension adopts, a field it borrows, a type it depends on. A dependency written as a string
 * in code, a name inside a query, a controlled fragment whose text drifted - none of those are
 * declarations, and none of them are visible from here.
 * </p>
 */
public final class ExtensionFitness
{
    /** How many findings one answer carries before it stops being readable. */
    private static final int MAX_FINDINGS = 500;

    /**
     * How many addresses without an adoption link the one summary finding names.
     * <p>
     * A few, so the caller can start looking, and not the whole list: the summary exists because
     * the list is what made the answer unreadable in the first place. The full list is one
     * {@code update_borrowed} call away and is named in the finding.
     * </p>
     */
    private static final int SUMMARY_EXAMPLES = 5;

    /** One thing the new release broke. */
    public static final class Finding
    {
        /** What the extension is coupled to. */
        public String object;

        /** What kind of coupling it is - the adopted object, one of its fields, a type. */
        public String kind;

        /** What happened to it in the new release. */
        public String what;

        /**
         * Records one finding.
         *
         * @param object what the extension is coupled to.
         * @param kind the kind of coupling.
         * @param what happened to it.
         */
        public Finding(String object, String kind, String what)
        {
            this.object = object;
            this.kind = kind;
            this.what = what;
        }
    }

    /** What a new release does to an extension. */
    public static final class Verdict
    {
        /** Why nothing could be checked. Present only when the answer is a refusal. */
        public String cannotTell;

        /** How many objects the extension adopts from the configuration. */
        public int adoptedObjects;

        /**
         * How many adopted objects carry no link to the object they were adopted from.
         * <p>
         * Not a finding each: this is one condition of the project, counted once. See
         * {@link #addUnlinkedSummary}.
         * </p>
         */
        public int unlinkedObjects;

        /** How many adopted attributes carry no link to the attribute they borrow. */
        public int unlinkedAttributes;

        /** The first few addresses without a link, named by the one summary finding. */
        public final List<String> unlinkedExamples = new ArrayList<>();

        /** What the release broke. */
        public final List<Finding> findings = new ArrayList<>();

        /** True when there were more findings than one answer carries. */
        public boolean truncated;
    }

    private ExtensionFitness()
    {
        // Static check.
    }

    /**
     * Checks every object an extension adopts against the configuration it would be applied to.
     *
     * @param extensionProject the extension.
     * @param baseProject the configuration the new delivery is loaded as.
     * @return what the release breaks, or a refusal
     */
    public static Verdict check(String extensionProject, String baseProject)
    {
        Verdict verdict = new Verdict();
        IProject ext = ProjectResolver.resolve(extensionProject);
        IProject base = ProjectResolver.resolve(baseProject);
        if (ext == null)
        {
            verdict.cannotTell = ProjectResolver.describeNotFound(extensionProject);
            return verdict;
        }
        if (base == null)
        {
            verdict.cannotTell = ProjectResolver.describeNotFound(baseProject);
            return verdict;
        }
        try
        {
            com._1c.g5.v8.dt.core.platform.IConfigurationProvider provider =
                Activator.getDefault().getConfigurationProvider();
            Configuration extConfig = provider == null ? null : provider.getConfiguration(ext);
            Configuration baseConfig = provider == null ? null : provider.getConfiguration(base);
            if (extConfig == null || baseConfig == null)
            {
                verdict.cannotTell = "one of the configurations is not loaded - both projects have " //$NON-NLS-1$
                    + "to be open and indexed"; //$NON-NLS-1$
                return verdict;
            }
            walk(extConfig, baseConfig, verdict);
        }
        catch (RuntimeException | LinkageError cannotCheck)
        {
            verdict.cannotTell = "the extension could not be checked: " + cannotCheck; //$NON-NLS-1$
            Activator.logDebug("extension fitness failed: " + cannotCheck); //$NON-NLS-1$
        }
        return verdict;
    }

    /**
     * Walks the extension's objects and looks each one up in the delivery.
     *
     * @param extConfig the extension's configuration.
     * @param baseConfig the delivery's configuration.
     * @param verdict the answer being built.
     */
    static void walk(Configuration extConfig, Configuration baseConfig, Verdict verdict)
    {
        for (String type : MetadataTypeCatalog.getAllEnglishSingularNames())
        {
            List<? extends MdObject> objects;
            try
            {
                objects = MetadataTypeCatalog.getObjects(extConfig, type);
            }
            catch (RuntimeException noSuchCollection)
            {
                continue;
            }
            if (objects == null)
            {
                continue;
            }
            for (MdObject object : objects)
            {
                if (object == null || object.getName() == null || !isAdopted(object))
                {
                    continue;
                }
                verdict.adoptedObjects++;
                checkOne(type, object, baseConfig, verdict);
            }
        }
        addUnlinkedSummary(verdict);
    }

    /**
     * Says whether an object is one the extension borrowed from the configuration.
     * <p>
     * An object the extension invented is its own and cannot be broken by a release; only what it
     * borrowed is coupled to something that can change underneath it.
     * </p>
     *
     * @param object the object.
     * @return <code>true</code> when it was adopted
     */
    private static boolean isAdopted(MdObject object)
    {
        try
        {
            Object belonging = object.getObjectBelonging();
            return belonging != null && "ADOPTED".equalsIgnoreCase(String.valueOf(belonging)); //$NON-NLS-1$
        }
        catch (RuntimeException | LinkageError cannotTell)
        {
            return false;
        }
    }

    /**
     * Looks one adopted object up in the delivery and compares what the extension borrows.
     *
     * @param type the metadata type.
     * @param adopted the object as the extension has it.
     * @param baseConfig the delivery.
     * @param verdict the answer being built.
     */
    private static void checkOne(String type, MdObject adopted, Configuration baseConfig,
        Verdict verdict)
    {
        String fqn = type + "." + adopted.getName(); //$NON-NLS-1$
        MdObject inBase = MetadataTypeCatalog.findObject(baseConfig, type, adopted.getName());
        if (inBase == null)
        {
            // The heaviest finding there is: everything the extension does to this object has
            // nothing left to do it to.
            add(verdict, new Finding(fqn, "object", //$NON-NLS-1$
                "the delivery no longer has this object, so nothing the extension borrows from " //$NON-NLS-1$
                    + "it exists")); //$NON-NLS-1$
            return;
        }
        compareSourceUuid(fqn, "object", adopted, inBase, verdict); //$NON-NLS-1$
        compareFields(fqn, adopted, inBase, verdict);
    }

    /**
     * Checks whether a same-named delivery object is the one the extension adopted.
     * The extension copy has its own UUID; the separate adoption link names the base UUID.
     * <p>
     * <b>A missing adoption link is one condition of the project, not one finding per object.</b>
     * An extension built by an older build or edited outside {@code borrow_object} can hold an
     * object with {@code objectBelonging=Adopted} and no {@code extendedConfigurationObject} at
     * all. Measured on a stand: 52 of the 53 findings on 46 adopted objects each said the UUID
     * could not be read, and the one real finding was buried among them. Such an object has no
     * base to be compared with, so it is counted here and reported once by
     * {@link #addUnlinkedSummary}.
     * </p>
     * <p>
     * <b>An object with a link keeps the per-object finding.</b> A UUID that differs is a
     * replacement, and a UUID the delivery side would not read is said so on the delivery's side:
     * both are about that object alone and are what this check exists for.
     * </p>
     */
    private static void compareSourceUuid(String fqn, String subject, EObject extension,
        EObject delivery, Verdict verdict)
    {
        UUID sourceUuid = null;
        boolean sourceUnreadable = false;
        if (extension instanceof MdObject mdExtension)
        {
            try
            {
                sourceUuid = mdExtension.getExtendedConfigurationObject();
            }
            catch (RuntimeException | LinkageError unreadable)
            {
                // Reported below as unreadable instead of treated as agreement.
                sourceUnreadable = true;
            }
            if (!sourceUnreadable && sourceUuid == null)
            {
                ObjectBelonging belonging = belongingOf(mdExtension);
                if (belonging == ObjectBelonging.NATIVE)
                {
                    // An object the extension invented has no source to check.
                    return;
                }
                if (belonging == ObjectBelonging.ADOPTED)
                {
                    countWithoutLink(verdict, fqn, subject);
                    return;
                }
            }
        }
        UUID deliveryUuid = null;
        if (delivery instanceof MdObject mdDelivery)
        {
            try
            {
                deliveryUuid = mdDelivery.getUuid();
            }
            catch (RuntimeException | LinkageError unreadable)
            {
                // Report an unreadable UUID below instead of treating it as agreement.
            }
        }
        String kind = subject + " UUID"; //$NON-NLS-1$
        if (sourceUuid == null || deliveryUuid == null)
        {
            add(verdict, new Finding(fqn, kind, "the UUID could not be read on " //$NON-NLS-1$
                + (sourceUuid == null && deliveryUuid == null ? "either side" //$NON-NLS-1$
                    : sourceUuid == null ? "the extension's side" : "the delivery's side") //$NON-NLS-1$ //$NON-NLS-2$
                + ", so nothing was compared")); //$NON-NLS-1$
        }
        else if (!sourceUuid.equals(deliveryUuid))
        {
            add(verdict, new Finding(fqn, kind, "the delivery has a different " + subject //$NON-NLS-1$
                + " under this name (UUID mismatch)")); //$NON-NLS-1$
        }
    }

    /**
     * Reads an object's belonging, or nothing when this runtime cannot answer.
     *
     * @param object the object.
     * @return the belonging, or <code>null</code> when it could not be read
     */
    private static ObjectBelonging belongingOf(MdObject object)
    {
        try
        {
            return object.getObjectBelonging();
        }
        catch (RuntimeException | LinkageError unreadable)
        {
            return null;
        }
    }

    /**
     * Counts one adopted address that carries no link to the base it was adopted from.
     * <p>
     * Counted rather than reported: the answer gets one summary finding for all of them. The
     * address is kept only while the examples are fewer than {@link #SUMMARY_EXAMPLES}, so a
     * project with hundreds of them does not put hundreds of names into one sentence.
     * </p>
     *
     * @param verdict the answer being built.
     * @param fqn the address in the extension.
     * @param subject {@code object} or {@code attribute}.
     */
    private static void countWithoutLink(Verdict verdict, String fqn, String subject)
    {
        if ("attribute".equals(subject)) //$NON-NLS-1$
        {
            verdict.unlinkedAttributes++;
        }
        else
        {
            verdict.unlinkedObjects++;
        }
        if (verdict.unlinkedExamples.size() < SUMMARY_EXAMPLES)
        {
            verdict.unlinkedExamples.add(fqn);
        }
    }

    /**
     * Adds the one finding that stands for every adopted address with no adoption link.
     * <p>
     * <b>Added after every real finding on purpose.</b> The point of the summary is that the
     * lines it replaces were all saying the same thing about nothing being compared, and that
     * they made the answer unreadable: a caller who stops at the first finding must meet a real
     * one, and a caller who reads to the end learns how many addresses were not compared and how
     * to link them. It is not added through {@link #add}, because the finding cap would then be
     * able to drop exactly the finding that keeps the noise out of the answer.
     * </p>
     *
     * @param verdict the answer being built.
     */
    private static void addUnlinkedSummary(Verdict verdict)
    {
        int objects = verdict.unlinkedObjects;
        int attributes = verdict.unlinkedAttributes;
        if (objects == 0 && attributes == 0)
        {
            return;
        }
        StringBuilder what = new StringBuilder("they carry no extendedConfigurationObject, so "); //$NON-NLS-1$
        what.append("there is no base object to compare them with and their UUIDs were not "); //$NON-NLS-1$
        what.append("checked. Examples: ").append(String.join(", ", verdict.unlinkedExamples)); //$NON-NLS-1$ //$NON-NLS-2$
        int named = verdict.unlinkedExamples.size();
        if (objects + attributes > named)
        {
            what.append(", and ").append(objects + attributes - named).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Named, not promised. update_borrowed reviews drift: it lists each of these under
        // notChecked and writes only type conflicts and borrowed forms, so it cannot put the link
        // back. borrow_object can, which is the whole way forward.
        what.append(". update_borrowed lists every one of them under notChecked and writes no "); //$NON-NLS-1$
        what.append("link; borrow_object (borrow_child for a borrowed attribute) writes it."); //$NON-NLS-1$
        verdict.findings.add(new Finding(describeAffected(objects, attributes), "adoption link", //$NON-NLS-1$
            what.toString()));
    }

    /**
     * Counts the addresses without a link, in words.
     * <p>
     * The affected set is what the one summary finding is about, so it is written where a caller
     * looks for the subject of a finding. Both halves are named even when one is zero, because a
     * reader who sees only "objects" has to guess whether attributes were looked at.
     * </p>
     *
     * @param objects how many adopted objects have no link
     * @param attributes how many adopted attributes have no link
     * @return the phrase, for example {@code 3 adopted objects and 1 adopted attribute}
     */
    static String describeAffected(int objects, int attributes)
    {
        return objects + " adopted " + (objects == 1 ? "object" : "objects") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " and " + attributes + " adopted " //$NON-NLS-1$ //$NON-NLS-2$
            + (attributes == 1 ? "attribute" : "attributes"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Compares the fields the extension borrows with the ones the delivery has.
     *
     * @param fqn the object.
     * @param adopted the extension's copy.
     * @param inBase the delivery's copy.
     * @param verdict the answer being built.
     */
    private static void compareFields(String fqn, MdObject adopted, MdObject inBase, Verdict verdict)
    {
        Map<String, EObject> mine = MdChildren.byName(adopted, "getAttributes"); //$NON-NLS-1$
        Map<String, EObject> theirs = MdChildren.byName(inBase, "getAttributes"); //$NON-NLS-1$
        for (Map.Entry<String, EObject> field : mine.entrySet())
        {
            EObject other = theirs.get(field.getKey());
            if (other == null)
            {
                add(verdict, new Finding(fqn + "." + field.getKey(), "attribute", //$NON-NLS-1$ //$NON-NLS-2$
                    "the delivery no longer has this attribute")); //$NON-NLS-1$
                continue;
            }
            compareSourceUuid(fqn + "." + field.getKey(), "attribute", field.getValue(), other, //$NON-NLS-1$ //$NON-NLS-2$
                verdict);
            String was = MdChildren.borrowedTypeOf(field.getValue());
            String now = MdChildren.typeOf(other);
            if (MdChildren.NO_OPINION.equals(was))
            {
                // The extension holds no type for this attribute, so it takes the delivery's and
                // the two cannot disagree. Measured: eight of eleven findings on a real extension
                // were this, reported as "could not be read" - noise that made a healthy extension
                // look like a broken one.
                continue;
            }
            if (was == null || now == null)
            {
                // Said, not skipped. A type nobody could read is not a type that matches, and a
                // silent skip here reads in the answer exactly like agreement - which is how a
                // delivery that retyped a borrowed field would pass unnoticed.
                add(verdict, new Finding(fqn + "." + field.getKey(), "attribute type", //$NON-NLS-1$ //$NON-NLS-2$
                    "the type could not be read on " //$NON-NLS-1$
                        + (was == null && now == null ? "either side" //$NON-NLS-1$
                            : was == null ? "the extension's side" : "the delivery's side") //$NON-NLS-1$ //$NON-NLS-2$
                        + ", so nothing was compared")); //$NON-NLS-1$
                continue;
            }
            if (!was.equals(now))
            {
                // Not cosmetic. Code written against one type and run against another fails where
                // it is used, not where it is declared, which is the hardest kind to trace back.
                add(verdict, new Finding(fqn + "." + field.getKey(), "attribute type", //$NON-NLS-1$ //$NON-NLS-2$
                    "the type changed: " + was + " -> " + now)); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    /**
     * Adds a finding, stopping short rather than running away with the answer.
     *
     * @param verdict the answer being built.
     * @param finding what was found.
     */
    private static void add(Verdict verdict, Finding finding)
    {
        if (verdict.findings.size() >= MAX_FINDINGS)
        {
            verdict.truncated = true;
            return;
        }
        verdict.findings.add(finding);
    }

    /** Reads named children off a metadata object without knowing its type. */
    static final class MdChildren
    {
        private MdChildren()
        {
            // Static helper.
        }

        /**
         * Indexes an object's children by name.
         *
         * @param object the owner.
         * @param getter the accessor, by name.
         * @return the children by name, empty when the owner has no such collection
         */
        static Map<String, EObject> byName(MdObject object, String getter)
        {
            Map<String, EObject> found = new LinkedHashMap<>();
            try
            {
                Object list = object.getClass().getMethod(getter).invoke(object);
                if (!(list instanceof List))
                {
                    return found;
                }
                for (Object child : (List<?>)list)
                {
                    if (!(child instanceof EObject))
                    {
                        continue;
                    }
                    Object name = child.getClass().getMethod("getName").invoke(child); //$NON-NLS-1$
                    if (name != null)
                    {
                        found.put(String.valueOf(name), (EObject)child);
                    }
                }
            }
            catch (ReflectiveOperationException | RuntimeException noSuchCollection)
            {
                // An object type without attributes is ordinary, not a failure.
                return found;
            }
            return found;
        }

        /** What an extension records when it has no type of its own: the element, empty. */
        static final String NO_OPINION = ""; //$NON-NLS-1$

        /**
         * Reads the type a borrowed field was borrowed against.
         * <p>
         * <b>Measured, and it is not where a field's type usually lives.</b> A borrowed attribute
         * carries an empty ordinary type and keeps the real one under its extension node, as the
         * extension's own record of what it took: {@code extension.typeExtension.types.type}. Read
         * from the usual place it comes back empty, the comparison is skipped, and a delivery that
         * retyped the field passes as though nothing happened - which is what a stand showed.
         * </p>
         *
         * @param field the borrowed field.
         * @return the type names it was borrowed against, or the ordinary type when it has one
         */

        static String borrowedTypeOf(EObject field)
        {
            try
            {
                Object extension = field.getClass().getMethod("getExtension").invoke(field); //$NON-NLS-1$
                if (extension != null)
                {
                    Object typeExtension =
                        extension.getClass().getMethod("getTypeExtension").invoke(extension); //$NON-NLS-1$
                    String borrowed = renderBorrowed(typeExtension);
                    if (borrowed != null)
                    {
                        return borrowed;
                    }
                }
            }
            catch (ReflectiveOperationException | RuntimeException noExtension)
            {
                // A field that is not borrowed has no extension node, and its ordinary type is the
                // right answer.
                Activator.logDebug("no type extension on a field: " + noExtension); //$NON-NLS-1$
            }
            return typeOf(field);
        }

        /**
         * Renders the extension's own record of a borrowed type, by name.
         * <p>
         * <b>It is a list of entries, not a list of types.</b> An ordinary composition holds the
         * types themselves, so naming each element names the type. The extension holds one entry
         * per type - {@code state} beside {@code type} - and naming the entry gives nothing,
         * because an entry has no name of its own. Read as an ordinary composition it comes back
         * empty, the comparison is skipped, and a delivery that retyped the field passes as though
         * nothing happened. Measured on a stand: the extension had {@code Number}, the delivery
         * {@code String}, and the check reported no finding.
         * </p>
         *
         * @param typeExtension the extension's composition block, possibly nothing.
         * @return the names, sorted, or <code>null</code> when nothing resolves
         */
        static String renderBorrowed(Object typeExtension)
        {
            Object entries = invokeNoArg(typeExtension, "getTypes"); //$NON-NLS-1$
            if (!(entries instanceof List))
            {
                return null;
            }
            if (((List<?>)entries).isEmpty())
            {
                // No entries at all - the extension wrote down that it has no type of its own.
                // Told apart below from entries whose names would not read: there the extension
                // HAS an opinion and this could not make it out, which is a different answer.
                return NO_OPINION;
            }
            List<String> names = new ArrayList<>();
            for (Object entry : (List<?>)entries)
            {
                Object type = invokeNoArg(entry, "getType"); //$NON-NLS-1$
                String name = BmDefinedTypeHelper.readTypeNameOf(type != null ? type : entry);
                if (name != null && !name.isEmpty())
                {
                    names.add(name);
                }
            }
            if (names.isEmpty())
            {





                return null;
            }
            java.util.Collections.sort(names);
            return String.join(", ", names); //$NON-NLS-1$
        }

        private static Object invokeNoArg(Object target, String getter)
        {
            if (target == null)
            {
                return null;
            }
            try
            {
                return target.getClass().getMethod(getter).invoke(target);
            }
            catch (ReflectiveOperationException | RuntimeException absent)
            {
                Activator.logDebug(getter + " is not on " + target.getClass() + ": " + absent); //$NON-NLS-1$ //$NON-NLS-2$
                return null;
            }
        }

        /**
         * Renders a type description by name.
         *
         * @param typeDescription the description, possibly nothing.
         * @return the names, sorted, or <code>null</code> when nothing resolves
         */
        static String render(Object typeDescription)
        {
            if (typeDescription == null)
            {
                return null;
            }
            java.util.List<String> names =
                new ArrayList<>(BmDefinedTypeHelper.readTypeDescriptionNames(typeDescription));
            if (names.isEmpty())
            {
                return null;
            }
            java.util.Collections.sort(names);
            return String.join(", ", names); //$NON-NLS-1$
        }

        /**
         * Renders a field's type for comparison, by name.
         * <p>
         * <b>Not by toString.</b> A TypeDescription answers toString with its identity, so two
         * instances describing the very same type compare unequal - measured on an untouched
         * extension, which reported every borrowed attribute as having changed type. A check that
         * cries wolf on a clean configuration is worse than no check: the one real finding arrives
         * among the false ones and is read as another of them.
         * </p>
         *
         * @param field the field.
         * @return the type names, sorted so the same type always renders the same way, or
         *         {@code null} when the field does not answer with a type
         */
        static String typeOf(EObject field)
        {
            try
            {
                Object type = field.getClass().getMethod("getType").invoke(field); //$NON-NLS-1$
                if (type == null)
                {
                    return null;
                }
                // Nothing resolvable is not the same as a type: returning the identity here
                // would put the false comparison straight back.
                return render(type);
            }
            catch (ReflectiveOperationException | RuntimeException noType)
            {
                return null;
            }
        }
    }
}
