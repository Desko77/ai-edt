/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import ru.aiedt.mcp.server.wire.ToolResult;

/**
 * The resources a borrowed form needs, borrowed one at a time.
 * <p>
 * A form is not self-contained. It shows common pictures, it draws with style items and palette
 * colours, it reads a settings storage, its command interface names commands, and its dynamic list
 * may show a document journal. Those objects live beside the form in the configuration, and an
 * extension that carries the form without them builds a {@code .cfe} the thin client refuses to
 * load. The opposite cure - borrowing whatever a form's references lead to - inflates the extension
 * with objects it never uses: a document journal's registered documents are the usual victim, and
 * they are a reference of the journal rather than a part of it.
 * </p>
 * <p>
 * So the composition is composed of exactly the addresses the form names. {@link #plan} decides,
 * for each of them, whether the extension already holds it, whether the platform lets this kind into
 * an extension at all, and whether it is fresh; {@link #run} places the fresh ones and records how
 * each attempt ended. The preview and the borrow both go through {@link #plan}, which is what makes
 * the preview's list and the borrow's list the same list - counted the same way, so a caller can
 * compare them. The plan of a borrow is read before the form itself is borrowed: adopting a form
 * may attach the resources it names in the same call, and a plan read afterwards would see them
 * already attached and call them already borrowed. {@link #borrow} keeps that order for every form
 * borrow.
 * </p>
 * <p>
 * One kind exists only from platform 8.5.1: a palette colour. The model says so itself - the
 * {@code PaletteColor} reference type of {@code mcore} is declared "since 8.5.1", and the 8.3.27
 * platform-support bundle's list of extension-available objects does not carry the palette colour
 * while the 8.5.1 bundle's does. On an 8.3 project such a reference is therefore named
 * {@link #NOT_APPLICABLE} and nothing is attempted for it, rather than failed with the adopt
 * service's words.
 * </p>
 */
public final class FormResourceBorrow
{
    /** A picture the form shows, borrowed as the configuration's common picture. */
    public static final String COMMON_PICTURE = "CommonPicture"; //$NON-NLS-1$

    /** A style element the form draws with - a colour, a font or a border. */
    public static final String STYLE_ITEM = "StyleItem"; //$NON-NLS-1$

    /** A palette colour the form uses. Model and platform both have it from 8.5.1. */
    public static final String PALETTE_COLOR = "PaletteColor"; //$NON-NLS-1$

    /** A style the form is bound to. */
    public static final String STYLE = "Style"; //$NON-NLS-1$

    /** The settings storage the form reads its settings from. */
    public static final String SETTINGS_STORAGE = "SettingsStorage"; //$NON-NLS-1$

    /** A document journal the form's dynamic list shows. */
    public static final String DOCUMENT_JOURNAL = "DocumentJournal"; //$NON-NLS-1$

    /** A common command the form's command interface relies on. */
    public static final String COMMON_COMMAND = "CommonCommand"; //$NON-NLS-1$

    /** A command of another metadata object, named by the form's command interface. */
    public static final String COMMAND = "Command"; //$NON-NLS-1$

    /** Why a resolved resource is not borrowed: the platform does not let this kind in. */
    public static final String NOT_ADOPTABLE = "notAdoptable"; //$NON-NLS-1$

    /** Why a resolved resource is not borrowed: the kind exists only from 8.5.1, and this is 8.3. */
    public static final String NOT_APPLICABLE = "notApplicableOnPlatform"; //$NON-NLS-1$

    /** Why a resolved resource is not borrowed: the adopt service refused the call. */
    public static final String REFUSED = "refused"; //$NON-NLS-1$

    /** The kinds whose own objects a form can carry into an extension. */
    private static final Set<String> RESOURCE_KINDS = new LinkedHashSet<>(List.of(
        COMMON_PICTURE, STYLE_ITEM, PALETTE_COLOR, STYLE, SETTINGS_STORAGE, DOCUMENT_JOURNAL,
        COMMON_COMMAND, COMMAND));

