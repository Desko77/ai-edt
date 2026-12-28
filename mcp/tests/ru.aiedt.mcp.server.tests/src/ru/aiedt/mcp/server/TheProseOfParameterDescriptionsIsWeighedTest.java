/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.After;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What the parameter descriptions alone weigh in {@code tools/list}, per tool and in total.
 * <p>
 * The sibling budget weighs each tool entry whole - names, types, required, the tool's own
 * description and the prose of its parameters together. That total is the right thing to hold
 * against creep, and the wrong thing to measure a cut by: the prose is the only part a cut may
 * touch, and a tool entry that grew a parameter while losing a sentence reads as unchanged.
 * </p>
 * <p>
 * Measured 12.09 on a running server: the descriptions of parameters are the largest single part of
 * the document, and they sit in the middle of the length distribution rather than in a few long
 * ones. Moving the longest into per-operation help reaches a fraction of them; the rest is a
 * revision of several hundred sentences. Which of those is worth doing is a decision, and this
 * exists so the decision is taken against a number and its effect can be seen afterwards.
 * </p>
 * <p>
 * A number here only ever goes down. Raising one is a decision with its reason in the commit that
 * does it.
 * </p>
 */
public class TheProseOfParameterDescriptionsIsWeighedTest
{
    /**
     * Not zero: a sentence is rewritten for clarity all the time, and a check that fires on a
     * rewrite is a check somebody switches off.
     */
    private static final int HEADROOM = 400;

    private LiveServer server;

    @After
    public void stopTheServer()
    {
        if (server != null)
        {
            server.close();
        }
    }

    @Test
    public void noToolsParameterProseIsHeavierThanItWas() throws IOException
    {
        Map<String, Integer> prose = weighProse();
        assertFalse("tools/list answered with no tools at all", prose.isEmpty());

        List<String> grown = new ArrayList<>();
        int document = 0;
        for (Map.Entry<String, Integer> entry : prose.entrySet())
        {
            document += entry.getValue().intValue();
            Integer budget = PROSE.get(entry.getKey());
            if (budget == null)
            {
                grown.add(entry.getKey() + " is not weighed yet (" + entry.getValue()
                    + " bytes of parameter prose) - add it");
            }
            else if (entry.getValue().intValue() > budget.intValue() + HEADROOM)
            {
                grown.add(entry.getKey() + " grew to " + entry.getValue() + " bytes of parameter "
                    + "prose, past " + budget + " + " + HEADROOM);
            }
        }
        assertTrue(String.join("\n", grown), grown.isEmpty());
        assertTrue("the parameter descriptions weigh " + document + " bytes, past "
            + DOCUMENT_PROSE + "; per tool: " + prose, document <= DOCUMENT_PROSE);
    }

    @Test
    public void theProseIsAMeasurablePartOfTheDocument()
    {
        // Without this the test above could pass over a measurement that had quietly become zero -
        // a schema shape this stopped recognising reads exactly like prose that went away.
        int weighed = 0;
        for (Integer bytes : PROSE.values())
        {
            weighed += bytes.intValue();
        }
        assertTrue("the recorded prose adds up to " + weighed + " bytes, which is too little to "
            + "be the parameter descriptions of " + PROSE.size() + " tools", weighed > 50000);
    }

    /** Every {@code description} inside a schema's properties, however deeply nested. */
    private static int proseOf(JsonElement element)
    {
        int bytes = 0;
        if (element.isJsonObject())
        {
            JsonObject object = element.getAsJsonObject();
            for (Map.Entry<String, JsonElement> member : object.entrySet())
            {
                if ("description".equals(member.getKey()) && member.getValue().isJsonPrimitive())
                {
                    bytes += member.getValue().getAsString().getBytes(StandardCharsets.UTF_8).length;
                }
                else
                {
                    bytes += proseOf(member.getValue());
                }
            }
        }
        else if (element.isJsonArray())
        {
            for (JsonElement each : element.getAsJsonArray())
            {
                bytes += proseOf(each);
            }
        }
        return bytes;
    }

    private Map<String, Integer> weighProse() throws IOException
    {
        Map<String, Integer> weights = new TreeMap<>();
        for (JsonElement element : askForTools())
        {
            JsonObject tool = element.getAsJsonObject();
            // The schema only. A tool's own description is prose too, and it is not what a cut of
            // parameter documentation touches - counting it here would move this number for a
            // reason the number is not about.
            JsonElement schema = tool.get("inputSchema");
            weights.put(tool.get("name").getAsString(),
                Integer.valueOf(schema == null ? 0 : proseOf(schema)));
        }
        return weights;
    }

