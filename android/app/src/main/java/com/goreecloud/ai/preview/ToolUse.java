package com.goreecloud.ai.preview;

/** What happened when a model wanted a tool. Kept with the reply so it can always be checked later. */
final class ToolUse {
    static final int MAX = 32, MAX_WORDS = 4_096;
    enum Outcome {
        ONCE("allowed once"), ALWAYS("always allowed"), NOT_NOW("you chose Not now"), NEVER("never allowed"), FAILED("no usable answer"), REFUSED("not sent");
        final String said;
        Outcome(String said) { this.said = said; }
    }
    final String server, tool, sent, got;
    final Outcome outcome;
    final long at;
    /** The tool answered but said it could not do it. */
    final boolean problem;

    ToolUse(String server, String tool, Outcome outcome, String sent, String got, boolean problem, long at) {
        this.server = McpTool.line(server, 80); this.tool = McpTool.line(tool, 80);
        if (this.server.isEmpty() || this.tool.isEmpty() || at < 0) throw new IllegalArgumentException("Invalid tool use");
        this.outcome = outcome; this.at = at; this.problem = problem;
        this.sent = cut(sent); this.got = cut(got);
    }

    /** True when the server was asked. It may have acted even when no answer came back. */
    boolean reached() { return outcome == Outcome.ONCE || outcome == Outcome.ALWAYS || outcome == Outcome.FAILED; }

    int size() { return OpenRouterHistory.size(server) + OpenRouterHistory.size(tool) + OpenRouterHistory.size(sent) + OpenRouterHistory.size(got); }

    private ToolUse without() { return new ToolUse(server, tool, outcome, "", "(too long to keep)", problem, at); }

    /** Every use stays listed. The longest details go first when together they are too much to keep. */
    static java.util.List<ToolUse> fit(java.util.List<ToolUse> uses, int limit) {
        java.util.List<ToolUse> kept = new java.util.ArrayList<>(uses.subList(0, Math.min(uses.size(), MAX)));
        while (true) {
            int total = 0, longest = 0;
            for (int i = 0; i < kept.size(); i++) { total += kept.get(i).size(); if (kept.get(i).size() > kept.get(longest).size()) longest = i; }
            if (total <= limit) return kept;
            kept.set(longest, kept.get(longest).without());
        }
    }

    private static String cut(String text) {
        String clean = McpTool.clean(text, MAX_WORDS);
        return clean.length() < MAX_WORDS ? clean : clean.substring(0, MAX_WORDS - 20) + "\n(shortened)";
    }
}