    /** The kinds the model itself introduces only in 8.5.1. */
    private static final Set<String> SINCE_EIGHT_FIVE = Set.of(PALETTE_COLOR);

    /** The platform flavour a project runs on, as far as it matters here. */
    public enum Flavour
    {
        /** 8.3 and earlier: a palette colour cannot be carried by an extension. */
        EIGHT_THREE,

        /** 8.5.1 and later: every kind this class knows can be carried. */
        EIGHT_FIVE,

        /** The runtime version could not be read, so nothing is refused on the strength of it. */
        UNKNOWN;

        /**
         * The flavour as the answer spells it.
         *
         * @return {@code 8.3}, {@code 8.5} or {@code unknown}
         */
        public String label()
        {
            switch (this)
            {
            case EIGHT_THREE:
                return "8.3"; //$NON-NLS-1$
            case EIGHT_FIVE:
                return "8.5"; //$NON-NLS-1$
            default:
                return "unknown"; //$NON-NLS-1$
            }
        }

        /**
         * The flavour of a runtime version.
         *
         * @param version the project's runtime version, or <code>null</code> when it could not be read
         * @return the flavour, never <code>null</code>
         */
        public static Flavour of(Object version)
        {
            if (!(version instanceof com._1c.g5.v8.dt.platform.version.Version))
            {
                return UNKNOWN;
            }
            com._1c.g5.v8.dt.platform.version.Version typed =
                (com._1c.g5.v8.dt.platform.version.Version)version;
            if (typed.getMajor() > 8 || (typed.getMajor() == 8 && typed.getMinor() >= 5))
            {
                return EIGHT_FIVE;
            }
            return typed.getMajor() == 8 ? EIGHT_THREE : UNKNOWN;
        }
    }

    /** What the platform said about carrying one resolved object into an extension. */
    public enum Answer
    {
        /** The platform accepts this kind. */
        YES,

        /** The platform refuses this kind. */
        NO,

        /** The question could not be asked - the adopt service is not reachable. */
        UNASKED
    }

    /**
     * The live model, read and never written.
     * <p>
     * Deliberately free of a mutating method: what a preview may do is this interface, not a
     * comment. The borrow itself is {@link #run}, and it is called only by the writer.
     * </p>
     */
    public interface State
    {
        /**
         * How the extension holds an address.
         *
         * @param fqn the address
         * @return the attachment state, never <code>null</code>
         */
        BmExtensionHelper.Attachment attachmentOf(String fqn);

        /**
         * Whether the platform lets the object at an address into an extension.
         *
         * @param fqn the address
         * @param kind the canonical resource kind
         * @return the platform's answer, never <code>null</code>
         */
        Answer adoptable(String fqn, String kind);
    }

    /** One resource the form named, addressed the way a borrow addresses an object. */
    public static final class Reference
    {
        /** The canonical resource kind. */
        public final String kind;

        /** The fully qualified address, for example {@code CommonPicture.Logo}. */
        public final String fqn;

        /**
         * @param kind the canonical kind
         * @param fqn the address
         */
        public Reference(String kind, String fqn)
        {
            this.kind = kind;
            this.fqn = fqn;
        }
    }

    /** A reference of the form that no address can be derived from, kept so the answer can say it. */
    public static final class Unresolved
    {
        /** The canonical kind, or the kind as the model spells it when even that is uncertain. */
        public final String kind;

        /** What the form holds - the reference's name, or its unresolved address text. */
        public final String reference;

        /** Why no address follows from it. */
        public final String reason;

        /**
         * @param kind the kind, or the model's spelling of it
         * @param reference what the form holds
         * @param reason why no address follows
         */
        public Unresolved(String kind, String reference, String reason)
        {
            this.kind = kind;
            this.reference = reference;
            this.reason = reason;
        }
    }

    /**
     * What reading one form produced: the addresses it needs, the references that resolved to
     * none, and - when the form could not be read at all - why.
     */
    public static final class Request
    {
        /** The resources the form needs, in the order the walk met them, without duplicates. */
        public final List<Reference> references = new ArrayList<>();

