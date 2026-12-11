/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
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
        assertEquals(3, resources.getAsJsonObject("counted").get("resources").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, resources.getAsJsonObject("counted").get("added").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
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
        assertTrue(outcome.alreadyBorrowed.isEmpty());

        JsonObject answer = json(FormResourceBorrow.answer("borrow_form_resources", FORM, borrowed(), //$NON-NLS-1$
            plan, outcome, null));
        assertEquals(Set.of(PICTURE, STYLE, PALETTE),
            flatten(answer.getAsJsonObject("formResources").getAsJsonObject("alreadyBorrowed"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("nothing was added, and the answer says so with an empty list rather than by " //$NON-NLS-1$
            + "omitting the field: " + answer, //$NON-NLS-1$
            answer.getAsJsonObject("formResources").getAsJsonObject("added").entrySet().isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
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

    /** An address that is already there is reported as such even when the plan counted it fresh. */
    @Test
    public void aFreshCandidateTheAdoptFindsAlreadyThereIsReportedApart()
    {
        FormResourceBorrow.Request request = request(PICTURE);
        FormResourceBorrow.Plan plan = FormResourceBorrow.plan(request, new FakeState(),
            FormResourceBorrow.Flavour.EIGHT_FIVE, "8.5.1"); //$NON-NLS-1$

        FormResourceBorrow.Outcome outcome = FormResourceBorrow.run(plan,
            fqn -> ChildBorrow.Attempted.alreadyThere());

        assertTrue(outcome.added.isEmpty());
        assertEquals(Set.of(PICTURE), flatten(outcome.alreadyBorrowed));
    }

    private static BmExtensionHelper.BorrowResult borrowed()
    {
        BmExtensionHelper.BorrowResult root = new BmExtensionHelper.BorrowResult();
        root.ok = true;
        return root;
    }
}
