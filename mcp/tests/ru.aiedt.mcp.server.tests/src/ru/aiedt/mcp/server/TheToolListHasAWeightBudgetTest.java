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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.After;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.OperationContract;
import ru.aiedt.mcp.server.support.OperationParameters;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;


/**
 * What {@code tools/list} costs, per tool, and a ratchet so it does not creep back.
 * <p>
 * The document is sent to a client at the start of every session, before a single tool is called,
 * so its size is a fixed toll on every conversation. Measured on a running server: 46 tools,
 * roughly 160 KB, of which around 60 per cent is the prose describing parameters rather than the
 * names, types and required flags a strict client actually needs.
 * </p>
 * <p>
 * The budget is per tool and not only a total, because one total hides the thing worth catching: a
 * tool that grows behind a tool that shrank. A tool over its budget fails here; a tool under it
 * asks for the budget to be lowered, so ground that was won is held rather than quietly given back.
 * </p>
 */
public class TheToolListHasAWeightBudgetTest
{
    /**
     * Room above the measured weight, in bytes, before a tool is called grown.
     * <p>
     * Not zero: a description is edited for clarity all the time, and a check that fires on a
     * comma is a check people route around. Wide enough for wording, narrow enough that a new
     * parameter with a paragraph of prose does not fit.
     * </p>
     */
    private static final int HEADROOM = 600;

