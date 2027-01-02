package com.goreecloud.ai.preview;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class ToolRiskTest {
    private static McpTool tool(String name, String about, boolean reads, String... inputs) {
        StringBuilder fields = new StringBuilder(); for (String one : inputs) fields.append(fields.length() == 0 ? "" : ",").append("\"").append(one).append("\":{\"type\":\"string\"}");
        return new McpTool(name, null, about, "{\"type\":\"object\",\"properties\":{" + fields + "}}", reads);
    }
    private static void all(ToolRisk risk, ToolService service, String... names) { for (String one : names) assertEquals(one, risk, ToolRisk.of(tool(one, "", false), service)); }

    @Test public void theToolsOfTheServicesThisAppKnowsFallWhereAPersonWouldPutThem() {
        all(ToolRisk.LOW, ToolService.GITHUB, "get_file_contents", "list_commits", "search_code", "issue_read", "pull_request_read", "get_me", "list_workflow_runs", "get_latest_release", "list_tags");
        all(ToolRisk.MEDIUM, ToolService.GITHUB, "issue_write", "add_issue_comment", "create_branch", "update_pull_request", "create_repository");
        all(ToolRisk.HIGH, ToolService.GITHUB, "merge_pull_request", "push_files", "create_or_update_file", "fork_repository", "request_copilot_review", "create_release", "add_collaborator", "close_issue");
        all(ToolRisk.CRITICAL, ToolService.GITHUB, "delete_file", "actions_run_trigger", "run_secret_scanning", "sub_issue_remove");
        all(ToolRisk.LOW, ToolService.GMAIL, "search_threads", "get_message", "list_labels");
        all(ToolRisk.MEDIUM, ToolService.GMAIL, "create_draft", "label_message", "update_label", "mark_as_read", "change_event");
        all(ToolRisk.HIGH, ToolService.GMAIL, "send_message", "forward", "reply", "trash_thread");
        all(ToolRisk.CRITICAL, ToolService.GMAIL, "delete_draft");
        all(ToolRisk.LOW, ToolService.DESKTOP, "read_file", "list_directory", "start_search", "read_process_output", "get_config", "list_processes");
        all(ToolRisk.HIGH, ToolService.DESKTOP, "write_file", "edit_block", "create_directory", "move_file", "set_config_value");
        all(ToolRisk.CRITICAL, ToolService.DESKTOP, "start_process", "interact_with_process", "kill_process", "force_terminate");
        all(ToolRisk.CRITICAL, ToolService.CLOUDFLARE, "execute"); all(ToolRisk.LOW, ToolService.CLOUDFLARE, "search");
        all(ToolRisk.LOW, ToolService.MESH, "find", "read", "more", "spec"); all(ToolRisk.HIGH, ToolService.MESH, "act");
    }

    @Test public void aDoubtCountsAsMoreRisk() {
        all(ToolRisk.HIGH, null, "act", "x1", "sync", "do_it");
        // Saying that it only reads does not make up for what its name says.
        assertEquals(ToolRisk.CRITICAL, ToolRisk.of(tool("delete_everything", "Only looks", true), null)); assertEquals(ToolRisk.HIGH, ToolRisk.of(tool("send_report", "", true), null));
        assertEquals(ToolRisk.LOW, ToolRisk.of(tool("weather", "", true), null)); assertEquals(ToolRisk.HIGH, ToolRisk.of(tool("weather", "", false), null));
        // A word that often looks something up does not count when it is only a thing.
        all(ToolRisk.HIGH, null, "post_status", "share_list", "deploy_preview"); all(ToolRisk.CRITICAL, null, "run_query", "clear_history", "fetch_and_run_script", "start_check");
        assertEquals("it takes code", ToolRisk.HIGH, ToolRisk.of(tool("search", "", true, "code"), ToolService.CLOUDFLARE)); assertEquals(ToolRisk.LOW, ToolRisk.of(new McpTool("events", "Look up events", "", "{\"type\":\"object\"}", false), null));
        // The name is harmless, the title is not.
        assertEquals(ToolRisk.CRITICAL, ToolRisk.of(new McpTool("t7", "Erase a disk", "", "{\"type\":\"object\"}", true), null));
        assertEquals("written in one word", ToolRisk.CRITICAL, ToolRisk.of(tool("deleteProject", "", false), null));
        assertEquals("it may reach any address", ToolRisk.HIGH, ToolRisk.of(tool("get_page", "", true, "url"), null)); assertEquals(ToolRisk.LOW, ToolRisk.of(tool("get_page", "", true, "name"), null));
        assertEquals(ToolRisk.HIGH, ToolRisk.of(tool("update_note", "This cannot be undone.", false), null)); assertEquals(ToolRisk.HIGH, ToolRisk.of(tool("get_link", "Permanently moves it", false), null));
    }

    @Test public void oneChoiceAllowsUpToItsRiskAndNothingAbove() {
        for (ToolRisk tool : ToolRisk.values()) {
            assertEquals(McpTool.Permission.ASK, ToolRisk.under(null, tool));
            for (ToolRisk chosen : ToolRisk.values()) assertEquals(chosen + " " + tool, tool.ordinal() <= chosen.ordinal() ? McpTool.Permission.ALWAYS : McpTool.Permission.ASK, ToolRisk.under(chosen, tool));
        }
    }

    @Test public void whatWasSetOtherwiseIsCountedExceptNever() {
        List<McpTool.Saved> tools = new ArrayList<>(Arrays.asList(new McpTool.Saved(tool("list_sites", "", true), McpTool.Permission.ALWAYS, false), new McpTool.Saved(tool("send_mail", "", false), McpTool.Permission.ASK, false),
                new McpTool.Saved(tool("delete_site", "", false), McpTool.Permission.NEVER, false)));
        assertEquals(0, ToolRisk.differ(tools, ToolRisk.LOW, null)); assertEquals(1, ToolRisk.differ(tools, null, null)); assertEquals(1, ToolRisk.differ(tools, ToolRisk.CRITICAL, null));
        tools.add(new McpTool.Saved(tool("get_site", "", true), McpTool.Permission.ASK, true)); assertEquals("a changed tool asks again", 1, ToolRisk.differ(tools, ToolRisk.LOW, null));
    }
}
