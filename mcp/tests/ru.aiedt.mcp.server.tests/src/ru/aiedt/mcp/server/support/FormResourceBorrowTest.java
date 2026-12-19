/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The resource plan of a borrowed form: what is fresh, what is already there, what the platform
 * refuses and what the form names without an address.
 * <p>
 * No configuration project and no adopt service: the state is a map a test fills, and the borrow
 * is a lambda. What is asserted is the decision - the list the preview shows and the list the
 * borrow places are the same list, a second borrow places nothing, and a resource the platform
 * will not take is named rather than dropped.
 * </p>
 */
public class FormResourceBorrowTest
{
    private static final String FORM = "Catalog.Goods.Form.ItemForm"; //$NON-NLS-1$

    private static final String PICTURE = "CommonPicture.Logo"; //$NON-NLS-1$

    private static final String STYLE = "StyleItem.Accent"; //$NON-NLS-1$

    private static final String PALETTE = "PaletteColor.Brand"; //$NON-NLS-1$

    private static final String STORAGE = "SettingsStorage.FormsSettings"; //$NON-NLS-1$

    private static final String JOURNAL = "DocumentJournal.Sales"; //$NON-NLS-1$

    /** The live model, as this test tells it. */
    private static final class FakeState implements FormResourceBorrow.State
    {
        private final Map<String, BmExtensionHelper.Attachment> attachments = new LinkedHashMap<>();

        private final Map<String, FormResourceBorrow.Answer> adoptable = new LinkedHashMap<>();

        private final List<String> adoptabilityQuestions = new ArrayList<>();

        @Override
        public BmExtensionHelper.Attachment attachmentOf(String fqn)
        {
            return attachments.getOrDefault(fqn, BmExtensionHelper.Attachment.ABSENT);
        }

        @Override
        public FormResourceBorrow.Answer adoptable(String fqn, String kind)
        {
            adoptabilityQuestions.add(kind + ":" + fqn); //$NON-NLS-1$
            return adoptable.getOrDefault(fqn, FormResourceBorrow.Answer.UNASKED);
        }
    }

