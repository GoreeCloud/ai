package com.goreecloud.ai.preview;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * How much harm a tool could do, so that one choice can cover all tools of an account. It is worked out on the phone from what
 * the service says about the tool. A service can be wrong, so a doubt always counts as more risk, and a tool that says too
 * little about itself is HIGH. The person decides what this is used for: without a choice, every tool asks.
 */
enum ToolRisk {
    /** Looks something up. */
    LOW("Low risk", "Looks things up. Everything else asks"),
    /** Adds or changes something. */
    MEDIUM("Medium risk", "Also adds and changes things, such as an issue or a note"),
    /** What others see, what leaves this account, or a computer's files. */
    HIGH("High risk", "Also sends, publishes and merges what others can see"),
    /** Gone for good, commands, money, or who may do what. */
    CRITICAL("Critical risk", "Everything, also deleting and running commands");

    final String label, about;
    ToolRisk(String label, String about) { this.label = label; this.about = about; }

    /** [chosen] is null for asking every time. */
    static McpTool.Permission under(ToolRisk chosen, ToolRisk tool) { return chosen != null && tool.compareTo(chosen) <= 0 ? McpTool.Permission.ALWAYS : McpTool.Permission.ASK; }

    private static Set<String> set(String words) { return new HashSet<>(Arrays.asList(words.split(" "))); }
    private static final Set<String>
            /** Only as the first word: "list_posts" looks something up, "share_list" does not. */
            LOOKS = set("get list search find fetch read view show query look lookup describe count check compare browse explain"),
            /** Names that say it as a whole. */
            WHOLE = set("more spec info status help docs history preview start_search stop_search"),
            /** These mean it whatever else the name says. */
            GONE = set("clear delete deletes remove removes destroy drop purge wipe erase execute exec eval shell kill terminate shutdown reboot uninstall sudo grant revoke password passwords secret secrets pay buy purchase checkout"),
            /** These are often only things: "list_commands" looks something up, "run_command" does not. */
            ORDERS = set("run runs command commands script scripts process start stop restart install trigger admin administrator role roles permission permissions token tokens key keys format reset force payment payments order orders code"),
            SENDS = set("send sends publish publishes merge merges push pushes forward upload uploads invite submit"),
            /** Only as the first word: "close_issue" does it, "update_closed_list" does not. */
            DOES = set("post reply respond share deploy release transfer move approve close cancel trash fork request archive"),
            /** What touches these is seen by others or lets others in. */
            OTHERS = set("release releases deploy deployment deployments public visibility member members access collaborator collaborators share shared"),
            CHANGES = set("change create creates add adds update updates edit edits set sets write writes rename mark marks apply save modify replace insert append label unlabel unmark untrash draft drafts assign unassign comment star unstar enable disable open reopen subscribe"),
            FILES = set("file files"), JOINS = set("and then"), OPEN = set("url uri webhook callback code command cmd script sql statement");
    private static final Pattern LASTING = Pattern.compile("permanent|irrevers|can(?:not|'t|\u2019t) be (?:undone|recovered|restored)", Pattern.CASE_INSENSITIVE);

    private static List<String> split(String text) {
        return Arrays.asList(text.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT).replaceAll("^[^a-z0-9]+", "").split("[^a-z0-9]+"));
    }
    private static boolean any(Set<String> words, Set<String> of) { for (String one : words) if (of.contains(one)) return true; return false; }

    /** [service] is null for a server that was added by its address. */
    static ToolRisk of(McpTool tool, ToolService service) {
        List<String> name = split(tool.name), title = split(tool.title);
        Set<String> words = new HashSet<>(name); words.addAll(title);
        String last = name.get(name.size() - 1);
        boolean looks = WHOLE.contains(tool.name.toLowerCase(Locale.ROOT)) || (LOOKS.contains(name.get(0)) || last.equals("read") || last.equals("get")) && !any(words, JOINS);
        if (any(words, GONE) || !looks && any(words, ORDERS)) return CRITICAL;
        boolean changes = any(words, CHANGES);
        ToolRisk risk = any(words, SENDS) || !looks && (DOES.contains(name.get(0)) || any(words, OTHERS)) ? HIGH : changes ? MEDIUM : looks || tool.saysReads || LOOKS.contains(title.get(0)) ? LOW : HIGH;
        // One that may reach any address could carry something out with it, and one that takes code could do anything. A change to a file is not seen in time.
        if (risk == LOW && takesAnything(tool) || risk == MEDIUM && any(words, FILES)) risk = HIGH;
        // On a person's own computers, every change counts.
        if (service == ToolService.DESKTOP && risk == MEDIUM) risk = HIGH;
        return risk.compareTo(HIGH) < 0 && LASTING.matcher(tool.description).find() ? HIGH : risk;
    }

    private static boolean takesAnything(McpTool tool) {
        Object all = Json.object(tool.schema).get("properties");
        if (all instanceof Map) for (String name : Json.object(all).keySet()) if (OPEN.contains(name.toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    /** How many tools are set otherwise than [chosen] would set them. Never is the person's own word and is not counted. */
    static int differ(List<McpTool.Saved> tools, ToolRisk chosen, ToolService service) {
        int all = 0;
        for (McpTool.Saved one : tools) if (one.permission != McpTool.Permission.NEVER && one.permission != under(chosen, of(one.tool, service))) all++;
        return all;
    }
}
