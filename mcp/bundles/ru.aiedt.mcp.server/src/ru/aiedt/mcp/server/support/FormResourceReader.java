/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

import ru.aiedt.mcp.server.Activator;

/**
 * Reads the resources a form refers to, from the form itself.
 * <p>
 * The walk follows the form's containment tree and, at every object in it, the references that lead
 * out of the form. A reference is classified by what it points at, not by which property carries it:
 * a picture is a common picture because the target is one, a colour is a style element because the
 * target sits in one. That way a property this code has never heard of is read exactly as well as
 * the ones it has, and a later platform that adds a property does not silently lose its resource.
 * </p>
 * <p>
 * Three model shapes are followed on the way:
 * </p>
 * <ul>
 *   <li>a picture is carried by a {@code PictureRef} whose own {@code picture} points at the
 *       configuration's common picture - the common picture itself is a picture of {@code mcore},
 *       so following the reference is all there is to it;</li>
 *   <li>a style colour, font or border keeps a {@code color}, {@code font} or {@code border}
 *       pointing at the appearance element of the base configuration's style item, and that
 *       element is contained by the style item - the nearest metadata container is therefore the
 *       object to borrow;</li>
 *   <li>a dynamic list's main table is a view of the metadata model, whose own {@code mdObject}
 *       names the object shown - a document journal, when that is what the list shows.</li>
 * </ul>
 * <p>
 * Nothing is followed out of a resource once it is found: a journal's registered documents are
 * references of the journal, not parts of it, and borrowing a journal must not drag them in.
 * </p>
 * <p>
 * A reference whose target carries no address is recorded as unresolved rather than dropped: the
 * caller has to be able to see that the form names something the borrow will not bring.
 * </p>
 */
public final class FormResourceReader
{
    /** How many objects of one form are walked before the walk stops and says so. */
    private static final int MAX_OBJECTS = 20000;

    /** The number of hops taken through an {@code mdObject} or {@code form} feature before giving up. */
    private static final int MAX_HOPS = 4;

    /** Names of the style-reference classes of {@code mcore}, to the kind of object they name. */
    private static final String[] STYLE_REFERENCE_KINDS = {
        "StyleColor", FormResourceBorrow.STYLE_ITEM,
        "StyleFont", FormResourceBorrow.STYLE_ITEM,
        "StyleBorder", FormResourceBorrow.STYLE_ITEM,
        "PaletteColor", FormResourceBorrow.PALETTE_COLOR };

    private FormResourceReader()
    {
    }

    /**
     * Reads the resources of one form.
     *
     * @param source a form, its metadata object, or anything the form is reachable from; may be
     *            <code>null</code>
     * @return what the form needs, never <code>null</code>
     */
    public static FormResourceBorrow.Request read(Object source)
    {
        if (!(source instanceof EObject))
        {
            return FormResourceBorrow.Request.unreadable(
                "the base form was not read, so the resources it needs are unknown"); //$NON-NLS-1$
        }
        EObject form = deeperForm((EObject)source);
        FormResourceBorrow.Request request = new FormResourceBorrow.Request();
        Set<String> seen = new LinkedHashSet<>();
        Set<EObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<EObject> queue = new ArrayDeque<>();
        queue.add(form);
        int walked = 0;
        while (!queue.isEmpty())
        {
            EObject object = queue.poll();
            if (object == null || !visited.add(object))
            {
                continue;
            }
            if (++walked > MAX_OBJECTS)
            {
                request.truncated = "the form holds more than " + MAX_OBJECTS //$NON-NLS-1$
                    + " objects and the walk stopped there; resources after that point are not" //$NON-NLS-1$
                    + " in this answer"; //$NON-NLS-1$
                break;
            }
            for (EReference reference : object.eClass().getEAllReferences())
            {
                if (reference.isContainment())
                {
                    continue;
                }
                Object value = valueOf(object, reference);
                if (value instanceof List)
                {
                    for (Object element : (List<?>)value)
                    {
                        consider(element, request, seen);
                    }
                }
                else
                {
                    consider(value, request, seen);
                }
            }
            queue.addAll(object.eContents());
        }
        return request;
    }

    /**
     * The form itself, from whatever carries it.
     * <p>
     * A form metadata object holds the form's content under its own {@code form} feature, so the
     * walk starts one hop below the address the caller borrowed. A caller that hands in the content
     * directly is read as it stands.
     * </p>
     *
     * @param source the object the caller read
     * @return the form content, or the source when there is no such hop
     */
    private static EObject deeperForm(EObject source)
    {
        EObject current = source;
        for (int hop = 0; hop < MAX_HOPS; hop++)
        {
            EStructuralFeature feature = current.eClass().getEStructuralFeature("form"); //$NON-NLS-1$
            if (feature == null || feature.isMany() || feature.isDerived())
            {
                return current;
            }
            Object value = valueOf(current, feature);
            if (!(value instanceof EObject) || value == current)
            {
                return current;
            }
            current = (EObject)value;
        }
        return current;
    }