        /** The references no address follows from. */
        public final List<Unresolved> unresolved = new ArrayList<>();

        /** Why the form could not be read, or <code>null</code> when it was read. */
        public String unread;

        /** Why the walk stopped before covering the whole form, or <code>null</code> when it did. */
        public String truncated;

        /**
         * A form that was not read at all.
         *
         * @param reason why
         * @return the request, carrying no reference and the reason
         */
        public static Request unreadable(String reason)
        {
            Request request = new Request();
            request.unread = reason;
            return request;
        }
    }

    /** The plan for one form: what is fresh, what is already there, and what cannot be. */
    public static final class Plan
    {
        /** Kind to the fresh addresses a borrow would place. */
        public final Map<String, List<String>> candidates = new LinkedHashMap<>();

        /** Kind to the addresses the extension already holds. */
        public final Map<String, List<String>> alreadyAttached = new LinkedHashMap<>();

        /**
         * Addresses in {@link #candidates} whose attachment could not be read ({@code UNKNOWN}).
         * They are not proven fresh: an attempt that finds one already attached is reporting a
         * pre-existing object, not one this call added.
         */
        public final Set<String> unproven = new LinkedHashSet<>();

        /** Resolved resources that are not borrowed, each {@code fqn}, {@code kind}, {@code reason}. */
        public final List<Map<String, String>> notAdopted = new ArrayList<>();

        /** References no address follows from, each {@code kind}, {@code reference}, {@code reason}. */
        public final List<Map<String, String>> unresolved = new ArrayList<>();

        /** What the answer says about the form's own reading, when it did not happen. */
        public String unread;

        /** Why the walk stopped early, when it did. */
        public String truncated;

        /** The platform flavour the plan was made for. */
        public String flavour;

        /** The runtime version, as the platform spells it, or <code>null</code> when unread. */
        public String platform;

        /**
         * Whether the plan names a document journal, and so owes the answer the sentence about its
         * registered documents.
         *
         * @return <code>true</code> when a journal is among the resources
         */
        public boolean namesAJournal()
        {
            for (Map<String, List<String>> groups : List.of(candidates, alreadyAttached))
            {
                if (groups.containsKey(DOCUMENT_JOURNAL) && !groups.get(DOCUMENT_JOURNAL).isEmpty())
                {
                    return true;
                }
            }
            for (Map<String, String> row : notAdopted)
            {
                if (DOCUMENT_JOURNAL.equals(row.get("kind"))) //$NON-NLS-1$
                {
                    return true;
                }
            }
            return false;
        }
    }

    /** What the borrows did, grouped the way the answer writes them. */
    public static final class Outcome
    {
        /**
         * Kind to the resources this call placed. A candidate the plan proved absent ({@code ABSENT})
         * and the attempt finds already attached belongs here too: the form's own adopt attached it
         * in this call. An unproven candidate the attempt actually places belongs here as well; only
         * an unproven candidate the attempt finds already attached is reported under
         * {@link #alreadyBorrowed} instead.
         */
        public final Map<String, List<String>> added = new LinkedHashMap<>();

        /**
         * Kind to the resources the plan could not prove fresh ({@link Plan#unproven}) and the
         * attempt found already attached. They were in the extension before the call; the attempt
         * may only have settled a missing link, not added the object.
         */
        public final Map<String, List<String>> alreadyBorrowed = new LinkedHashMap<>();

        /** Resources the adopt service refused, each {@code fqn}, {@code kind}, {@code reason}. */
        public final List<Map<String, String>> notAdded = new ArrayList<>();
    }

    private FormResourceBorrow()
    {
    }