    private JsonArray askForTools() throws IOException
    {
        if (server == null)
        {
            server = LiveServer.start();
        }
        Map<String, String> headers = LiveServer.headers(
            "Content-Type", "application/json",
            "Accept", "application/json",
            "Authorization", server.bearer());
        LiveServer.Response answer = server.request("POST", "/mcp", headers,
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        JsonObject document = JsonParser.parseString(answer.body).getAsJsonObject();
        return document.getAsJsonObject("result").getAsJsonArray("tools");
    }

    /**
     * What each advertised tool's parameter descriptions weighed when this was written, in UTF-8
     * bytes. Filled from the failure of the first run rather than estimated.
     * <p>
     * Raised for edit_metadata from 12715 by 538 for two arguments whose values were already read
     * but never advertised: commandParameterType, which the string setter accepted and the .mdo
     * never received (measured on the stand 12.09), and dataObjectName, which the root dataset
     * accepted and dropped the same way. An argument a strict client cannot see is a promise the
     * tool cannot keep.
     * </p>
     * <p>
     * Raised again by 477 for the three arguments of a conditional appearance the alias read
     * without advertising: conditionType, conditionValue and appearance. The alias and the workshop
     * read the same call, and a client building from the facade's schema could name none of them.
     * </p>
     * <p>
     * And by 543 for naming the appearance's field in the workshop's own schema - the one argument
     * the workshop read from the very beginning without telling the strict client it existed.
     * </p>
     * <p>
     * Raised for infobase_admin by 527 for statusOnly: a caller asking whether an update is still
     * going had no way to ask - a call without a runKey starts one (measured on the stand 15.09).
     * The read is advertised on both surfaces the update is launched through, or the run is
     * visible and the way to look at it is not.
     * </p>
     * <p>
     * And by 202 for naming the update_database read in the standalone schema too - the two
     * surfaces describe the same tool, and a client that can see one must see the other.
     * </p>
     * <p>
     * And by 606 for waitForEndpoint across the four launch surfaces: a process that exists is
     * not an opened processor that answers, and the wait is the only way to tell them apart - the
     * measure the release itself runs with an MCP Toolkit.
     * </p>
     * <p>
     * And by 86 for refreshWorkspace on the facade: a file written outside this server - a file
     * tool, git checkout, a pull - is invisible to the model the update state is read from, and
     * without the argument a caller who knows every change went through this server has no way to
     * skip the walk.
     * </p>
     * <p>
     * And by 544 on infobase_admin and 532 on launch_debugger for runMode and clientType across
     * the four launch schemas: a configuration on ordinary forms starts under the thick client in
     * the ordinary run mode, and the one mode the platform reads is the last one on the command
     * line, so the caller names the mode and the client and the launch puts them where they are
     * read. A client that cannot see the two arguments starts the managed client every time.
     * </p>
     * <p>
     * And by 463 on infobase_admin for connectionString and makeDefault, and for name, which is
     * declared once and names every operation that reads it: a caller registering an existing
     * server infobase has no way to name the server and the infobase without the string, and no
     * way to say whether the new application becomes the project's default without the flag.
     * Their rules live in the operation help.
     * </p>
     * <p>
     * And by 458 on edit_metadata for addressingRegister, addressingAttributes,
     * mainAddressingAttribute and currentPerformer: set_task_addressing writes the addressing
     * register, the addressing attributes, the main one and the current performer of a Task,
     * and a caller names each by its own argument.
     * And by 945 on infobase_admin for the two snapshot operations: path says which .dt a dump
     * writes and which one a load reads, backupTo names where the load's backup of the current
     * contents goes, and timeoutSeconds, runKey and cancel are described for both - a run answered
     * as Pending is waited on, looked at and stopped through the same three arguments the update
     * takes.
     * </p>
     */
    private static final Map<String, Integer> PROSE = new HashMap<>();
    static
    {
        // Raised from 13730 for the route map and task addressing operations, and for
        // reportAffectedSettings: the facade names the removal operations, workshop and its own,
        // that list settings still pointing at what was removed (measured 29.09: 14772).
        // Remeasured on 3a26dfc9: 11618 bytes (was 11386, +232) for the rename preview and nested
        // child address descriptions (objectFqn, confirm). Remeasured on the merged tree
        // 7956ec3a: 11738 bytes, +120 for auto_borrow's sentence. After compacting the catalogue
        // prose on 0a0e48b1: 11559 bytes (-179).
        PROSE.put("edit_metadata", Integer.valueOf(11559));
        // git: operation, projectName and the log's limit are the whole surface a client builds
        // the call from - the repository answers the rest. Grown to 875 for the commit's five
        // arguments (paths by name - there is no add-all - the message, and the author pair a
        // repository without its own configuration needs) and the checkout's two (the branch,
        // and whether to create it).
        // Grown to 1553 for filePath, fromRef, toRef, granularity and dryRun: a caller names the
        // file, the two revisions, whether the cut is by line or by method, and whether revert
        // only previews (measured 29.09: 1553).
        // 1854 for the line endings revert_file names, the editor note on dryRun and the file limit
        // of show_file_changes, and 143 more for pointId of restore_merge_point.
        // 2085 measured 06.10: pointId names delete_merge_restore_point beside the restore.
        // Remeasured on the merged sprint/1.5 tree at 763b2775: 1809 bytes (was 1804).
        PROSE.put("git", Integer.valueOf(1809));
        // cluster_admin: one sentence per argument of six operations - the tree the read answers,
        // the two places a create hangs a cluster, the move's model check and collection rule, and
        // the dry run that still passes the write door (measured 30.09: 1590).
        PROSE.put("cluster_admin", Integer.valueOf(1442));
        // tag_admin: one sentence per argument of five operations - the create, update and delete
        // of a tag, the assignment batch and its removal, the dry run that still passes the write
        // door (measured 08.10: 1587).
        PROSE.put("tag_admin", Integer.valueOf(1462));
        // Grown to 3747: the intent sentence says a changing run records a restore point first.
        // Cut from 3747 by the tools/list prose pass: the rules behind the modes stay in
        // help=parameters, and the merge conditions stay in the intent sentence. Measured 31.10: 3552.
        PROSE.put("compare_three_way", Integer.valueOf(3552));
        // Raised from 5445 by 52: detect_query_anti_patterns names methodName, one sentence.
        // The combination rules (what walks, what is refused) moved to operation help.
        // compare_configurations: mode says that the answer's failed and failedCount name what the
        // comparison could not read, and projectName that mode=files takes the path of the first
        // export; the intent sentence names the merge restore point.
        // Lowered from 6079 to 5823 by the prose cut: schema sentences that repeated the help
        // rules left the record. Measured 01.11: 5823.
        // Raised from 5823 to 5837: moduleFqn names each operation's own scope values again -
        // dependency_graph takes scope=module only, detect_query_anti_patterns also method,
        // which dependency_graph refuses. Measured 01.11: 5837.
        PROSE.put("insights", Integer.valueOf(5837));
        // Raised from 4249 to 4761 for the value type qualifiers of a schema parameter and for its
        // use, valueListAllowed and denyIncompleteValues: add_parameter and set_parameter write
        // them, and a client that builds its call from the schema has to see them there.
        PROSE.put("dcs_workshop", Integer.valueOf(4484));
        // Cut from 4985 (measured 5108) by the same pass: the mode list, the source rules and the
        // protection sentence lost their repetition, not their conditions. Measured 31.10: 4288.
        // Raised from 4288 to 4884 for the copy mode and the snapshot guard: one sentence each for
        // sourceProjectName, sourceModulePath, methodNames and expectedRevisionDigest, and the dry-run
        // sentence now names the diff it answers. The rules behind them stay in this file's help
        // and in the tool's own answer. Measured 11.12: 4884.
        // Raised to 4887 by the rename of that argument: the sentence naming the snapshot guard is
        // three bytes longer, and nothing else in the list changed.
        PROSE.put("write_module_source", Integer.valueOf(4895));
        PROSE.put("code_search", Integer.valueOf(2394));
        // Raised by 463 for connectionString, makeDefault and name: registering an existing server
        // infobase is named by the string, and the flag says whether it becomes the default. And
        // for the dump-info work: the syncOperation value rebuild_dump_info, the rebuild's wait
        // budget, and the update's format override. And by 60 for naming register_infobase beside
        // set_infobase_credentials on accessMode, userName and password: the credentials a base
        // with users needs are passed to the registration itself, so a client that can see one
        // operation store them can see the other take them.
        // Raised to the measured 6234 for the data-loss protection of update_database and
        // inspect_database_sync: protectData now says the comparison is made before the update
        // starts and answers dataLossTables, acceptDataLoss says what it carries through, and the
        // facade's help names acceptDataLoss beside protectData (measured 29.09). The two snapshot
        // operations add path, backupTo, timeoutSeconds, runKey and cancel sentences, and
        // retrieve_database_changes adds replaceLocal, markSynchronized and the sentences
        // timeoutSeconds, runKey and cancel gained for that pull.
        // And for verifyInfobaseContent: an incremental update can be asked to read the infobase's
        // own ConfigDumpInfo and refuse when it does not match the stored copy. Measured 29.09:
        // 8364. Raised to 8538 for the excludeEvents sentence on the facade schema. Measured 14.10:
        // 8538. Raised to 8923 for bypassedCheckIds and skipValidation: the first names the check
        // ids a call lets through, the second says it skips the whole scan and stays the last
        // resort; the two sentences add 385 bytes as written.
        // Remeasured on 3a26dfc9: 6817 bytes (was 6473, +344) for extensionOnly and the update
        // scope sentences.
        PROSE.put("infobase_admin", Integer.valueOf(6817));
        // Raised from 3064 for the objects argument of export_infobase_objects - the three
        // address shapes a caller cannot guess - and the sentences outputPath, timeoutSeconds and
        // runKey gained naming that operation (measured 24.09: 3810). And by 924 for
        // export_database_configuration and export_database_extension: the new overwrite and
        // allowOutOfSync arguments, one sentence each, and the sentences extensionName,
        // applicationId and outputPath gained naming the two operations (measured 28.09: 4734).
        // Lowered from 4734 to 4155 by the prose cut: schema sentences that repeated the delegate
        // schemas the per-operation help renders left the record. Measured 01.11: 4155.
        // Raised from 4155 to 4179: export_object's outputPath names the auto-detected kind
        // branch again - the extension decides, or the kind is auto-detected. Measured 01.11:
        // 4179.
        PROSE.put("config_io", Integer.valueOf(3922));
        // Raised from 3607 by 993 for the ten list-action arguments, one sentence each: listKind,
        // listName, tableName, column, columnValue, whenSeveral, buttonTitle, buttonName,
        // windowTitle and windowWaitSeconds. The combination rules live in the catalogue, not in
        // the schema. And by 42 for the formToOpen sentence rewritten once the frame became the
        // test client's top window drawn into the file by the add-in, not the whole screen with
        // that window in front.
        PROSE.put("vanessa", Integer.valueOf(3846));
        // Remeasured on the merged sprint/1.5 tree at 763b2775: 2853 bytes (was 2636).
        PROSE.put("extension_workshop", Integer.valueOf(2853));
        // Raised from 2710 for three arguments the debugger gained in 0.2.49, each of which a
        // caller cannot reach without being told it exists: the debug server port (on a
        // machine with several environments the default one is taken and the launch is
        // refused by a dialog), building the external object (without it the client starts
        // empty, measured 17.09), and the ceiling on the wait for a breakpoint.
        // Raised by 654 for startupOption (the /C string is how an opened object receives its
        // parameters - the test runners already pass theirs the same way) and for waitForEndpoint:
        // a process that exists is not an opened processor that answers, and the wait is the only
        // way to tell them apart.
        // Raised by 534 for breakpointEnabled on set_breakpoint_state and replaceModuleSet on
        // add_breakpoint (measured 29.09: 4720).
        // Raised by 249 for updateBeforeLaunch naming the preset that launches an omitted update
        // without updating and refuses an explicit one (measured 07.10: 4969).
        PROSE.put("launch_debugger", Integer.valueOf(4511));
        // Each argument is one sentence naming the unit the call takes, and the row and column
        // operations share the sentences of count, formatFrom and the coordinate pairs. Measured
        // 05.10: 4820.
        PROSE.put("mxl_workshop", Integer.valueOf(3771));
        PROSE.put("diagnostics", Integer.valueOf(2174));
        PROSE.put("edit_form", Integer.valueOf(2146));
        PROSE.put("project_admin", Integer.valueOf(1813));
        PROSE.put("docs_lookup", Integer.valueOf(1556));
        PROSE.put("support_registry", Integer.valueOf(1574));
        // Remeasured on 5473aa94 (2026-12-20) after the synonym description began naming the
        // parent configuration language: 1708 bytes (-8).
        PROSE.put("external_object_workshop", Integer.valueOf(1708));
        PROSE.put("validate_query", Integer.valueOf(1122));
        // Measured 24.11: the module query scanner joined BSL_CODE.
        PROSE.put("validate_module_queries", Integer.valueOf(510));
        // Measured 24.11: guarded method removal joined BSL_CODE.
        PROSE.put("remove_method", Integer.valueOf(762));
        PROSE.put("external_data_source_workshop", Integer.valueOf(1509));
        // Raised from 1170 by 235: find_rls_violations and sensitive_data_scan advertise scope,
        // moduleFqn, methodName and subsystemName, one sentence each. The sentences that say
        // which combination is a walk and which is a refusal moved to operation help.
        // Raised from 1405 to 1792 for the complete orphan mode contract: role, apply behavior,
        // and every object type accepted by the standalone audit.
        PROSE.put("security_audit", Integer.valueOf(1722));
        PROSE.put("xdto_workshop", Integer.valueOf(1149));
        // Raised from 1154 to 1184 for renderMode and renderModeDetail in the savePath sentence:
        // the confirmation JSON names the render mode of the picture beside the file it wrote.
        PROSE.put("get_form_screenshot", Integer.valueOf(1069));
        PROSE.put("code_review", Integer.valueOf(1129));
        PROSE.put("get_metadata_objects", Integer.valueOf(1090));
        // Raised from 1077 to 1123 for reuseRecent on the facade: the flag that takes a report of a
        // run finished within the last five minutes, whose default (false) is the whole point of it
        // - a second call after a delivered report runs the tests again (measured 29.09: 1123).
        // Raised by 121 for updateBeforeLaunch naming the preset that launches an omitted update
        // without updating (measured 07.10: 1244), and by 54 more for the sentence saying every
        // answer of the run names the drop in databaseUpdate (measured 07.10: 1298).
        // Raised to 1701 for the sentence on tests that a name in tests or modules the report of
        // the run lacks is a discrepancy, not a pass (measured 14.10: 1701).
        PROSE.put("yaxunit_tests", Integer.valueOf(1694));
        PROSE.put("diff_module", Integer.valueOf(960));
        PROSE.put("find_dead_code", Integer.valueOf(942));
        PROSE.put("workspace_marks", Integer.valueOf(943));
        PROSE.put("get_metadata_details", Integer.valueOf(867));
        // Raised from 633 to 806 for excludeEvents on read_event_log: the sentence tells a caller
        // that a whole event name or the start of one may be left out, and that the exclusion
        // runs before the limit. Measured 14.10: 806.
        PROSE.put("read_event_log", Integer.valueOf(806));
        PROSE.put("get_form_structure", Integer.valueOf(614));
        PROSE.put("list_modules", Integer.valueOf(587));
        PROSE.put("ai_context", Integer.valueOf(581));
        PROSE.put("copy_object", Integer.valueOf(545));
        PROSE.put("marker_corrections", Integer.valueOf(434));
        PROSE.put("read_module_source", Integer.valueOf(374));
        PROSE.put("read_method_source", Integer.valueOf(580));
        PROSE.put("get_module_structure", Integer.valueOf(308));
        PROSE.put("dcs_search", Integer.valueOf(305));
        PROSE.put("generate_event_handlers", Integer.valueOf(299));
        PROSE.put("code_template", Integer.valueOf(171));
        // naparnik grew from 216 to 783 when ask advertised its arguments: the question, the
        // project, the conversation, the round limit, the timeout and the pending key. The
        // knowledge-base sentence is the tool description, which this budget does not count.
        PROSE.put("naparnik", Integer.valueOf(783));
        PROSE.put("get_mcp_history", Integer.valueOf(377));
        PROSE.put("get_command_interface", Integer.valueOf(98));
        PROSE.put("get_edt_version", Integer.valueOf(0));
        PROSE.put("self_status", Integer.valueOf(0));
    }

    /**
     * The whole document's parameter prose, from the same run.
     * <p>
     * Raised three times, each for a contract a caller has to read without asking. By 94 bytes, for
     * the batch argument to state that an operation or argument name that does not exist stops the
     * whole batch before anything runs - it changes what a failed call leaves behind. By 210, for
     * three facades whose descriptions were cut to name once where the rest of them now is: a
     * description that stops at one sentence is honest only while the address of the rest is
     * reachable. And by 68, for the dryRun of update_database, which is how a caller asks what an
     * update would face without starting one.
     * </p>
     * <p>
     * Raised a fourth time, by 124, for objectFqn. delete_metadata_object refuses without it and
     * names it in the refusal, while the schema described the argument for adopt_* alone - so the
     * one instruction the refusal gives could not be followed from what the schema said.
     * </p>
     * <p>
     * And a fifth, by 407, for two capabilities a caller cannot reach without being told they
     * exist: the external object the debugged client opens at startup, which is how code under a
     * breakpoint gets run at all, and the button of the modal dialog EDT is waiting on, which is
     * how a call blocked behind a question goes on without a person at the keyboard.
     * </p>
     * <p>
     * And a sixth, by 160, for the debug server port. A machine running several environments has one
     * default port between them, and the second environment to debug is refused by a dialog of its
     * own - a state no argument could get out of until this one. Measured 16.09 on this machine:
     * port 1550 held by a neighbouring workspace, and the launch unreachable for the rest of the
     * session.
     * </p>
     * <p>
     * And a seventh, by 240, for entryId. The buffer keeps a few hundred characters of each call
     * because it lives in the IDE's own heap; the window that shows a call is opened to read what
     * the tool answered, and until this argument there was nowhere to read it from. Measured from a
     * screenshot 16.09: "Response (303 of 1557 characters)".
     * </p>
     * <p>
     * And an eighth, by 165, for formName and for saying what itemName does. Measured on the stand
     * 17.09: borrow_form_item answered "already borrowed" about the CATALOG while the caller had
     * named an item of its form, because a form item has no address of its own. Naming the form is
     * how the call stops borrowing the owner by accident.
     * </p>
     * <p>
     * And a ninth, by 120, for enableExternalObjectDump. Measured on the stand 17.09: the client
     * started and the external object was not in it, because the environment builds such an object
     * before opening it and the project had that switched off. Without the argument the only way out
     * of that state is the project's properties page.
     * </p>
     * <p>
     * And an eleventh, by 506, for the three DCS arguments whose values were already read and
     * dropped on one of their routes: dataObjectName on the root dataset, dataPath on a total, and
     * the field of a conditional appearance. Each is named in the schema of both surfaces that
     * build such a call - the value a strict client can see is the only value it can give.
     * </p>
     * <p>
     * And a tenth, by 322, for startupOption across the four launch schemas. The startup string is
     * how an external processor or report opened at startup receives its parameters - the test
     * runners already pass theirs the same way, and a client that must not be restarted just to
     * change one string has no other way in. Four schemas advertise it because an argument present
     * in the code and missing from one of them is a contract the strict client cannot call.
     * </p>
     * <p>
     * And a twelfth, by 176, for positions on content_assist: a survey over hundreds of positions is
     * one call rather than hundreds, and the batch form is the argument that carries it - a client
     * that cannot see it builds the survey call by call.
     * </p>
     * <p>
     * And a thirteenth, by 875, for git: the repository answers inside the IDE what a shell would
     * answer outside it - the work tree, the index, the recent history, a commit of named paths
     * and a switch of branch - and the operation, the project, the paths, the message, the
     * author pair, the branch and its creation flag are what a caller has to name to get there.
     * </p>
     * <p>
     * And a fourteenth, by 1076, for runMode and clientType on the four launch schemas: the run
     * mode and the client a configuration on ordinary forms starts under, named by the caller
     * because the platform reads the last mode flag on the command line and the launch puts the
     * caller's there.
     * </p>
     * <p>
     * And a fifteenth, by 287, for the one sentence each selector a query, metrics or security
     * scan is narrowed by. The sentences that refuse a selector the scope does not accept moved
     * to operation help. Measured at 87113.
     * </p>
     * <p>
     * And a sixteenth, by 216, for naparnik: the operation, and probe, which starts the Naparnik
     * UI bundle. Together with the fifteenth: 87329.
     * </p>
     * <p>
     * And a seventeenth, by 1800, for find on the twelve facades whose help it searches: an agent
     * that cannot see the argument reads the whole catalog and every topic to answer "where does
     * this facade say X". Each copy is one shared sentence
     * ({@code FacadeHelpSearch.FIND_DESCRIPTION}, 150 bytes), the rest of the rule having been cut
     * to keep this raise the remainder it is. Together with the sixteenth: 89129.
     * </p>
     * <p>
     * And an eighteenth, by 164, for one sentence each on includeChildren (extension_workshop,
     * 69 bytes) and edgeKinds (insights, 95 bytes). What is walked, what is skipped, which
     * graph edges are dropped and how a kind filter answers live in operation help. Together
     * with the seventeenth: 89293.
     * </p>
     * <p>
     * And a nineteenth, by 993, for the ten list-action arguments of vanessa, one sentence each:
     * the capture of a window a button opened is a call a client cannot build without being told
     * its parts exist. Together with the eighteenth: 90286.
     * </p>
     * <p>
     * And a twentieth, by 567, for ask on naparnik (to 783): projectName, question,
     * conversationId, replyTo, maxToolRounds, timeoutSeconds, waitSeconds, runKey and cancel, and
     * the operation sentence that now names ask. Together with the nineteenth: 90853.
     * </p>
     * <p>
     * And a twenty-first, by 313, for connectionString and makeDefault on infobase_admin and for
     * its name, declared once for every operation that reads it: an existing server infobase is
     * named by the connection string and the flag says whether it becomes the project's default
     * application. Together with the twentieth: 91166.
     * </p>
     * <p>
     * And a twenty-second, by 348, for the dump-info work on infobase_admin: the syncOperation
     * value rebuild_dump_info, the rebuild's wait budget and the update's format override. Together
     * with the twenty-first: 91514.
     * </p>
     * <p>
     * And a twenty-third, by 154, for one sentence each on testManager and testClient (77 bytes):
     * on a list action and on formToOpen an omitted argument is on and false is refused. The
     * schema is where a client learns that the documented default does not hold on those calls.
     * Together with the twenty-second: 91668.
     * </p>
     * <p>
     * And a twenty-fourth, by 169, for {@code smallScalePercent} on mxl_workshop: the argument
     * itself (149 bytes) and the name appended to that facade's operation list. The argument is
     * the only place a client learns what the number means. Together with the twenty-third:
     * 91837.
     * </p>
     * <p>
     * And a twenty-fifth, by 60, for accessMode, userName and password on infobase_admin now
     * naming register_infobase beside set_infobase_credentials: a base with users registers
     * without an interactive login prompt only when the credentials reach the registration
     * itself, and a client that builds its call from the schema has to see that it can pass
     * them there. Together with the twenty-fourth: 91897.
     * </p>
     * <p>
     * And a twenty-sixth, by 522, for export_infobase_objects on config_io: the objects argument
     * with the three address shapes a caller cannot guess, and the sentences outputPath,
     * timeoutSeconds and runKey gained naming that operation. Together with the twenty-fifth:
     * 92419.
     * </p>
     * <p>
     * And a twenty-seventh, by 20, for the formToOpen sentence that says the frame is the whole
     * screen with the test client's window in front. Together with the twenty-sixth: 92439.
     * </p>
     * <p>
     * And a twenty-eighth, by 42, for the formToOpen sentence rewritten once the frame became
     * the test client's top window drawn into the file by the add-in, not the whole screen with
     * that window in front. Together with the twenty-seventh: 92481.
     * </p>
     * <p>
     * And a twenty-ninth: the knowledge-base sentence on naparnik is the tool description, 122
     * bytes, and this budget weighs parameter descriptions only. Measured addition: 0. The list
     * budget records the sentence. Together with the twenty-eighth: 92481.
     * </p>
     * <p>
     * And a thirtieth, by 105, for length, precision, fractionDigits, nonNegative, dateFractions
     * and allowedLength on dcs_workshop: add_parameter, set_parameter and add_field write them into
     * the value type, and a client that builds its call from the schema has to see them there.
     * Together with the twenty-ninth: 92586.
     * </p>
     * <p>
     * And a thirty-first, by 99, for writeStub on edit_metadata: add_form_event_handler and
     * add_command_handler append the handler procedure to the form module unless the call turns
     * that off, and the switch has to be in the schema to be turned off. Measured with the
     * templateType sentence of add_template one byte shorter: 92685.
     * </p>
     * <p>
     * And a thirty-second, by 924, for the overwrite and allowOutOfSync sentences of
     * export_database_configuration and export_database_extension on config_io. Measured 28.09:
     * 93609.
     * </p>
     * <p>
     * And a thirty-third, by 253, for use, valueListAllowed and denyIncompleteValues of a schema
     * parameter on dcs_workshop and expression, valueListAllowed and denyIncompleteValues on
     * edit_metadata: 93862.
     * </p>
     * <p>
     * And by 128 for addressingRegister, addressingAttributes, mainAddressingAttribute and
     * currentPerformer on edit_metadata, the four arguments of set_task_addressing: 95865.
     * </p>
     * <p>
     * And one by 196 for itemNames, field and index on edit_metadata: add_form_appearance_rule and
     * remove_form_appearance_rule name the styled form items, the field of the condition and the
     * rule to remove: 93805.
     * </p>
     * <p>
     * And one by 15 for format on security_audit: markdown applies to audit_role_rights in
     * mode=rights only: 93877.
     * </p>
     * <p>
     * Raised from 93877 to 94099 for security_audit orphan cleanup: the facade now exposes its
     * role, apply behavior and full object-type contract.
     * </p>
     * <p>
     * Raised from 92685 to 92779 for normalizeInvalidCharacters on write_module_source: the module
     * writer replaces the characters BSL has no place for unless the call turns that off, and the
     * switch has to be in the schema to be turned off.
     * </p>
     * <p>
     * And a thirty-fourth, by 127, for reuseRecent on the yaxunit_tests facade: the flag that takes
     * the report of a run finished within the last five minutes has to say so in its own sentence,
     * because its default - run again - is the answer a caller cannot guess from the name. The 127
     * bytes are that sentence and nothing else; the two hidden aliases, run_yaxunit_tests and
     * debug_yaxunit_tests, gained declarations of the same flags and are not weighed here, because
     * {@code tools/list} under the default preset does not advertise them: 95864.
     * </p>
     * <p>
     * And by 444 for reportAffectedSettings on dcs_workshop and edit_metadata: the
     * removal operations list settings that still reference what was removed.
     * </p>
     * <p>
     * And a thirty-fifth, by 274, for breakpointEnabled on set_breakpoint_state and replaceModuleSet
     * on add_breakpoint: both sentences have to say what the argument does to the session, and the
     * facade's own description gained the two operation names. Measured 29.09: 96665.
     * </p>
     * <p>
     * And a thirty-fourth, by 292, for protectData and acceptDataLoss of update_database on
     * infobase_admin, and the same pair plus inspect_database_sync in the operation list.
     * </p>
     * <p>
     * Raised from 95832 to 96003 for the reworked data-loss protection: protectData and
     * acceptDataLoss of update_database and the pendingDataLoss the inspection answers now describe
     * a comparison made against the base's synchronization baseline before the update starts, in
     * place of the confirmation window that was read while the update ran (measured 29.09).
     * </p>
     * <p>
     * Raised from 96170 to 96231 for the compare_configurations contract on insights: the mode and
     * projectName descriptions say what the operation reads and what failed / failedCount mean.
     * </p>
     * <p>
     * And by 678 for filePath, fromRef, toRef, granularity and dryRun on git. The git prose grew
     * from 875 to 1553 and nothing else in the list changed. Measured 29.09: 98229.
     * </p>
     * <p>
     * And by 301 for the line endings revert_file names, the editor note on dryRun and the file
     * limit of show_file_changes, and by 463 for the merge restore point: pointId of
     * restore_merge_point, and the sentence of compare_three_way and insights that a changing
     * comparison records a point first.
     * </p>
     * <p>
     * And by 917 for the two snapshot operations on infobase_admin: path, backupTo,
     * timeoutSeconds, runKey and cancel. Measured 29.09: 100551.
     * </p>
     * <p>
     * And for the retrieve_database_changes sentences on infobase_admin. Measured 29.09: 101612.
     * </p>
     * <p>
     * And for verifyInfobaseContent on infobase_admin: the sentence that an incremental update
     * reads the infobase's own ConfigDumpInfo and refuses when it does not match the stored copy.
     * Measured 29.09: 101764.
     * </p>
     * <p>
     * And for cluster_admin joining the list with the prose of its six operations' arguments.
     * Measured 30.09: 103340.
     * </p>
     * <p>
     * And for the itemPath of dcs_workshop remove_settings_item, which now documents
     * addressing an item by its name beside the number. Measured 01.10: 103553.
     * </p>
     * <p>
     * And for the three row operations of mxl_workshop: the sentences of count, formatFrom, row,
     * fromRow and toRow. Measured 05.10: 103953.
     * </p>
     * <p>
     * And for the three column operations of the same facade: the sentences col, fromCol and toCol
     * gained, and count and formatFrom gained the column half of theirs. Measured 05.10: 104346.
     * </p>
     * <p>
     * And by 88 for pointId on git: delete_merge_restore_point names the point it deletes, and the
     * sentence saying so sits on the argument both operations share. Measured 06.10: 104434.
     * </p>
     * <p>
     * And by 296 for updateBeforeLaunch on launch_debugger and yaxunit_tests: under a preset that
     * disabled update_database an omitted argument launches without updating, and the sentence a
     * client reads before that happens is the schema's. The two hidden aliases carry the same
     * sentence and are not weighed here. Measured 07.10: 104730.
     * </p>
     * <p>
     * And by 54 for the same sentence on the run side: every answer of a YAXUnit run names the
     * preset-dropped update in databaseUpdate, and the facade schema says so beside the debug one.
     * Measured 07.10: 104784.
     * </p>
     * <p>
     * And by 384 for itemPath, mode and the commands sentence on edit_metadata:
     * set_excluded_commands names the form object whose exclusions it changes, the three modes it
     * applies them under, and the names themselves as standard command names of that object.
     * Measured 08.10: 105168.
     * </p>
     * <p>
     * And for tag_admin joining the list with the prose of its five operations' arguments.
     * Measured 08.10: 106755.
     * </p>
     * <p>
     * And by 164 for childName and name on extension_workshop: borrow_child reads the child's
     * name from either spelling, and a client could not discover either. Measured 08.10: 106919.
     * </p>
     * <p>
     * And by 283 for yaxunitUnsafeMode on yaxunit_tests: the schema says the default, the fresh and
     * already-installed paths, the single write and control read, the mismatch refusal, and the
     * explicit opt-out. Measured 08.10: 107202.
     * </p>
     * <p>
     * And by 115 for save_baseline and clear_baseline on diagnostics: the sinceBaseline sentence
     * and the operation names the projectName sentence now carries, over the extraInfo sentence
     * rebuilt shorter. Measured 13.10: 107340.
     * </p>
     * <p>
     * And from 107340 to 107469 for excludeEvents on read_event_log: one sentence for the new
     * argument. Measured 14.10: 107469.
     * </p>
     * <p>
     * And from 107469 to 107643 for the excludeEvents sentence on the infobase_admin schema, which
     * is where a client routing the operation through the facade reads it. Measured 14.10: 107643.
     * </p>
     * <p>
     * And from 107643 to 107723 for the sentence on yaxunit_tests that a name in tests or modules
     * the report of the run lacks is a discrepancy, not a pass. Measured 14.10: 107723.
     * </p>
     * <p>
     * And from 107723 to 107805 for the empty edgeKinds sentence on the dependency_graph and
     * insights schemas. Measured 15.10: 107805.
     * </p>
     * <p>
     * And from 107805 to 107843 for the sentence on enableExternalObjectDump on launch_debugger:
     * true writes the external-object project's dump setting, and a preset that blocks writing
     * refuses it. Measured 25.10: 107843.
     * </p>
     * <p>
     * Lowered from 107843 to 106746 by the tools/list prose pass on write_module_source and
     * compare_three_way: their conditions stayed, the prose around them did not. Measured 31.10:
     * 106746.
     * </p>
     * <p>
     * And from 106746 to 106746 measured 24.11: remove_method joined BSL_CODE (+762) and the
     * deleteLines sentences on write_module_source; the headroom note records the measured total.
     * </p>
     * <p>
     * And from 107856 to 108241 for bypassedCheckIds and skipValidation on infobase_admin: their
     * two sentences add 385 bytes of parameter prose, as written.
     * </p>
     */
    // Measured: the current parameter descriptions occupy 105939 UTF-8 bytes.
    // Raised to 107260 on 24.11 for remove_method (+762) and the deleteLines prose.
    // Raised to 107856 for the copy mode and the snapshot guard on write_module_source: its
    // parameter prose grew by 596 bytes (+4884 over the recorded 4288), and nothing else in the
    // list changed.
    // Raised to 108241 for bypassedCheckIds and skipValidation on infobase_admin (+385).
    // Raised to 108244 by the rename of write_module_source's snapshot-guard argument: three bytes
    // in the one sentence that names it. The whole document was not weighed again, so this is the
    // entry's growth and not a measurement of the document.
    // Raised to 108795 for the synonym argument of mxl_workshop, dcs_workshop and
    // external_object_workshop and the rewritten synonym sentence of external_data_source_workshop:
    // their parameter prose grew by 132 + 130 + 106 + 183 = 551 bytes, counted off the edited text.
    // Raised to 109381 for the root Configuration synonym of project_admin and extension_workshop
    // (+177 and +228) and the language sentence of external_object_workshop (+181): +586 bytes.
    // Raised to 109493 for the topic help argument declared by xdto_workshop and
    // external_data_source_workshop: the measured schema descriptions grew by 56 + 56 = 112 bytes.
    // First measurement on HEAD 253e6b40 before the F32 diet: the parameter descriptions weighed
    // 97096 UTF-8 bytes. After the diet on the F32 branch (same runtime, 2026-12-19): 95724 bytes.
    // Per-tool prose budgets below were the after measurements on that branch, lowered from the
    // recorded values above. Remeasured on the merged sprint/1.5 tree at 763b2775 after F1 and
    // F7 joined (2026-12-19): 95946 UTF-8 bytes; the per-tool budgets are those measurements.
    // Remeasured on the exact sprint/1.5 base 3a26dfc9 (2026-12-20): 96522 UTF-8 bytes;
    // structure 79469. Only edit_metadata and infobase_admin grew: edit_metadata's parameter prose
    // by 232 bytes for the rename preview and nested child addresses (objectFqn, confirm), and
    // infobase_admin's by 344 for extensionOnly and the update scope sentences.
    // 95946 + 232 + 344 = 96522.
    // Remeasured on the merged tree 7956ec3a (2026-12-20): 96642 UTF-8 bytes. Only edit_metadata
    // grew over 3a26dfc9: its parameter prose by 120 bytes for auto_borrow's sentence
    // (11618 + 120 = 11738); 96522 + 120 = 96642.
    // Remeasured on 0a0e48b1 (2026-12-20) after compacting edit_metadata catalogue prose without
    // losing facts: 96463 UTF-8 bytes. edit_metadata prose shrank by 179 bytes
    // (11738 - 179 = 11559); 96642 - 179 = 96463.
    // Remeasured on 5473aa94 (2026-12-20): 96455 UTF-8 bytes. Only external_object_workshop
    // changed: its synonym argument description is 8 bytes shorter (1716 - 8 = 1708);
    // 96463 - 8 = 96455.
    private static final int DOCUMENT_PROSE = 96455;
}