    /**
     * One reference value, classified into the request or left out when it is no form resource.
     *
     * @param value the reference's target
     * @param request the request being built
     * @param seen the addresses already recorded
     */
    private static void consider(Object value, FormResourceBorrow.Request request, Set<String> seen)
    {
        if (!(value instanceof EObject))
        {
            return;
        }
        Addressed addressed = addressOf((EObject)value, 0);
        if (addressed == null)
        {
            return;
        }
        if (addressed.reference != null)
        {
            if (seen.add(addressed.reference.fqn))
            {
                request.references.add(addressed.reference);
            }
            return;
        }
        String key = addressed.unresolved.kind + '\u0000' + addressed.unresolved.reference;
        if (seen.add(key))
        {
            request.unresolved.add(addressed.unresolved);
        }
    }

    /** What one reference resolved to: an address, a named failure, or nothing to report. */
    private static final class Addressed
    {
        private final FormResourceBorrow.Reference reference;

        private final FormResourceBorrow.Unresolved unresolved;

        private Addressed(FormResourceBorrow.Reference reference, FormResourceBorrow.Unresolved unresolved)
        {
            this.reference = reference;
            this.unresolved = unresolved;
        }

        private static Addressed at(FormResourceBorrow.Reference reference)
        {
            return new Addressed(reference, null);
        }

        private static Addressed named(FormResourceBorrow.Unresolved unresolved)
        {
            return new Addressed(null, unresolved);
        }
    }