    /**
     * The canonical resource kind of a model class, or <code>null</code> when the class is no
     * resource a form carries.
     *
     * @param modelClassName the EMF class name, for example {@code CommonPicture}
     * @return the canonical kind, or <code>null</code>
     */
    public static String resourceKind(String modelClassName)
    {
        if (modelClassName == null || modelClassName.isEmpty())
        {
            return null;
        }
        String canonical = MetadataTypeCatalog.toEnglishSingular(modelClassName);
        String kind = canonical == null ? modelClassName : canonical;
        if (RESOURCE_KINDS.contains(kind))
        {
            return kind;
        }
        // A command of a catalogue is an instance of the child kind, which the catalogue of top
        // objects does not list; its own class name is the only name it has.
        return COMMAND.equals(kind) ? COMMAND : null;
    }

    /**
     * Whether the model itself introduces a kind only from platform 8.5.1.
     *
     * @param kind the canonical kind
     * @return <code>true</code> for the one such kind
     */
    public static boolean sinceEightFive(String kind)
    {
        return SINCE_EIGHT_FIVE.contains(kind);
    }

    /**
     * The plan for one request.
     * <p>
     * The order of the questions is the order the answer groups by: a resource the platform cannot
     * carry is never asked about its attachment, and a resource the extension already holds is not
     * a candidate. A kind the model has only from 8.5.1 is named
     * {@link #NOT_APPLICABLE} on an 8.3 project without asking the platform, because there is no
     * platform answer to get right there - the reference cannot exist on that platform.
     * </p>
     *
     * @param request what reading the form produced
     * @param state the live model; <code>null</code> is treated as an unreadable one
     * @param flavour the project's platform flavour
     * @param platform the runtime version as text, or <code>null</code>
     * @return the plan, never <code>null</code>
     */
    public static Plan plan(Request request, State state, Flavour flavour, String platform)
    {
        Plan plan = new Plan();
        plan.flavour = flavour == null ? Flavour.UNKNOWN.label() : flavour.label();
        plan.platform = platform;
        if (request == null)
        {
            plan.unread = "the form was not read, so it is unknown what it needs"; //$NON-NLS-1$
            return plan;
        }
        plan.unread = request.unread;
        plan.truncated = request.truncated;
        for (Unresolved unresolved : request.unresolved)
        {
            if (unresolved == null)
            {
                continue;
            }
            Map<String, String> row = new LinkedHashMap<>();
            row.put("kind", unresolved.kind); //$NON-NLS-1$
            row.put("reference", unresolved.reference); //$NON-NLS-1$
            row.put("reason", unresolved.reason); //$NON-NLS-1$
            plan.unresolved.add(row);
        }
        Flavour effective = flavour == null ? Flavour.UNKNOWN : flavour;
        for (Reference reference : request.references)
        {
            if (reference == null || reference.fqn == null || reference.fqn.isEmpty())
            {
                continue;
            }
            if (effective == Flavour.EIGHT_THREE && sinceEightFive(reference.kind))
            {
                plan.notAdopted.add(row(reference, NOT_APPLICABLE,
                    "the model has this kind only from platform 8.5.1, and the project runs on " //$NON-NLS-1$
                        + (platform == null ? "8.3" : platform) //$NON-NLS-1$
                        + "; nothing was attempted for it")); //$NON-NLS-1$
                continue;
            }
            Answer adoptable = state == null ? Answer.UNASKED : state.adoptable(reference.fqn, reference.kind);
            if (adoptable == Answer.NO)
            {
                plan.notAdopted.add(row(reference, NOT_ADOPTABLE,
                    "the platform does not let " + reference.kind //$NON-NLS-1$
                        + " into an extension on this project")); //$NON-NLS-1$
                continue;
            }
            BmExtensionHelper.Attachment attachment =
                state == null ? BmExtensionHelper.Attachment.UNKNOWN : state.attachmentOf(reference.fqn);
            if (attachment == BmExtensionHelper.Attachment.ATTACHED)
            {
                add(plan.alreadyAttached, reference.kind, reference.fqn);
            }
            else
            {
                // An address whose attachment could not be read (UNKNOWN) is not attached and not
                // proven fresh either. Attempting it is the only way to learn, and the plan keeps
                // it unproven so the outcome can report what the attempt found: a proven-fresh
                // candidate found attached after the form's own adopt was added by this call, while
                // an unproven one found already there was in the extension before the call and is
                // reported as already borrowed. A refusal carries the platform's own words into
                // notAdded.
                add(plan.candidates, reference.kind, reference.fqn);
                if (attachment != BmExtensionHelper.Attachment.ABSENT)
                {
                    plan.unproven.add(reference.fqn);
                }
            }
        }
        return plan;
    }

