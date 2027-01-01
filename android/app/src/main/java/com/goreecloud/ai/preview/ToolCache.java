package com.goreecloud.ai.preview;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Answers of tools that only look something up, for a short time, so that the same question is not asked twice. In
 * memory only. Something that changes things is never kept, and after it nothing that was kept counts any more.
 */
final class ToolCache {
    static final int MAX_BYTES = 4_000_000;
    static final class Kept { final String answer; final long at; Kept(String answer, long at) { this.answer = answer; this.at = at; } }
    private final LinkedHashMap<String, Kept> all = new LinkedHashMap<>(16, .75f, true);
    private int bytes;

    static String key(long project, long account, McpTool tool, Map<String, Object> arguments) { return project + "\n" + account + "\n" + tool.print + "\n" + Json.write(arguments); }

    synchronized Kept find(String key, int minutes, long now) {
        Kept one = all.get(key);
        return one == null || minutes <= 0 || now < one.at || now - one.at > minutes * 60_000L ? null : one;
    }
    synchronized void keep(String key, String answer, long now) {
        drop(key);
        int size = size(key, answer); if (size > MAX_BYTES / 4) return;
        all.put(key, new Kept(answer, now)); bytes += size;
        for (Iterator<Map.Entry<String, Kept>> oldest = all.entrySet().iterator(); bytes > MAX_BYTES && oldest.hasNext(); ) { Map.Entry<String, Kept> one = oldest.next(); bytes -= size(one.getKey(), one.getValue().answer); oldest.remove(); }
    }
    private void drop(String key) { Kept old = all.remove(key); if (old != null) bytes -= size(key, old.answer); }
    private static int size(String key, String answer) { return 2 * (key.length() + answer.length()); }

    /** Everything, or what one project kept. */
    synchronized void clear() { all.clear(); bytes = 0; }
    synchronized void clear(long project) { for (String key : new java.util.ArrayList<>(all.keySet())) if (key.startsWith(project + "\n")) drop(key); }
    synchronized int size(long project) { int sum = 0; for (Map.Entry<String, Kept> one : all.entrySet()) if (one.getKey().startsWith(project + "\n")) sum += size(one.getKey(), one.getValue().answer); return sum; }
}