    /**
     * What one reference points at, as a borrow would address it.
     *
     * @param target the reference's target
     * @param hop how many {@code mdObject} hops have been taken already
     * @return the address, the named failure, or <code>null</code> when the target is no form
     *         resource at all
     */
    private static Addressed addressOf(EObject target, int hop)
    {
        if (target == null || hop > MAX_HOPS)
        {
            return null;
        }
        EObject shown = shownObject(target);
        if (shown != null && shown != target)
        {
            return addressOf(shown, hop + 1);
        }
        if (target.eIsProxy())
        {
            return proxyAddress(target);
        }
        MdObject metadata = nearestMetadataObject(target);
        if (metadata != null)
        {
            return metadataAddress(metadata);
        }
        String styleKind = styleReferenceKind(target);
        if (styleKind != null)
        {
            return Addressed.named(new FormResourceBorrow.Unresolved(styleKind, describe(target),
                "the style reference does not resolve to a style item, so the object it names" //$NON-NLS-1$
                    + " cannot be borrowed")); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The metadata object a view stands for, when the object is one.
     *
     * @param target the reference's target
     * @return the object shown, or <code>null</code> when the target stands for nothing
     */
    private static EObject shownObject(EObject target)
    {
        EStructuralFeature feature = target.eClass().getEStructuralFeature("mdObject"); //$NON-NLS-1$
        if (feature == null || feature.isMany())
        {
            return null;
        }
        Object shown = valueOf(target, feature);
        return shown instanceof EObject && shown != target ? (EObject)shown : null;
    }

    /**
     * The nearest enclosing metadata object, which is the object an address exists for.
     *
     * @param target the reference's target
     * @return the enclosing metadata object, or <code>null</code> when there is none
     */
    private static MdObject nearestMetadataObject(EObject target)
    {
        for (EObject current = target; current != null && !current.eIsProxy(); current = current.eContainer())
        {
            if (current instanceof MdObject)
            {
                return (MdObject)current;
            }
        }
        return null;
    }

    /**
     * The address of a resolved metadata object.
     *
     * @param object the object
     * @return the address, the named failure, or <code>null</code> when the kind is no form resource
     */
    private static Addressed metadataAddress(MdObject object)
    {
        String kind = FormResourceBorrow.resourceKind(object.eClass().getName());
        if (kind == null)
        {
            // A catalogue or a document a form's attribute type refers to is not a resource the
            // form shows. Those are type dependencies, which the child walk reports separately.
            return null;
        }
        String fqn = fqnOf(object, kind);
        if (fqn == null)
        {
            return Addressed.named(new FormResourceBorrow.Unresolved(kind, describe(object),
                "the object has no address in this model, so it cannot be borrowed by name")); //$NON-NLS-1$
        }
        return Addressed.at(new FormResourceBorrow.Reference(kind, fqn));
    }

    /**
     * The address of a metadata object: the model's own name for it when the model answers one,
     * otherwise its kind and name.
     *
     * @param object the object
     * @param kind the canonical resource kind
     * @return the address, or <code>null</code> when neither source names it
     */
    private static String fqnOf(MdObject object, String kind)
    {
        if (object instanceof IBmObject)
        {
            try
            {
                String fqn = ((IBmObject)object).bmGetFqn();
                if (fqn != null && !fqn.isEmpty())
                {
                    return fqn;
                }
            }
            catch (RuntimeException notNamed)
            {
                // An object that does not answer its own address is still named by kind and name.
                Activator.logDebug("FormResourceReader: bmGetFqn failed for " //$NON-NLS-1$
                    + object.eClass().getName() + ": " + notNamed.getMessage()); //$NON-NLS-1$
            }
        }
        String name = object.getName();
        if (name == null || name.isEmpty())
        {
            return null;
        }
        return kind + "." + name; //$NON-NLS-1$
    }

    /**
     * The address a reference that does not resolve stands for, decoded from the model's own record
     * of it.
     *
     * @param proxy the unresolved reference target
     * @return the address, or the named failure when the record names nothing
     */
    private static Addressed proxyAddress(EObject proxy)
    {
        URI uri = EcoreUtil.getURI(proxy);
        String text = uri == null ? null : uri.toString();
        String kind = FormResourceBorrow.resourceKind(proxy.eClass().getName());
        if (kind != null)
        {
            String name = nameOf(text, kind);
            if (name == null)
            {
                return Addressed.named(new FormResourceBorrow.Unresolved(kind, describe(proxy),
                    "the reference does not resolve and its record names no " + kind //$NON-NLS-1$
                        + ", so no address follows from it")); //$NON-NLS-1$
            }
            return Addressed.at(new FormResourceBorrow.Reference(kind, kind + "." + name)); //$NON-NLS-1$
        }
        String styleKind = styleReferenceKind(proxy);
        if (styleKind != null)
        {
            return Addressed.named(new FormResourceBorrow.Unresolved(styleKind, describe(proxy),
                "the style reference does not resolve, so the object it names cannot be borrowed")); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The object name a reference's own record carries.
     * <p>
     * A reference is recorded by the address of the object it stands for. Both spellings the model
     * uses are read: the directory the object lives in ({@code CommonPictures/Logo/}) and the dotted
     * object name ({@code CommonPicture.Logo}).
     * </p>
     *
     * @param text the reference's recorded address, or <code>null</code>
     * @param kind the canonical resource kind
     * @return the name, or <code>null</code> when neither spelling is there
     */
    private static String nameOf(String text, String kind)
    {
        if (text == null || text.isEmpty())
        {
            return null;
        }
        String directory = kind + "s/"; //$NON-NLS-1$
        int folder = text.indexOf(directory);
        if (folder >= 0)
        {
            String tail = text.substring(folder + directory.length());
            int slash = tail.indexOf('/');
            String name = slash >= 0 ? tail.substring(0, slash) : tail;
            return stripped(name);
        }
        String marker = kind + "."; //$NON-NLS-1$
        int dotted = text.lastIndexOf(marker);
        if (dotted >= 0)
        {
            String tail = text.substring(dotted + marker.length());
            int hash = tail.indexOf('#');
            return stripped(hash >= 0 ? tail.substring(0, hash) : tail);
        }
        return null;
    }

    private static String stripped(String name)
    {
        if (name == null || name.isEmpty())
        {
            return null;
        }
        String without = name.endsWith(".mdo") ? name.substring(0, name.length() - 4) : name; //$NON-NLS-1$
        return without.isEmpty() ? null : without;
    }

    /**
     * The kind of object a style reference names, from the class of the reference.
     *
     * @param target the reference or its target
     * @return the canonical kind, or <code>null</code> when the object is no style reference
     */
    private static String styleReferenceKind(EObject target)
    {
        String className = target.eClass().getName();
        for (int i = 0; i + 1 < STYLE_REFERENCE_KINDS.length; i += 2)
        {
            if (STYLE_REFERENCE_KINDS[i].equals(className))
            {
                return STYLE_REFERENCE_KINDS[i + 1];
            }
        }
        return null;
    }

    /**
     * What the answer calls a reference it could not address.
     *
     * @param target the reference or its target
     * @return the name the object answers, or the text of the record behind it
     */
    private static String describe(EObject target)
    {
        Object name = valueOf(target, target.eClass().getEStructuralFeature("name")); //$NON-NLS-1$
        if (name instanceof String && !((String)name).isEmpty())
        {
            return (String)name;
        }
        if (target.eIsProxy())
        {
            URI uri = EcoreUtil.getURI(target);
            return uri == null ? "(no address)" : uri.toString(); //$NON-NLS-1$
        }
        String className = target.eClass().getName();
        return className == null || className.isEmpty()
            ? target.getClass().getSimpleName().toLowerCase(Locale.ROOT)
            : className;
    }


    /**
     * One feature's value, or <code>null</code> when the model refuses to answer.
     *
     * @param object the object
     * @param feature the feature to read
     * @return the value, or <code>null</code>
     */
    private static Object valueOf(EObject object, EStructuralFeature feature)
    {
        if (object == null || feature == null)
        {
            return null;
        }
        try
        {
            return object.eGet(feature);
        }
        catch (RuntimeException unreadable)
        {
            // A feature whose value cannot be read contributes no resource; the rest of the form
            // is still read, and the exception is kept in the trace rather than thrown away.
            Activator.logDebug("FormResourceReader: reading " + object.eClass().getName() + "." //$NON-NLS-1$ //$NON-NLS-2$
                + feature.getName() + " failed: " + unreadable.getMessage()); //$NON-NLS-1$
            return null;
        }
    }
}