    /**
     * Places every fresh resource of the plan and records how each attempt ended.
     * <p>
     * The plan is the state before the call. A candidate the plan proved absent ({@code ABSENT})
     * that the attempt finds attached is an addition of this call: the form's own adoption may
     * have pulled it in during the same call. A candidate whose attachment was unknown was not
     * proven fresh, so if the attempt finds it already there the object was in the extension before
     * the call and belongs to {@link Outcome#alreadyBorrowed}, not to {@link Outcome#added}. The
     * plan's attached resources are already borrowed without an attempt.
     * </p>
     *
     * @param plan the plan {@link #plan} returned before the form was borrowed
     * @param attempt the borrow the form itself used
     * @return the outcome, never <code>null</code>
     */
    public static Outcome run(Plan plan, ChildBorrow.Attempt attempt)
    {
        Outcome outcome = new Outcome();
        if (plan == null)
        {
            return outcome;
        }
        for (Map.Entry<String, List<String>> group : plan.candidates.entrySet())
        {
            for (String fqn : group.getValue())
            {
                ChildBorrow.Attempted attempted = attempt == null ? null : attempt.borrow(fqn);
                if (attempted != null && attempted.placed && attempted.alreadyBorrowed
                    && plan.unproven.contains(fqn))
                {
                    add(outcome.alreadyBorrowed, group.getKey(), fqn);
                }
                else if (attempted != null && attempted.placed)
                {
                    add(outcome.added, group.getKey(), fqn);
                }
                else
                {
                    Map<String, String> row = new LinkedHashMap<>();
                    row.put("fqn", fqn); //$NON-NLS-1$
                    row.put("kind", group.getKey()); //$NON-NLS-1$
                    row.put("reason", REFUSED); //$NON-NLS-1$
                    row.put("why", attempted == null || attempted.error == null //$NON-NLS-1$
                        ? "borrow failed" : attempted.error); //$NON-NLS-1$
                    outcome.notAdded.add(row);
                }
            }
        }
        return outcome;
    }

    /**
     * Borrows a form and the resources it names, with the resource plan read before the form's own
     * borrow.
     * <p>
     * This is the one order both form-borrow entry points use. The preview and the borrow share
     * {@link #plan}, and a plan read after the form's adopt would already see the resources that
     * adopt pulled as attached. Read before it, those resources are fresh candidates, and the
     * outcome reports every one of them this call placed as added. What the plan found attached
     * before the call stays {@code alreadyBorrowed} in the answer, and so does an unproven candidate
     * the attempt finds already attached.
     * </p>
     *
     * @param operation the operation name
     * @param formFqn the form's address
     * @param before the resource plan, read before the form is borrowed
     * @param borrowForm the form's own borrow
     * @param refused builds the answer when the form's borrow did not succeed; never
     *        <code>null</code>
     * @param attempt borrows one planned resource
     * @param children the child walk, evaluated after the form's borrow, or <code>null</code>
     * @return the JSON answer
     */
    public static String borrow(String operation, String formFqn, Supplier<Plan> before,
        Supplier<BmExtensionHelper.BorrowResult> borrowForm,
        Function<BmExtensionHelper.BorrowResult, String> refused,
        ChildBorrow.Attempt attempt, Supplier<ChildBorrow.Outcome> children)
    {
        Plan plan = before == null ? null : before.get();
        BmExtensionHelper.BorrowResult root = borrowForm == null ? null : borrowForm.get();
        if (root == null || !root.ok)
        {
            return refused.apply(root);
        }
        ChildBorrow.Outcome childWalk = children == null ? null : children.get();
        return answer(operation, formFqn, root, plan, run(plan, attempt), childWalk);
    }