    /**
     * What the whole document may weigh. Measured at 160766 bytes; the allowance is the per-tool
     * headroom spent a few times over, not a free hand.
     * <p>
     * Raised from 168000 to 168428 for length, precision, fractionDigits, nonNegative,
     * dateFractions and allowedLength on dcs_workshop: add_parameter, set_parameter and add_field
     * write them into the value type.
     * </p>
     * <p>
     * Raised from 168428 to 168575 for writeStub on edit_metadata: add_form_event_handler and
     * add_command_handler append the handler procedure to the form module unless the call turns
     * that off.
     * </p>
     * <p>
     * Raised from 168575 to 169962 for export_database_configuration and
     * export_database_extension on config_io: two operations, their overwrite and allowOutOfSync
     * arguments, and the description sentence that an old file can never pass as the result.
     * </p>
     * <p>
     * Raised from 169962 to 170444 for valueListAllowed and denyIncompleteValues on dcs_workshop
     * and expression, valueListAllowed and denyIncompleteValues on edit_metadata: add_parameter
     * and add_schema_parameter write them into the schema parameter.
     * </p>
     * <p>
     * Raised from 173621 to 173715 for addressingRegister, addressingAttributes,
     * mainAddressingAttribute and currentPerformer on edit_metadata: set_task_addressing writes
     * the addressing of a Task.
     * </p>
     * <p>
     * Raised from 169962 to 170245 for itemNames, field and index on edit_metadata:
     * add_form_appearance_rule, list_form_appearance_rules and remove_form_appearance_rule.
     * </p>
     * <p>
     * Raised from 170444 to 170459 for format on security_audit: markdown applies to
     * audit_role_rights in mode=rights only.
     * </p>
     * <p>
     * Raised from 170459 to 170725 for the security_audit orphan mode contract and its boolean
     * apply argument.
     * </p>
     * <p>
     * Raised from 168575 to 168736 for normalizeInvalidCharacters on write_module_source: the
     * module writer replaces the characters BSL has no place for unless the call turns that off.
     * </p>
     * <p>
     * Raised from 170444 to 170476 for the docs_lookup description, which names system_enum_values
     * among the operations it accepts and no longer counts them.
     * </p>
     * <p>
     * Raised from 173621 to 174078 for reuseRecent on the yaxunit_tests facade and for the
     * sentences that say what a call does about the infobase before it launches: the flag that
     * takes a report of a run finished within the last five minutes, and the refusal a call gets
     * when the update it asked for does not finish.
     * </p>
     * <p>
     * Raised from 174185 to 174710 for reportAffectedSettings on dcs_workshop: a removal lists the
     * settings that still reference what was removed.
     * </p>
     * <p>
     * Raised from 174835 to 175155 for breakpointEnabled on set_breakpoint_state and replaceModuleSet
     * on add_breakpoint, and for the two operation names the launch_debugger description carries.
     * </p>
     * <p>
     * And from 173621 to 173735 for the data-loss protection of update_database - protectData and
     * acceptDataLoss in its own schema and the facade's - and the inspect_database_sync
     * operation of infobase_admin.
     * </p>
     * <p>
     * And from 173735 to 173958 for the reworked data-loss protection: the descriptions of
     * protectData and acceptDataLoss now say the comparison is made before the update starts and
     * answers dataLossTables, and the help names acceptDataLoss beside protectData (measured
     * 29.09).
     * </p>
     * <p>
     * Raised from 176567 to 178350 for show_file_changes and revert_file on git: the file path,
     * the two revisions, the granularity and the dry-run flag. The git entry grew from 1330 to
     * 3113 bytes and nothing else in the list changed.
     * </p>
     * <p>
     * Raised from 178350 to 178385 for the line endings revert_file names, the editor note on
     * dryRun and the file limit of show_file_changes. Measured 29.09: 178385.
     * </p>
     * <p>
     * Raised from 178350 to 178983 on 2026-09-29 for the merge restore point: the two git
     * operations and the sentences on compare_three_way and insights that name it.
     * </p>
     * <p>
     * And for backupTo on infobase_admin, the path, timeoutSeconds, runKey and cancel sentences
     * that name the two snapshot operations, and the schema description that says a load
     * replaces everything the infobase holds. Measured 29.09: 181766.
     * </p>
     * <p>
     * And for retrieve_database_changes on the infobase_admin schema; the hidden sync_control alias
     * is not in tools/list, so the document moves by this facade only. Measured 29.09: 182933.
     * </p>
     * <p>
     * And for verifyInfobaseContent on the infobase_admin schema, and for the sentence that a
     * load marks the stored copy. The hidden update_database alias is not in tools/list, so the
     * document moves by this facade only. Measured 29.09: 183171.
     * </p>
     * <p>
     * And for the sentence that a load names the stored copy when the mark could not be written.
     * The hidden update_database alias is not in tools/list, so the document moves by this facade
     * only. Measured 29.09: 183217.
     * </p>
     * <p>
     * Raised from 183217 to 186245 for cluster_admin: the cluster facade and its schema joined the
     * list (measured 30.09: 3028). Its five write doors are hidden under Canonical and weigh
     * nothing here.
     * </p>
     * <p>
     * And from 186245 to 186359 for runKey on launch_debugger: a launch held open by a modal
     * question answers Pending with a key to collect what it came to, and the schema is where a
     * client learns the key exists. Measured 30.09: 186359.
     * </p>
     * <p>
     * And from 186245 to 186269 for the wording pass on audit_role_rights, the form-appearance
     * sentences of edit_metadata and config_io: each entry stayed inside its per-tool headroom and
     * the sum crossed the document. Measured 01.10: 186269. Both raises together land above either
     * alone; the budget holds their sum with a small headroom.
     * </p>
     * <p>
     * And from 186420 to 186760 for the itemPath of dcs_workshop remove_settings_item, which
     * now documents addressing an item by its name beside the number: a form the operation
     * accepts and the schema has to say. Measured 01.10: 186596.
     * </p>
     * <p>
     * And from 186760 to 187133 for the three row operations of mxl_workshop: count, formatFrom,
     * and the sentences row, fromRow and toRow gained naming them. A row shift moves every holder
     * of its number, and the schema is where a client learns the arguments exist. Measured 05.10:
     * 187133.
     * </p>
     * <p>
     * And from 187133 to 187572 for the three column operations of mxl_workshop: the sentences
     * col, fromCol and toCol gained naming them, and the operation list and the facade
     * description gained the three names. A column shift moves every holder of its number the
     * same way. Measured 05.10: 187572.
     * </p>
     * <p>
     * And from 187572 to 187873 for delete_merge_restore_point on git: the facade description
     * gained the deletion and the rule that a file matching the point is not rewritten, the
     * operation list gained the name, and pointId names the deletion beside the restore. The git
     * entry stayed inside its per-tool headroom; the sum crossed the document. Measured 06.10:
     * 187873.
     * </p>
     * <p>
     * And from 187873 to 188169 for updateBeforeLaunch on launch_debugger and yaxunit_tests: under
     * a preset that disabled update_database an omitted argument now launches without updating,
     * and the schema is where a client learns the default bent before its call is refused or its
     * answer carries SKIPPED_BY_PRESET. Both entries stayed inside their per-tool headroom; the
     * sum crossed the document. Measured 07.10: 188169.
     * </p>
     * <p>
     * And from 188169 to 188223 for the same sentence on the run side: every answer of a run-mode
     * YAXUnit call names the preset-dropped update in databaseUpdate, and the facade schema says
     * so beside the debug one. The yaxunit_tests entry stayed inside its per-tool headroom; the
     * sum crossed the document. Measured 07.10: 188223.
     * </p>
     * <p>
     * And from 188223 to 188695 for itemPath, mode and the commands sentence on edit_metadata:
     * set_excluded_commands takes the address of the form object whose exclusions it changes, the
     * three modes it applies them under, and the names themselves. The edit_metadata entry stayed
     * inside its per-tool headroom; the sum crossed the document. Measured 08.10: 188695.
     * </p>
     * <p>
     * And from 188695 to 191599 for tag_admin: the tag facade and its schema joined the list
     * (measured 08.10: 2904). Its five write doors are hidden under Canonical and weigh
     * nothing here.
     * </p>
     * <p>
     * And from 191599 to 191852 for childName and name on extension_workshop: borrow_child reads
     * the child's name from either spelling, and the schema is the only place a client learns
     * a parameter exists. Measured 08.10: 191852.
     * </p>
     * <p>
     * And from 191852 to 192404 for yaxunitUnsafeMode on yaxunit_tests: installYaxunit lowers the
     * two safety flags of the extension it installs, and the schema is where a caller learns that
     * before the call writes to the infobase. Measured 08.10: 192404.
     * </p>
     * <p>
     * And from 192404 to 192661 for save_baseline and clear_baseline on diagnostics: the two
     * operation names in the description and the operation list, the sinceBaseline argument and
     * its sentence, and the projectName and extraInfo sentences rebuilt to name the new
     * operations in less than they said before. Measured 13.10: 192661.
     * </p>
     * <p>
     * And from 192661 to 192666 for runKey on yaxunit_tests, which collects a run answered
     * Pending at a dialog or at the deadline of the call. Measured 14.10: 192666.
     * </p>
     * <p>
     * And from 192666 to 192930 for excludeEvents on read_event_log: the argument, its
     * declaration and the sentence that says a name or its start may be given. Measured 14.10:
     * 192930.
     * </p>
     * <p>
     * And from 192930 to 193180 for the excludeEvents declaration on the infobase_admin schema,
     * which is where a client routing the operation through the facade reads it. Measured 14.10:
     * 193180.
     * </p>
     * <p>
     * And from 193180 to 193260 for the sentence on yaxunit_tests that a name in tests or modules
     * the report of the run lacks is a discrepancy, not a pass. Measured 14.10: 193260.
     * </p>
     * <p>
     * And from 193260 to 193342 for the empty edgeKinds sentence on the dependency_graph and
     * insights schemas. Measured 15.10: 193342.
     * </p>
     * <p>
     * And from 193342 to 193361 for the sentence on enableExternalObjectDump that a preset which
     * blocks writing refuses true. Measured 25.10: 193361.
     * </p>
     * <p>
     * Lowered from 193361 to 190393 by the tools/list prose pass on write_module_source and
     * compare_three_way. Measured 31.10: 190393.
     * </p>
     * <p>
     * And from 193144 to 193661 for bypassedCheckIds and skipValidation on infobase_admin: an
     * update lets a caller bypass the pre-export check id it knows is not its task, and the two
     * arguments and their sentences add the 517 bytes the schema text carries. The entry was
     * weighed from that text; the whole document was not weighed again, so this is the entry's
     * growth and not a measurement of the document.
     * </p>
     */
    // Measured: the current Canonical catalogue occupies 188734 compact UTF-8 bytes.
    // Raised to 190177 on 24.11 for validate_module_queries (+1443).
    // Raised to 192355 on 24.11 for remove_method (+2088) and the deleteLines prose on
    // write_module_source.
    // Raised to 192362 on 08.12 for naparnik: its description names 1.1.0 among the supported
    // versions, which grows the entry by 7 bytes. The entry was weighed off the server; the whole
    // document was not, so this is the entry's growth and not a measurement of the document.
    // Raised to 193144 for the copy mode and the snapshot guard on write_module_source: the entry
    // grew by the measured 782 bytes, and nothing else in the list changed.
    // Raised to 193661 for bypassedCheckIds and skipValidation on infobase_admin: the two
    // arguments, their types and their sentences add 517 bytes to that entry, as written.
    // Raised to 194179 for get_form_screenshot: its description now names the render mode the
    // picture comes from and the VM option that gives EDT an offscreen buffer, which is what the
    // call does instead of switching that mode itself, and its savePath sentence names the
    // renderMode and renderModeDetail fields. The entry grew by the measured 518 bytes; the whole
    // document was not weighed again, so this is the entry's growth and not a measurement of the
    // document.
    // Raised to 194631 for the window capture of get_form_screenshot: on a default Windows install
    // the picture is now a copy of the visible designer instead of a refusal, so the description
    // has to say that the editor must be visible, that a buffered picture needs both
    // -DnativeFormBufferedLayoutRender=true and a -Djava.io.tmpdir with its trailing separator,
    // and what buffered mode costs on Windows - the scale it ignores. The entry grew by the
    // measured 452 bytes and is still inside its own budget plus headroom; only the document
    // crossed, by the same measured 452 bytes, and it was not weighed again.
    // Raised to 194789 for get_form_screenshot again: a frame one colour covers 99 per cent of is
    // refused rather than returned - that is what the window capture of a rectangle mostly off the
    // display came back as - and the description now says the copy can come back empty on some
    // sessions and is then refused. The description grew by the measured 158 bytes, counted off the
    // edited text with no other entry touched; the whole document was not weighed again, so this is
    // the entry's growth and not a measurement of the document. 2266 + 158 = 2424 stays inside that
    // entry's own budget plus headroom, so only the document budget moves.
    // Raised to 194801 by the rename of write_module_source's snapshot-guard argument: the entry
    // grows by the same measured 12 bytes, counted off the edited text with no other entry
    // touched; the whole document was not weighed again, so this is the entry's growth and not a
    // measurement of the document.
    // Raised to 195487 for the synonym argument of mxl_workshop, dcs_workshop and
    // external_object_workshop and the rewritten synonym sentence of external_data_source_workshop:
    // the four entries grew by 177 + 175 + 151 + 183 = 686 bytes, counted off the edited schemas.
    // Raised to 196163 for the root Configuration synonym property on project_admin and
    // extension_workshop (177 + 228 descriptions plus 45 + 45 of JSON = 495) and the language
    // sentence on external_object_workshop (+181): +676 bytes.
    // Raised to 196361 for the topic argument declared by xdto_workshop and
    // external_data_source_workshop: the measured schema text grew by 99 + 99 = 198 bytes.
    // First measurement on HEAD 253e6b40 before the F32 diet, in compact UTF-8 bytes of the
    // tools/list entries: 52 tools, 177722 bytes in total; argument-description prose 97096;
    // structure (everything else: names, types, required flags, tool descriptions, JSON) 80626.
    // After the diet on the F32 branch (same runtime, 2026-12-19): 52 tools, 175056 bytes;
    // prose 95724; structure 79332. Per-tool budgets below were the after measurements on that
    // branch, lowered from the values the history above records; the history stays as evidence
    // of earlier measurements. Remeasured on the merged sprint/1.5 tree at 763b2775 after F1 and
    // F7 joined (2026-12-19): 52 tools, 175363 bytes; prose 95946; structure 79417.
    // Remeasured on the exact sprint/1.5 base 3a26dfc9 (2026-12-20): 52 tools, 175991 bytes;
    // prose 96522; structure 79469. Only two entries grew after 763b2775: edit_metadata by 232
    // bytes for the rename preview and nested child addresses (objectFqn, confirm and the
    // operation descriptions), and infobase_admin by 396 bytes for extensionOnly and the update
    // scope sentences (the property name, type and JSON account for 52 of them, the prose for
    // 344). 175363 + 232 + 396 = 175991; 95946 + 232 + 344 = 96522.
    // Remeasured on the merged tree 7956ec3a (2026-12-20, same runtime) after fix/review-notes-a
    // joined: 52 tools, 176161 bytes; prose 96642; structure 79519. Only edit_metadata grew over
    // the 3a26dfc9 baseline: +170 bytes for auto_borrow's name, type and sentence
    // (19644 + 170 = 19814); 175991 + 170 = 176161. Prose grew by 120 bytes, 96522 + 120 = 96642.
    // Remeasured on 0a0e48b1 (2026-12-20, same runtime) after compacting edit_metadata catalogue
    // prose without losing facts: 52 tools, 175982 bytes; prose 96463; structure 79519. Only
    // edit_metadata shrank: 19814 -> 19635 (-179); 176161 - 179 = 175982. Its record is now
    // genuinely below the historical 19690 disclosure baseline (19635 < 19690).
    // Remeasured on 5473aa94 (2026-12-20, same runtime): 52 tools, 175974 bytes; prose 96455;
    // structure 79519. Only external_object_workshop shrank: 2768 -> 2760 (-8);
    // 175982 - 8 = 175974.
    private static final int DOCUMENT_BUDGET = 175974;