    private static FormResourceBorrow.Request request(String... addresses)
    {
        FormResourceBorrow.Request request = new FormResourceBorrow.Request();
        for (String address : addresses)
        {
            int dot = address.indexOf('.');
            String kind = address.substring(0, dot);
            request.references.add(new FormResourceBorrow.Reference(kind, address));
        }
        return request;
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private static Set<String> flatten(JsonObject groups)
    {
        Set<String> names = new LinkedHashSet<>();
        if (groups == null)
        {
            return names;
        }
        for (Map.Entry<String, JsonElement> group : groups.entrySet())
        {
            for (JsonElement element : group.getValue().getAsJsonArray())
            {
                names.add(element.getAsString());
            }
        }
        return names;
    }

    private static Set<String> flatten(Map<String, List<String>> groups)
    {
        Set<String> names = new LinkedHashSet<>();
        for (List<String> group : groups.values())
        {
            names.addAll(group);
        }
        return names;
    }

    private static List<String> reasons(JsonObject answer, String field, String key)
    {
        List<String> found = new ArrayList<>();
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertNotNull(answer.toString(), resources);
        if (!resources.has(field))
        {
            return found;
        }
        for (JsonElement element : resources.getAsJsonArray(field))
        {
            found.add(element.getAsJsonObject().get(key).getAsString());
        }
        return found;
    }

    /**
     * The counters agree with the lists and with each other: what was added and what was already
     * borrowed are one partition of the resources the plan counted, and the resource counter is the
     * number of distinct addresses in the resources and alreadyBorrowed lists together.
     */
    private static void assertCounts(JsonObject resources, int total, int added, int alreadyBorrowed)
    {
        JsonObject counted = resources.getAsJsonObject("counted"); //$NON-NLS-1$
        int countedResources = counted.get("resources").getAsInt();
        int countedAdded = counted.get("added").getAsInt();
        int countedAlreadyBorrowed = counted.get("alreadyBorrowed").getAsInt();
        Set<String> resourceNames = flatten(resources.getAsJsonObject("resources")); //$NON-NLS-1$
        Set<String> addedNames = flatten(resources.getAsJsonObject("added")); //$NON-NLS-1$
        Set<String> alreadyNames = resources.has("alreadyBorrowed") //$NON-NLS-1$
            ? flatten(resources.getAsJsonObject("alreadyBorrowed")) : new LinkedHashSet<>(); //$NON-NLS-1$
        Set<String> distinct = new LinkedHashSet<>(resourceNames);
        distinct.addAll(alreadyNames);

        assertEquals("counted.resources equals the distinct addresses of resources and alreadyBorrowed", //$NON-NLS-1$
            distinct.size(), countedResources);
        assertEquals("counted.added equals the added list", addedNames.size(), countedAdded); //$NON-NLS-1$
        assertEquals("counted.alreadyBorrowed equals the alreadyBorrowed list", //$NON-NLS-1$
            alreadyNames.size(), countedAlreadyBorrowed);
        assertTrue("added and alreadyBorrowed do not share an address", //$NON-NLS-1$
            Collections.disjoint(addedNames, alreadyNames));
        assertTrue("added names come from the planned resources", //$NON-NLS-1$
            distinct.containsAll(addedNames));
        assertEquals("counted.resources", total, countedResources); //$NON-NLS-1$
        assertEquals("counted.added", added, countedAdded); //$NON-NLS-1$
        assertEquals("counted.alreadyBorrowed", alreadyBorrowed, countedAlreadyBorrowed); //$NON-NLS-1$
        assertEquals("every counted resource is either added or already borrowed",
            total, added + alreadyBorrowed); //$NON-NLS-1$
        assertEquals("the two lists cover the distinct addresses", //$NON-NLS-1$
            distinct.size(), addedNames.size() + alreadyNames.size());
    }

    /** The plan's fresh list and the borrow's added list are the same list, counted once. */
    @Test
    public void thePreviewListsExactlyWhatTheBorrowAdds()
    {
        FormResourceBorrow.Request request = request(PICTURE, STYLE, JOURNAL);
        FakeState state = new FakeState();

        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan,
            fqn -> ChildBorrow.Attempted.placed());

        assertEquals(Set.of(PICTURE, STYLE, JOURNAL), flatten(plan.candidates));
        assertEquals(flatten(plan.candidates), flatten(outcome.added));

        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(flatten(plan.candidates), flatten(resources.getAsJsonObject("resources"))); //$NON-NLS-1$
        assertEquals(flatten(outcome.added), flatten(resources.getAsJsonObject("added"))); //$NON-NLS-1$
        assertCounts(resources, 3, 3, 0);
    }

    /** A second borrow finds everything attached and places nothing. */
    @Test
    public void aSecondBorrowAddsNothing()
    {
        FormResourceBorrow.Request request = request(PICTURE, STYLE, PALETTE);
        FakeState state = new FakeState();
        for (String address : List.of(PICTURE, STYLE, PALETTE))
        {
            state.attachments.put(address, BmExtensionHelper.Attachment.ATTACHED);
        }

        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan, fqn -> {
            fail("a resource already in the extension must not be borrowed again: " + fqn); //$NON-NLS-1$
            return ChildBorrow.Attempted.placed();
        });