    /**
     * The resource half of an answer, as the one map both the preview and the borrow write.
     * <p>
     * {@code resources} holds the fresh addresses - the ones a borrow would place - so the preview
     * and the executed borrow name the same list. {@code added} holds what a borrow placed; a
     * plan-only answer carries it as an empty map rather than leaving the key out, so the block a
     * preview shows has the same shape as the block the write returns and a client reads one shape
     * for both. {@code alreadyBorrowed} holds what the plan found attached before the call and the
     * unproven candidates the attempt found already there. Everything the plan refuses, and every
     * reference it could not address, is beside them rather than left to be inferred from a shorter
     * list.
     * </p>
     *
     * @param plan the plan read before the call
     * @param outcome what the borrows did, or <code>null</code> for a plan-only answer
     * @return the fields the answer carries under {@code formResources}
     */
    public static Map<String, Object> summary(Plan plan, Outcome outcome)
    {
        Map<String, Object> summary = new LinkedHashMap<>();
        if (plan == null)
        {
            return summary;
        }
        summary.put("flavour", plan.flavour); //$NON-NLS-1$
        if (plan.platform != null)
        {
            summary.put("platform", plan.platform); //$NON-NLS-1$
        }
        summary.put("resources", plan.candidates); //$NON-NLS-1$
        // Present before the write too, and empty: an absent key would make the preview's block a
        // different shape from the borrow's, and a client that reads added would find nothing where
        // a borrow answers {}.
        summary.put("added", outcome == null ? new LinkedHashMap<>() : outcome.added); //$NON-NLS-1$
        // What the plan found attached before the call, plus unproven candidates the attempt found
        // already there. A proven-fresh candidate the form's adopt pulled is an addition of this
        // call, not a pre-existing one. Copy every list: merging the outcome into a shallow copy
        // would append to a list of the plan and counted would then count that address twice.
        Map<String, List<String>> already = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> group : plan.alreadyAttached.entrySet())
        {
            already.put(group.getKey(), new ArrayList<>(group.getValue()));
        }
        if (outcome != null)
        {
            for (Map.Entry<String, List<String>> group : outcome.alreadyBorrowed.entrySet())
            {
                already.computeIfAbsent(group.getKey(), key -> new ArrayList<>()).addAll(group.getValue());
            }
        }
        if (!already.isEmpty())
        {
            summary.put("alreadyBorrowed", already); //$NON-NLS-1$
        }
        if (!plan.notAdopted.isEmpty())
        {
            summary.put("notAdopted", plan.notAdopted); //$NON-NLS-1$
        }
        if (outcome != null && !outcome.notAdded.isEmpty())
        {
            summary.put("notAdded", outcome.notAdded); //$NON-NLS-1$
        }
        if (!plan.unresolved.isEmpty())
        {
            summary.put("unresolved", plan.unresolved); //$NON-NLS-1$
        }
        if (plan.unread != null)
        {
            summary.put("unread", plan.unread); //$NON-NLS-1$
        }
        if (plan.truncated != null)
        {
            summary.put("truncated", plan.truncated); //$NON-NLS-1$
        }
        if (plan.namesAJournal())
        {
            summary.put("journalNote", //$NON-NLS-1$
                "a document journal is borrowed as one object; its registered documents are a" //$NON-NLS-1$
                    + " reference of the journal and not a part of it, so they are not borrowed"); //$NON-NLS-1$
        }
        summary.put("counted", counted(plan, outcome)); //$NON-NLS-1$
        return summary;
    }

    /**
     * How the resources are counted, stated in the answer so the caller can compare the lists.
     * <p>
     * {@code resources} counts every adoptable resource the plan resolved, fresh or already
     * attached, so {@code added} and {@code alreadyBorrowed} are one partition of it: a resource is
     * in exactly one of the two, including an unproven candidate the attempt found already there.
     * A resource whose attempt failed is listed under {@code notAdded} and accounts for the
     * difference between that total and the two placed categories.
     * </p>
     *
     * @param plan the plan read before the call
     * @param outcome what the borrows did, or <code>null</code>
     * @return the counters
     */
    private static Map<String, Object> counted(Plan plan, Outcome outcome)
    {
        Map<String, Object> counted = new LinkedHashMap<>();
        int already = total(plan.alreadyAttached) + (outcome == null ? 0 : total(outcome.alreadyBorrowed));
        counted.put("resources", total(plan.candidates) + total(plan.alreadyAttached)); //$NON-NLS-1$
        counted.put("added", outcome == null ? 0 : total(outcome.added)); //$NON-NLS-1$
        counted.put("alreadyBorrowed", already); //$NON-NLS-1$
        counted.put("notAdopted", plan.notAdopted.size()); //$NON-NLS-1$
        counted.put("unresolved", plan.unresolved.size()); //$NON-NLS-1$
        return counted;
    }

    private static int total(Map<String, List<String>> groups)
    {
        int total = 0;
        for (List<String> group : groups.values())
        {
            total += group.size();
        }
        return total;
    }

    /**
     * The answer a form borrow returns.
     * <p>
     * The root borrow's own tags come first, so a caller that already reads them keeps reading
     * them. Beside them is {@code formResources} - the same map a preview of the same form carries,
     * plus what this call added. A form whose walk could not be read is not answered as a form
     * without resources: {@code unread} says the composition is unknown.
     * </p>
     *
     * @param operation the operation name
     * @param formFqn the form's address
     * @param root the form borrow, already successful
     * @param plan the resource plan
     * @param outcome what the resource borrows did, or <code>null</code>
     * @param children what the caller's own child walk found, or <code>null</code>
     * @return the JSON answer
     */
    public static String answer(String operation, String formFqn, BmExtensionHelper.BorrowResult root,
        Plan plan, Outcome outcome, ChildBorrow.Outcome children)
    {
        ToolResult result = ToolResult.success()
            .put("operation", operation) //$NON-NLS-1$
            .put("objectFqn", formFqn) //$NON-NLS-1$
            .put("message", root != null && root.alreadyBorrowed ? "already borrowed" : "borrowed"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (root != null && root.tags != null)
        {
            for (Map.Entry<String, Object> entry : root.tags.entrySet())
            {
                if (children == null || !"alreadyBorrowed".equals(entry.getKey())) //$NON-NLS-1$
                {
                    result.put(entry.getKey(), entry.getValue());
                }
            }
        }
        if (children != null)
        {
            if (!children.alreadyBorrowed.isEmpty())
            {
                result.put("alreadyBorrowed", children.alreadyBorrowed); //$NON-NLS-1$
            }
            if (!children.children.isEmpty())
            {
                result.put("children", children.children); //$NON-NLS-1$
            }
            result.put("skipped", children.skipped); //$NON-NLS-1$
            if (children.pulledByTypeUnverified != null)
            {
                result.put("pulledByTypeUnverified", children.pulledByTypeUnverified); //$NON-NLS-1$
            }
            else
            {
                result.put("pulledByType", //$NON-NLS-1$
                    children.pulledByType == null ? List.of() : children.pulledByType);
            }
        }
        result.put("formResources", summary(plan, outcome)); //$NON-NLS-1$
        return result.toJson();
    }

    private static Map<String, String> row(Reference reference, String reason, String why)
    {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("fqn", reference.fqn); //$NON-NLS-1$
        row.put("kind", reference.kind); //$NON-NLS-1$
        row.put("reason", reason); //$NON-NLS-1$
        row.put("why", why); //$NON-NLS-1$
        return row;
    }

    private static void add(Map<String, List<String>> groups, String kind, String fqn)
    {
        if (kind == null || kind.isEmpty() || fqn == null || fqn.isEmpty())
        {
            return;
        }
        List<String> group = groups.computeIfAbsent(kind, key -> new ArrayList<>());
        if (!group.contains(fqn))
        {
            group.add(fqn);
        }
    }
}