    /**
     * The sum of the readable text of every contract-bearing {@code operation=help topic=<operation>}
     * answer, in UTF-8 bytes.
     * <p>
     * The catalogue is not the only place a contract is shipped: F6 made each facade hand out the
     * live contract of one operation on request. A prose cut that only moves sentences from
     * {@code tools/list} into that help saves nothing - the client pays for the operation help the
     * moment it asks - so the two halves are held together by this budget. The answer is measured
     * after unwrapping the tool-result envelope, which is what the model reads.
     * </p>
     * <p>
     * The earlier record here claimed the sum was 1921702 bytes both before and after the diet.
     * That comparison is not reliable: the contracts of the in-place operations of infobase_admin
     * print descriptions from the facade schema, and the diet changed them. No "before"
     * measurement of the contracts sum was taken on this branch. The "after" measurement on the
     * merged sprint/1.5 tree at 763b2775 (2026-12-19, same runtime) was 383 contract-bearing
     * operation answers, 1926749 bytes of text.
     * </p>
     * <p>
     * Remeasured on the exact sprint/1.5 base 3a26dfc9 (2026-12-20, same runtime): 383
     * contract-bearing operation answers, 1934518 bytes of text. The count is unchanged; the sum
     * grew by 7769 bytes from the review follow-ups merged after 763b2775. The edit_metadata help
     * gained the rename preview and nested child address contract (objectFqn, confirm and the
     * delete_metadata_object and rename_metadata_object descriptions); the infobase_admin help
     * gained extensionOnly and the update scope sentences, which also stand in the DatabaseUpdater
     * schema its contracts print; the extension_workshop help gained the export_extension text
     * saying the .cfe is read from the project's infobase and how update_database reaches it.
     * The cap follows that measurement; the count stays 383.
     * </p>
     * <p>
     * Raised to 1934870 on the integration of 97f04fde (2026-12-20, same runtime): 383
     * contract-bearing operation answers, 1934870 bytes of text. The extension_workshop help
     * gained the export_extension projectName rule (+403 bytes: the base configuration project
     * whose infobase is read must be named, not the extension project itself). The infobase_admin
     * help shortened the update scope sentence in its rules and help text (-51 bytes: "updates
     * every extension project" replaces the updateInfobase call wording). Net +352 bytes; the
     * count stays 383. tools/list and its parameter prose were measured again on the merged tree
     * and stayed within their existing caps (175991 and 96522 bytes).
     * </p>
     * <p>
     * Remeasured on the merged tree 7956ec3a (2026-12-20, same runtime) after
     * fix/review-notes-a joined: 383 contract-bearing operation answers, 1936108 bytes of text.
     * The count stays 383. Growth over 1934870 is 1238 bytes: auto_borrow adds its sentence to
     * the edit_metadata contracts (+542), and self_upkeep's version argument adds its contract
     * text to project_admin (+696); 1934870 + 542 + 696 = 1936108. tools/list measured 176161
     * bytes and its parameter prose 96642 bytes on the same tree.
     * </p>
     * <p>
     * Remeasured on 0a0e48b1 (2026-12-20, same runtime) after compacting edit_metadata catalogue
     * prose: 383 contract-bearing operation answers, 1934550 bytes of text. The edit_metadata
     * contracts shrank by 1558 bytes (774260 -> 772702); 1936108 - 1558 = 1934550. The count
     * stays 383. tools/list measured 175982 bytes and its parameter prose 96463 bytes on the
     * same tree.
     * </p>
     * <p>
     * Remeasured on 3248e751 with the self_upkeep help corrections (2026-12-20, same runtime): 383
     * contract-bearing operation answers, 1934652 bytes of text. project_admin grew by 102 bytes
     * (16754 -> 16856) because SelfUpkeepTool's action argument now states the manual-check
     * preconditions; the other 17 facades are unchanged. tools/list and its parameter prose did
     * not move.
     * </p>
     */
    // F92 adds one measured 3,053-byte per-operation contract including the event hint; tools/list does not get more room.
    private static final int HELP_CONTRACTS_BUDGET = 1934652 + 3053;