        assertTrue(plan.candidates.isEmpty());
        assertEquals(Set.of(PICTURE, STYLE, PALETTE), flatten(plan.alreadyAttached));
        assertTrue(outcome.added.isEmpty());

        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE, STYLE, PALETTE),
            flatten(resources.getAsJsonObject("alreadyBorrowed"))); //$NON-NLS-1$
        assertTrue("nothing was added, and the answer says so with an empty list rather than by " //$NON-NLS-1$
            + "omitting the field: " + answer, //$NON-NLS-1$
            resources.getAsJsonObject("added").entrySet().isEmpty()); //$NON-NLS-1$
        assertCounts(resources, 3, 0, 3);
    }

    /**
     * A form borrow pulls some of the resources it names into the extension by itself. The plan is
     * read before that borrow, so those resources are fresh candidates of the plan; the separate
     * pass finds them already attached and the answer reports them as added - the call attached
     * them - never as already borrowed.
     */
    @Test
    public void resourcesTheFormPullsInAreAddedNotAlreadyBorrowed()
    {
        FormResourceBorrow.Request request = request(PICTURE, STYLE);
        FakeState state = new FakeState();
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE, STYLE), flatten(plan.candidates));

        // Adoption of the form attaches the resources it names before the separate pass runs.
        state.attachments.put(PICTURE, BmExtensionHelper.Attachment.ATTACHED);
        state.attachments.put(STYLE, BmExtensionHelper.Attachment.ATTACHED);
        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan,
            fqn -> ChildBorrow.Attempted.alreadyThere());

        assertEquals(Set.of(PICTURE, STYLE), flatten(outcome.added));
        JsonObject answer = json(FormResourceBorrow.answer("borrow_object", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE, STYLE), flatten(resources.getAsJsonObject("added"))); //$NON-NLS-1$
        assertFalse("the form's own pull must not be reported as already borrowed", //$NON-NLS-1$
            resources.has("alreadyBorrowed")); //$NON-NLS-1$
        assertCounts(resources, 2, 2, 0);
    }

    /**
     * A candidate whose attachment could not be read is not proven fresh. If the attempt finds it
     * already attached, the object was in the extension before the call - the attempt may only have
     * settled its link - so it is already borrowed, not added.
     */
    @Test
    public void anUnprovenCandidateFoundAttachedIsAlreadyBorrowedNotAdded()
    {
        FormResourceBorrow.Request request = request(PICTURE);
        FakeState state = new FakeState();
        state.attachments.put(PICTURE, BmExtensionHelper.Attachment.UNKNOWN);
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE), flatten(plan.candidates));

        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan,
            fqn -> ChildBorrow.Attempted.alreadyThere());

        JsonObject answer = json(FormResourceBorrow.answer("borrow_object", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertTrue("an unproven candidate found attached is not an addition: " + answer, //$NON-NLS-1$
            resources.getAsJsonObject("added").entrySet().isEmpty()); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE), flatten(resources.getAsJsonObject("alreadyBorrowed"))); //$NON-NLS-1$
        assertCounts(resources, 1, 0, 1);
    }

    /**
     * An unproven candidate the attempt actually places is an addition of this call and stays in
     * added; only one the attempt finds already attached goes to alreadyBorrowed.
     */
    @Test
    public void anUnprovenCandidateTheAttemptPlacesIsAdded()
    {
        FormResourceBorrow.Request request = request(PICTURE);
        FakeState state = new FakeState();
        state.attachments.put(PICTURE, BmExtensionHelper.Attachment.UNKNOWN);
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$

        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan,
            fqn -> ChildBorrow.Attempted.placed());

        JsonObject answer = json(FormResourceBorrow.answer("borrow_object", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE), flatten(resources.getAsJsonObject("added"))); //$NON-NLS-1$
        assertFalse(resources.has("alreadyBorrowed")); //$NON-NLS-1$
        assertCounts(resources, 1, 1, 0);
    }

    /**
     * An attached resource and an unproven candidate of the same kind: merging the outcome into the
     * answer must not write the candidate into the plan, or counted counts one address twice.
     */
    @Test
    public void anAttachedAndAnUnprovenResourceOfOneKindStayTwoInTheCounters()
    {
        String banner = "CommonPicture.Banner"; //$NON-NLS-1$
        FormResourceBorrow.Request request = request(PICTURE, banner);
        FakeState state = new FakeState();
        state.attachments.put(PICTURE, BmExtensionHelper.Attachment.ATTACHED);
        state.attachments.put(banner, BmExtensionHelper.Attachment.UNKNOWN);
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE), flatten(plan.alreadyAttached));
        assertEquals(Set.of(banner), flatten(plan.candidates));

        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan,
            fqn -> ChildBorrow.Attempted.alreadyThere());
        JsonObject answer = json(FormResourceBorrow.answer("borrow_object", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$

        assertEquals(Set.of(PICTURE, banner),
            flatten(resources.getAsJsonObject("alreadyBorrowed"))); //$NON-NLS-1$
        assertTrue(resources.getAsJsonObject("added").entrySet().isEmpty()); //$NON-NLS-1$
        assertEquals("summary must not add the candidate to the plan", Set.of(PICTURE), //$NON-NLS-1$
            flatten(plan.alreadyAttached));
        assertEquals(Set.of(banner), flatten(plan.candidates));
        assertCounts(resources, 2, 0, 2);
    }

    /**
     * A resource attached before the call stays in alreadyBorrowed, while the resources this call
     * places are added. The counters agree with both lists and cover every resolved resource.
     */
    @Test
    public void earlierResourcesStayAlreadyBorrowedAndNewOnesAreAdded()
    {
        FormResourceBorrow.Request request = request(PICTURE, STYLE, JOURNAL);
        FakeState state = new FakeState();
        state.attachments.put(PICTURE, BmExtensionHelper.Attachment.ATTACHED);
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        assertEquals(Set.of(STYLE, JOURNAL), flatten(plan.candidates));
        assertEquals(Set.of(PICTURE), flatten(plan.alreadyAttached));

        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan, fqn -> {
            state.attachments.put(fqn, BmExtensionHelper.Attachment.ATTACHED);
            return ChildBorrow.Attempted.placed();
        });
        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(Set.of(STYLE, JOURNAL), flatten(resources.getAsJsonObject("added"))); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE),
            flatten(resources.getAsJsonObject("alreadyBorrowed"))); //$NON-NLS-1$
        assertCounts(resources, 3, 2, 1);
    }

    /**
     * The borrow_object entry point reads the resource plan before the form's own borrow. The
     * form's adopt pulls the resources in itself; the answer reports them as added.
     */
    @Test
    public void borrowObjectPlansBeforeTheFormAdoptAndReportsPulledResourcesAsAdded()
    {
        FormResourceBorrow.Request request = request(PICTURE, STYLE);
        FakeState state = new FakeState();
        String answer = FormResourceBorrow.borrow("borrow_object", FORM, //$NON-NLS-1$
            () -> FormResourceBorrow.plan(request, state,
                FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"), //$NON-NLS-1$
            () -> {
                // Adopting the form attaches the resources it names.
                state.attachments.put(PICTURE, BmExtensionHelper.Attachment.ATTACHED);
                state.attachments.put(STYLE, BmExtensionHelper.Attachment.ATTACHED);
                return borrowed();
            },
            root -> {
                fail("the form borrow succeeds"); //$NON-NLS-1$
                return ""; //$NON-NLS-1$
            },
            fqn -> ChildBorrow.Attempted.alreadyThere(),
            null);

        JsonObject resources = json(answer).getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE, STYLE), flatten(resources.getAsJsonObject("added"))); //$NON-NLS-1$
        assertFalse(resources.has("alreadyBorrowed")); //$NON-NLS-1$
        assertCounts(resources, 2, 2, 0);
    }

    /**
     * The borrow_form_resources entry point reads the plan before the form's borrow too: what was
     * attached earlier stays alreadyBorrowed, and what this call attaches is added.
     */
    @Test
    public void borrowFormResourcesPlansBeforeTheFormBorrowAndKeepsEarlierAndNewApart()
    {
        FormResourceBorrow.Request request = request(PICTURE, STYLE);
        FakeState state = new FakeState();
        state.attachments.put(PICTURE, BmExtensionHelper.Attachment.ATTACHED);
        String answer = FormResourceBorrow.borrow("borrow_form_resources", FORM, //$NON-NLS-1$
            () -> FormResourceBorrow.plan(request, state,
                FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"), //$NON-NLS-1$
            () -> {
                // Borrowing the form attaches the one new resource it names.
                state.attachments.put(STYLE, BmExtensionHelper.Attachment.ATTACHED);
                return borrowed();
            },
            root -> {
                fail("the form borrow succeeds"); //$NON-NLS-1$
                return ""; //$NON-NLS-1$
            },
            fqn -> ChildBorrow.Attempted.alreadyThere(),
            null);

        JsonObject resources = json(answer).getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(Set.of(STYLE), flatten(resources.getAsJsonObject("added"))); //$NON-NLS-1$
        assertEquals(Set.of(PICTURE), flatten(resources.getAsJsonObject("alreadyBorrowed"))); //$NON-NLS-1$
        assertCounts(resources, 2, 1, 1);
    }

    /**
     * A form borrow that failed returns the refusal answer and borrows neither a resource nor a
     * child; the read-only plan does not change that.
     */
    @Test
    public void aRefusedFormBorrowReturnsItsAnswerAndBorrowsNoResource()
    {
        FormResourceBorrow.Request request = request(PICTURE);
        FakeState state = new FakeState();
        BmExtensionHelper.BorrowResult root = new BmExtensionHelper.BorrowResult();
        root.ok = false;
        root.error = "the form is on support"; //$NON-NLS-1$
        boolean[] childrenAsked = new boolean[1];
        String answer = FormResourceBorrow.borrow("borrow_object", FORM, //$NON-NLS-1$
            () -> FormResourceBorrow.plan(request, state,
                FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"), //$NON-NLS-1$
            () -> root,
            refused -> "refused: " + (refused == null ? "null" : refused.error), //$NON-NLS-1$ //$NON-NLS-2$
            fqn -> {
                fail("a refused form borrow must not borrow a resource: " + fqn); //$NON-NLS-1$
                return ChildBorrow.Attempted.placed();
            },
            () -> {
                childrenAsked[0] = true;
                return new ChildBorrow.Outcome();
            });

        assertEquals("refused: the form is on support", answer); //$NON-NLS-1$
        assertFalse("a refused form borrow must not walk its children", childrenAsked[0]); //$NON-NLS-1$
    }

    /**
     * A palette colour is a kind the model has only from 8.5.1. On an 8.3 project it is named as
     * not applicable, with the platform that decided it, and the platform is not even asked.
     */
    @Test
    public void aKindThatExistsOnlyFromEightFiveIsNamedOnEightThree()
    {
        FormResourceBorrow.Request request = request(PALETTE);
        FakeState state = new FakeState();

        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_THREE, "8.3.27"); //$NON-NLS-1$

        assertTrue(plan.candidates.toString(), plan.candidates.isEmpty());
        assertEquals(1, plan.notAdopted.size());
        assertEquals(FormResourceBorrow.NOT_APPLICABLE, plan.notAdopted.get(0).get("reason")); //$NON-NLS-1$
        assertTrue(plan.notAdopted.get(0).get("why"), //$NON-NLS-1$
            plan.notAdopted.get(0).get("why").contains("8.3.27")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the platform was asked about a kind it cannot have", //$NON-NLS-1$
            state.adoptabilityQuestions.isEmpty());

        FormResourceBorrow.Plan modern = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        assertEquals(Set.of(PALETTE), flatten(modern.candidates));
    }

    /** A resource the platform refuses is named with the platform's refusal and never attempted. */
    @Test
    public void aResourceThePlatformRefusesIsNamedAndNotAttempted()
    {
        FormResourceBorrow.Request request = request(STORAGE);
        FakeState state = new FakeState();
        state.adoptable.put(STORAGE, FormResourceBorrow.Answer.NO);

        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan, fqn -> {
            fail("a resource the platform refuses must not be handed to the adopt service: " + fqn); //$NON-NLS-1$
            return ChildBorrow.Attempted.placed();
        });

        assertTrue(plan.candidates.isEmpty());
        assertEquals(FormResourceBorrow.NOT_ADOPTABLE, plan.notAdopted.get(0).get("reason")); //$NON-NLS-1$
        assertTrue(outcome.added.isEmpty());
        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        assertEquals(List.of(FormResourceBorrow.NOT_ADOPTABLE),
            reasons(answer, "notAdopted", "reason")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A reference the form names without an address is in the answer, and the plan is one short. */
    @Test
    public void anUnresolvedReferenceIsInTheAnswer()
    {
        FormResourceBorrow.Request request = request(PICTURE);
        request.unresolved.add(new FormResourceBorrow.Unresolved(FormResourceBorrow.COMMON_PICTURE,
            "(unnamed)", "the reference does not resolve")); //$NON-NLS-1$ //$NON-NLS-2$
        FakeState state = new FakeState();

        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, state,
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$
        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, null, null));

        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(1, resources.getAsJsonArray("unresolved").size()); //$NON-NLS-1$
        assertEquals("the reference does not resolve", //$NON-NLS-1$
            resources.getAsJsonArray("unresolved").get(0).getAsJsonObject().get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Set.of(PICTURE), flatten(resources.getAsJsonObject("resources"))); //$NON-NLS-1$
    }

    /** A form nothing could be read from is not a form without resources. */
    @Test
    public void aFormThatWasNotReadSaysSo()
    {
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(
            FormResourceBorrow.Request.unreadable("the base form was not read"), //$NON-NLS-1$
            new FakeState(), FormResourceBorrow.Flavour.UNKNOWN, null);

        assertNotNull(plan.unread);
        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, null, null));

        assertTrue(answer.getAsJsonObject("formResources").has("unread")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A journal is borrowed as one object, and the answer says its documents are not. */
    @Test
    public void aJournalIsOneObjectAndTheAnswerSaysWhy()
    {
        FormResourceBorrow.Request request = request(JOURNAL);
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, new FakeState(),
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$

        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, FormResourceBorrow.run(plan, fqn -> ChildBorrow.Attempted.placed()), null));

        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertEquals(1, resources.getAsJsonObject("added").getAsJsonArray("DocumentJournal").size()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(resources.get("journalNote").getAsString(), //$NON-NLS-1$
            resources.get("journalNote").getAsString().contains("registered documents")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A borrow the adopt service refused is named with its own words and is not an addition. */
    @Test
    public void aRefusedBorrowIsNamedAndIsNotAnAddition()
    {
        FormResourceBorrow.Request request = request(PICTURE);
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, new FakeState(),
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$

        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan,
            fqn -> ChildBorrow.Attempted.failed("the object is on support and cannot be borrowed")); //$NON-NLS-1$

        assertTrue(outcome.added.isEmpty());
        assertEquals(FormResourceBorrow.REFUSED, outcome.notAdded.get(0).get("reason")); //$NON-NLS-1$
        assertEquals("the object is on support and cannot be borrowed", //$NON-NLS-1$
            outcome.notAdded.get(0).get("why")); //$NON-NLS-1$
        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        assertEquals(List.of("the object is on support and cannot be borrowed"), //$NON-NLS-1$
            reasons(answer, "notAdded", "why")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, answer.getAsJsonObject("formResources") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject("counted").get("added").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The plan is the state before the call. A candidate the attempt finds already attached was not
     * attached when the plan was read, so the call is what put it there: it is added, not already
     * borrowed.
     */
    @Test
    public void aFreshCandidateTheAttemptFindsAlreadyThereIsAddedByThisCall()
    {
        FormResourceBorrow.Request request = request(PICTURE);
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, new FakeState(),
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$

        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan,
            fqn -> ChildBorrow.Attempted.alreadyThere());

        assertEquals(Set.of(PICTURE), flatten(outcome.added));
        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        JsonObject resources = answer.getAsJsonObject("formResources"); //$NON-NLS-1$
        assertFalse(resources.has("alreadyBorrowed")); //$NON-NLS-1$
        assertCounts(resources, 1, 1, 0);
    }

    private static BmExtensionHelper.BorrowResult borrowed()
    {
        BmExtensionHelper.BorrowResult root = new BmExtensionHelper.BorrowResult();
        root.ok = true;
        return root;
    }
}