    /**
     * The number of operation topics that answered with a structured contract in the merged-tree
     * measurement. A cut in this number means a contract was withdrawn rather than shortened, and
     * the sum above would drop without anything having become cheaper for a caller who asks.
     */
    private static final int HELP_CONTRACTS = 384;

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
    public void noToolIsHeavierThanItsBudgetAndTheDocumentFitsToo() throws IOException
    {
        Map<String, Integer> weights = weighEveryTool();
        assertFalse("tools/list answered with no tools at all", weights.isEmpty()); //$NON-NLS-1$

        List<String> grown = new ArrayList<>();
        int document = 0;
        for (Map.Entry<String, Integer> entry : weights.entrySet())
        {
            document += entry.getValue().intValue();
            Integer budget = BUDGETS.get(entry.getKey());
            if (budget == null)
            {
                // A tool nobody weighed yet: recorded rather than waved through, so the budget
                // file keeps up with the catalogue.
                grown.add(entry.getKey() + " is not in the budget (" + entry.getValue() //$NON-NLS-1$
                    + " bytes) - add it"); //$NON-NLS-1$
            }
            else if (entry.getValue().intValue() > budget.intValue() + HEADROOM)
            {
                grown.add(entry.getKey() + " grew to " + entry.getValue() + " bytes, past " //$NON-NLS-1$ //$NON-NLS-2$
                    + budget + " + " + HEADROOM); //$NON-NLS-1$
            }
        }
        assertTrue(String.join("\n", grown), grown.isEmpty()); //$NON-NLS-1$
        assertTrue("tools/list weighs " + document + " bytes, past " + DOCUMENT_BUDGET //$NON-NLS-1$ //$NON-NLS-2$
            + "; per tool: " + new TreeMap<>(weights), //$NON-NLS-1$
            document <= DOCUMENT_BUDGET);
    }

    @Test
    public void everyBudgetedToolIsStillAdvertised() throws IOException
    {
        // The other half of the ratchet. Weight that falls because a tool disappeared from the
        // catalogue is not weight that was saved, and it must not be read as progress.
        Map<String, Integer> weights = weighEveryTool();
        List<String> gone = new ArrayList<>();
        for (String name : BUDGETS.keySet())
        {
            if (!weights.containsKey(name))
            {
                gone.add(name);
            }
        }
        assertTrue("budgeted but no longer advertised: " + String.join(", ", gone), //$NON-NLS-1$ //$NON-NLS-2$
            gone.isEmpty());
    }

    @Test
    public void everyAdvertisedToolStillDeclaresItsParametersWithTypes() throws IOException
    {
        // What the budget must never be met by. A strict client drops a parameter that is not in
        // the schema, so cutting prose is allowed and cutting the parameter, its type or its
        // required flag is not.
        JsonArray tools = askForTools();
        List<String> bare = new ArrayList<>();
        for (JsonElement element : tools)
        {
            JsonObject tool = element.getAsJsonObject();
            JsonObject schema = tool.has("inputSchema") //$NON-NLS-1$
                ? tool.getAsJsonObject("inputSchema") : null; //$NON-NLS-1$
            if (schema == null || !schema.has("properties")) //$NON-NLS-1$
            {
                continue;
            }
            JsonObject properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
            for (Map.Entry<String, JsonElement> property : properties.entrySet())
            {
                JsonObject declared = property.getValue().getAsJsonObject();
                if (!declared.has("type") && !declared.has("enum") && !declared.has("anyOf") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    && !declared.has("oneOf")) //$NON-NLS-1$
                {
                    bare.add(tool.get("name").getAsString() + "." + property.getKey()); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
        assertTrue("parameters advertised without a type: " + String.join(", ", bare), //$NON-NLS-1$ //$NON-NLS-2$
            bare.isEmpty());
    }

    @Test
    public void theHelpContractsIssuedPerOperationAreWeighedToo()
    {
        // The catalogue is only half of what the server hands out for free. F6 answers
        // operation=help topic=<operation> with the live contract of that operation; the text of
        // those answers is the other half. Without this half, moving a paragraph from a schema
        // into per-operation help would lower the list budget while the model still pays it.
        McpToolCatalog registry = McpToolCatalog.getInstance();
        registry.clear();
        new McpHttpEndpoint().registerTools();
        try
        {
            int contracts = 0;
            int bytes = 0;
            Map<String, Integer> perTool = new TreeMap<>();
            for (IMcpTool tool : registry.getAllTools())
            {
                String facadeClass = tool.getClass().getSimpleName();
                if (!OperationParameters.recordsFacade(facadeClass))
                {
                    continue;
                }
                for (String operation : OperationParameters.operationsOf(facadeClass))
                {
                    if ("help".equals(operation)) //$NON-NLS-1$
                    {
                        continue;
                    }
                    Map<String, String> params = new LinkedHashMap<>();
                    params.put("operation", "help"); //$NON-NLS-1$ //$NON-NLS-2$
                    params.put("topic", operation); //$NON-NLS-1$
                    String answer;
                    try
                    {
                        answer = tool.execute(params);
                    }
                    catch (RuntimeException | LinkageError thrown)
                    {
                        // A facade that cannot answer outside the live workspace is not a contract
                        // this budget can weigh; the contract sweep in OperationHelpMatchesTheSchemaTest
                        // is the one that requires every catalogued operation to answer.
                        continue;
                    }
                    String text = helpTextOf(answer);
                    JsonObject contract = text == null ? null : OperationContract.parseFenced(text);
                    // A fenced JSON example in an older help document is not an operation
                    // contract; the contractVersion marker is what tells the two apart.
                    if (contract == null || !contract.has("contractVersion")) //$NON-NLS-1$
                    {
                        continue;
                    }
                    contracts++;
                    int weight = text.getBytes(StandardCharsets.UTF_8).length;
                    bytes += weight;
                    Integer previous = perTool.get(tool.getName());
                    perTool.put(tool.getName(),
                        Integer.valueOf(previous == null ? weight : previous.intValue() + weight));
                }
            }
            assertTrue("the operation help sweep judged " + contracts + " contracts, fewer than the "
                + HELP_CONTRACTS + " measured; a withdrawn contract is not a cheaper one", //$NON-NLS-1$ //$NON-NLS-2$
                contracts >= HELP_CONTRACTS);
            assertTrue("the per-operation help contracts weigh " + bytes + " UTF-8 bytes of text in "
                + contracts + " contracts, past "
                + HELP_CONTRACTS_BUDGET + "; per tool: " + perTool, bytes <= HELP_CONTRACTS_BUDGET); //$NON-NLS-1$
        }
        finally
        {
            registry.clear();
        }
    }

    /**
     * The readable text of a help answer: the text field of a tool-result envelope, or the answer
     * itself when the facade answers in plain markdown. A refused envelope is no contract.
     *
     * @param answer what execute() returned; may be null
     * @return the text, or null when there is none
     */
    private static String helpTextOf(String answer)
    {
        if (answer == null)
        {
            return null;
        }
        String trimmed = answer.stripLeading();
        if (!trimmed.startsWith("{")) //$NON-NLS-1$
        {
            return answer;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(trimmed);
            if (!parsed.isJsonObject())
            {
                return null;
            }
            JsonObject envelope = parsed.getAsJsonObject();
            JsonElement success = envelope.get("success"); //$NON-NLS-1$
            if (success != null && success.isJsonPrimitive() && success.getAsJsonPrimitive().isBoolean()
                && !success.getAsBoolean())
            {
                return null;
            }
            for (String key : new String[] {"text", "help", "message", "body"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {
                JsonElement value = envelope.get(key);
                if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
                {
                    return value.getAsString();
                }
            }
            return null;
        }
        catch (RuntimeException notJson)
        {
            return null;
        }
    }

    private JsonArray askForTools() throws IOException
    {
        if (server == null)
        {
            server = LiveServer.start();
        }
        Map<String, String> headers = LiveServer.headers(
            "Content-Type", "application/json", //$NON-NLS-1$ //$NON-NLS-2$
            "Accept", "application/json", //$NON-NLS-1$ //$NON-NLS-2$
            "Authorization", server.bearer()); //$NON-NLS-1$
        LiveServer.Response answer = server.request("POST", "/mcp", headers, //$NON-NLS-1$ //$NON-NLS-2$
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"); //$NON-NLS-1$
        JsonObject document = JsonParser.parseString(answer.body).getAsJsonObject();
        return document.getAsJsonObject("result").getAsJsonArray("tools"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private Map<String, Integer> weighEveryTool() throws IOException
    {
        Map<String, Integer> weights = new HashMap<>();
        for (JsonElement element : askForTools())
        {
            JsonObject tool = element.getAsJsonObject();
            weights.put(tool.get("name").getAsString(), //$NON-NLS-1$
                Integer.valueOf(tool.toString().getBytes(StandardCharsets.UTF_8).length));
        }
        return weights;
    }

    /**
     * What each advertised tool weighed when the budget was written, in UTF-8 bytes.
     * <p>
     * Measured on a running server, not estimated. A number here only ever goes down: lowering one
     * after a cut is what holds the ground, and raising one is a decision with a reason in the
     * commit that does it.
     * </p>
     */
    private static final Map<String, Integer> BUDGETS = new HashMap<>();

    static
    {
        // Remeasured on 3a26dfc9: 19644 bytes (was 19412, +232) for the rename preview and
        // nested child address descriptions in the schema. Remeasured on the merged tree
        // 7956ec3a: 19814 bytes, +170 for auto_borrow's name, type and sentence. After compacting
        // the catalogue prose on 0a0e48b1: 19635 bytes (-179), below the historical 19690 baseline.
        BUDGETS.put("edit_metadata", Integer.valueOf(19635)); //$NON-NLS-1$
        // git: the repository answers inside the IDE through the JGit that EDT ships - status,
        // branches and log carry the work tree, the index and the recent history, so a caller
        // never rebuilds what git already knows from the disk state.
        // Grown to 1330 for the commit operation: staging by name and a refusal for a blanket
        // add is the whole point of having git inside the IDE, and the schema is where a client
        // learns that.
        // Grown to 4040 for show_file_changes and revert_file (the file path, the two revisions,
        // the line-or-method granularity, the dry-run flag, the file limit, the line endings) and
        // for create_merge_restore_point and restore_merge_point with pointId (measured 29.09: 4040).
        // Remeasured on the merged sprint/1.5 tree at 763b2775: 3770 bytes (was 3736).
        BUDGETS.put("git", Integer.valueOf(3770)); //$NON-NLS-1$
        // Cut from 10227 by the tools/list prose pass. Measured 31.10: 5571.
        BUDGETS.put("compare_three_way", Integer.valueOf(5571)); //$NON-NLS-1$
        // Measured: insights occupies 8998 UTF-8 bytes.
        BUDGETS.put("insights", Integer.valueOf(8693)); //$NON-NLS-1$
        // Raised from 8523 to 9341 for reportAffectedSettings: removing a dataset, a field or a
        // parameter lists the settings that still reference it, and the schema says so.
        BUDGETS.put("dcs_workshop", Integer.valueOf(8798)); //$NON-NLS-1$
        BUDGETS.put("code_search", Integer.valueOf(4328)); //$NON-NLS-1$
        // Raised by 787 for runMode and clientType on start_client: a configuration on ordinary
        // forms starts under the thick client in the ordinary run mode, and the caller names both.
        // Raised by 707 for register_infobase: an existing infobase is registered in EDT's list
        // and bound to the project in one call, and the facade's schema is where a client learns
        // the operation and its two new arguments exist. And by 407 for the dump-info work: the
        // syncOperation value rebuild_dump_info, the rebuild's wait budget, the format override.
        // Raised to the measured 9864 for the data-loss protection of update_database and
        // inspect_database_sync: protectData now says the comparison is made before the update
        // starts and answers dataLossTables, acceptDataLoss says what it carries through, and the
        // facade's help names acceptDataLoss beside protectData (measured 29.09). The two snapshot
        // operations add backupTo and name themselves for path, timeoutSeconds, runKey and cancel,
        // and retrieve_database_changes adds the operation, replaceLocal, markSynchronized and the
        // pending wait the schema describes. And for verifyInfobaseContent and the sentence that
        // a load marks the stored copy. Raised for the sentence that a load names the stored copy
        // when the mark could not be written. Measured 29.09: 12539. Raised from 12539 to 12789
        // for excludeEvents: the declaration on the facade schema and the sentence that says a
        // name or its start may be given and that the exclusion runs before the limit. Measured
        // 14.10: 12789.
        // Remeasured on 3a26dfc9: 10528 bytes (was 10132, +396) for extensionOnly, its sentence
        // and the update scope sentences; 344 of the bytes are parameter prose.
        BUDGETS.put("infobase_admin", Integer.valueOf(10528)); //$NON-NLS-1$
        // Cut from 6887 by the same pass. Measured 31.10: 5851.
        // Raised from 5851 to 6633 for the copy mode and the snapshot guard: sourceProjectName,
        // sourceModulePath and methodNames declare what a copy names, and expectedRevisionDigest makes
        // the next edit refuse a module that changed. A client that cannot see them cannot use
        // either capability (measured 11.12: 6633).
        // Raised to 6645 by the rename of that guard's argument: the tool description, the property
        // name and the sentence naming it grow the entry by 12 bytes, counted off the edited text
        // with no other entry touched.
        BUDGETS.put("write_module_source", Integer.valueOf(6653)); //$NON-NLS-1$
        // Raised by 1803 for export_database_configuration and export_database_extension: the
        // guarded .cf/.cfe dumps declare overwrite and allowOutOfSync in the schema, and the
        // description says an old file can never pass as the result (measured 28.09: 7748).
        // Lowered to 6753 by the prose cut: the operation list left the tool description and
        // the schema prose lost its repetitions of the delegate schemas the per-operation help
        // renders. Measured 01.11: 6753.
        // Raised from 6753 to 6777: export_object's outputPath names the auto-detected kind
        // branch again - the extension decides, or the kind is auto-detected. Measured 01.11:
        // 6777.
        BUDGETS.put("config_io", Integer.valueOf(6253)); //$NON-NLS-1$
        // Raised from 5405 by 1755 for the ten list-action arguments, one sentence each, and the
        // sentence in the tool's own description that names the way they compose an action.
        // Raised from 7160 to 7834 for the sentence that a timeout held by a 1C window returns
        // blockingWindows (title, texts, buttons, imageFile) and does not ask to raise the
        // deadline. Measured 29.09: 7834.
        BUDGETS.put("vanessa", Integer.valueOf(6366)); //$NON-NLS-1$
        // Remeasured on the merged sprint/1.5 tree at 763b2775: 4700 bytes (was 4427).
        BUDGETS.put("extension_workshop", Integer.valueOf(4700)); //$NON-NLS-1$
        // Raised from 5400 for startupOption: the startup string is how an object opened at
        // startup receives its parameters, and the test runners already pass theirs the same way.
        // Raised by 1073 for runMode and clientType on launch, the same two arguments start_client
        // takes, so a debug launch of a configuration on ordinary forms opens the same client.
        // Raised by 840 for breakpointEnabled on set_breakpoint_state and replaceModuleSet on
        // add_breakpoint, and for the two operation names the facade description and help now carry
        // (measured 29.09: 7998).
        BUDGETS.put("launch_debugger", Integer.valueOf(6859)); //$NON-NLS-1$
        // The entry names the operations and the model; what each argument takes is the schema's
        // to say. Measured 05.10, with the column operations beside the row ones: 8769.
        BUDGETS.put("mxl_workshop", Integer.valueOf(7613)); //$NON-NLS-1$
        BUDGETS.put("diagnostics", Integer.valueOf(3728)); //$NON-NLS-1$
        BUDGETS.put("project_admin", Integer.valueOf(3219)); //$NON-NLS-1$
        BUDGETS.put("edit_form", Integer.valueOf(3370)); //$NON-NLS-1$
        // First weigh of cluster_admin: six operations, the tree the read answers, the two places
        // a create hangs a cluster, the move's model check, and the dry run that passes the same
        // door as the delete itself.
        BUDGETS.put("cluster_admin", Integer.valueOf(2427)); //$NON-NLS-1$
        BUDGETS.put("external_data_source_workshop", Integer.valueOf(3144)); //$NON-NLS-1$
        BUDGETS.put("support_registry", Integer.valueOf(2904)); //$NON-NLS-1$
        BUDGETS.put("xdto_workshop", Integer.valueOf(2765)); //$NON-NLS-1$
        // Remeasured on 5473aa94 (2026-12-20): the synonym argument description is 8 bytes
        // shorter (2768 -> 2760) after it began naming the parent configuration language.
        BUDGETS.put("external_object_workshop", Integer.valueOf(2760)); //$NON-NLS-1$
        BUDGETS.put("docs_lookup", Integer.valueOf(2540)); //$NON-NLS-1$
        BUDGETS.put("validate_query", Integer.valueOf(2080)); //$NON-NLS-1$
        // Measured 24.11: the module query scanner joined BSL_CODE.
        BUDGETS.put("validate_module_queries", Integer.valueOf(1443)); //$NON-NLS-1$
        // Measured 24.11: guarded method removal joined BSL_CODE.
        BUDGETS.put("remove_method", Integer.valueOf(2168)); //$NON-NLS-1$
        // Raised from 2395 to 2639 for reuseRecent, its sentence, and the sentences that say the
        // infobase is updated before the launch and that a refused update starts nothing. The two
        // hidden aliases carry the same declarations and are not weighed: tools/list under the
        // default preset does not advertise them. Measured 29.09: 2639.
        // And to 3366 for yaxunitUnsafeMode, which a caller has to read before installYaxunit lowers
        // the two safety flags of the extension, and for the sentence that says an unnamed update
        // is dropped under a preset that disabled update_database. Measured 08.10: 3366.
        // And to 3530 for the sentence on tests that a name in tests or modules the report of the
        // run lacks is a discrepancy, not a pass: the schema is where a caller learns that before
        // it reads a pass. Measured 14.10: 3530.
        BUDGETS.put("yaxunit_tests", Integer.valueOf(3024)); //$NON-NLS-1$
        // Raised from 2295 by 713: the audit advertises scope, moduleFqn, methodName and
        // subsystemName, one sentence each. The sentences that say which combination is a walk
        // and which is a refusal live in operation help, not in this schema. 3008 is what remains
        // after that move (the four sentences are 235 bytes; the rest is the properties themselves).
        // Raised from 3008 to 3274 for the complete orphan mode contract and apply property.
        BUDGETS.put("security_audit", Integer.valueOf(3191)); //$NON-NLS-1$
        BUDGETS.put("code_review", Integer.valueOf(2289)); //$NON-NLS-1$
        BUDGETS.put("find_dead_code", Integer.valueOf(1947)); //$NON-NLS-1$
        BUDGETS.put("diff_module", Integer.valueOf(2260)); //$NON-NLS-1$
        BUDGETS.put("get_metadata_objects", Integer.valueOf(1882)); //$NON-NLS-1$
        BUDGETS.put("workspace_marks", Integer.valueOf(1764)); //$NON-NLS-1$
        // First weigh of tag_admin: five operations, the tag node each answer carries, and
        // the two places the refusals are named. Measured 08.10: 2904.
        BUDGETS.put("tag_admin", Integer.valueOf(2508)); //$NON-NLS-1$
        // Raised from 1748 to 2266 for the render-mode contract on get_form_screenshot: the
        // description now names the mode the picture comes from, the resource name that carries
        // it, and the VM option that gives EDT an offscreen buffer when it is missing; the
        // savePath sentence names renderMode and renderModeDetail.
        // Raised from 2266 to 2951 for get_form_screenshot, as measured on this branch: a frame one
        // colour covers 99 per cent of is refused rather than returned - that is what the window
        // capture of a rectangle mostly off the display came back as - and the description now says
        // the copy can come back empty on some sessions and is then refused. The entry is 2951 bytes
        // of the Canonical document; the earlier note that it had grown to 2793 inside the old
        // budget plus headroom was read off this same measurement, so the growth since the window
        // capture joined is recorded here rather than left to the document total.
        BUDGETS.put("get_form_screenshot", Integer.valueOf(2836)); //$NON-NLS-1$
        // Raised from 1673 to 1937 for excludeEvents on read_event_log: the declaration and the
        // sentence that says a name or its start may be given, and that the exclusion runs
        // before the limit. Measured 14.10: 1937.
        BUDGETS.put("read_event_log", Integer.valueOf(2048)); //$NON-NLS-1$
        BUDGETS.put("get_metadata_details", Integer.valueOf(1693)); //$NON-NLS-1$
        BUDGETS.put("copy_object", Integer.valueOf(1458)); //$NON-NLS-1$
        BUDGETS.put("get_form_structure", Integer.valueOf(1439)); //$NON-NLS-1$
        BUDGETS.put("marker_corrections", Integer.valueOf(1356)); //$NON-NLS-1$
        BUDGETS.put("ai_context", Integer.valueOf(1313)); //$NON-NLS-1$
        BUDGETS.put("list_modules", Integer.valueOf(1290)); //$NON-NLS-1$
        BUDGETS.put("dcs_search", Integer.valueOf(1236)); //$NON-NLS-1$
        BUDGETS.put("read_method_source", Integer.valueOf(1389)); //$NON-NLS-1$
        BUDGETS.put("generate_event_handlers", Integer.valueOf(968)); //$NON-NLS-1$
        BUDGETS.put("read_module_source", Integer.valueOf(932)); //$NON-NLS-1$
        BUDGETS.put("get_module_structure", Integer.valueOf(898)); //$NON-NLS-1$
        BUDGETS.put("get_command_interface", Integer.valueOf(870)); //$NON-NLS-1$
        BUDGETS.put("self_status", Integer.valueOf(842)); //$NON-NLS-1$
        BUDGETS.put("code_template", Integer.valueOf(826)); //$NON-NLS-1$
        // First weigh of naparnik: status, help and probe. Raised by 122 for the sentence that
        // keeps service knowledge-base reads (mcp__knowledge-hub__ Search_, Fetch_, Diff_ or
        // Get_) in the read set. The sentence is the tool description.
        BUDGETS.put("naparnik", Integer.valueOf(2165)); //$NON-NLS-1$
        BUDGETS.put("get_mcp_history", Integer.valueOf(1032)); //$NON-NLS-1$
        BUDGETS.put("get_edt_version", Integer.valueOf(203)); //$NON-NLS-1$
    }
}
