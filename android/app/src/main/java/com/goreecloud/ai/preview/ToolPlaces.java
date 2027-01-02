package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Where each tool account is on: in chats that belong to no project, and in each project that the person turned it on for.
 * Every account is offered in every project and is off there at first. What is not known is off.
 */
final class ToolPlaces {
    /** Chats that belong to no project. */
    static final long CHATS = 0;
    static final ToolPlaces NOWHERE = new ToolPlaces(new TreeMap<>());
    /** The places of each account. */
    private final Map<Long, Set<Long>> on;

    private ToolPlaces(Map<Long, Set<Long>> on) { this.on = on; }
    private Map<Long, Set<Long>> copy() { Map<Long, Set<Long>> to = new TreeMap<>(); on.forEach((id, all) -> to.put(id, new TreeSet<>(all))); return to; }

    /** [project] is [CHATS] for a chat outside of projects. */
    boolean uses(long account, long project) { Set<Long> all = on.get(account); return all != null && all.contains(project); }
    Set<Long> of(long account) { return new TreeSet<>(on.getOrDefault(account, new TreeSet<>())); }

    ToolPlaces turn(long account, long project, boolean now) { Set<Long> all = of(account); if (now) all.add(project); else all.remove(project); return only(account, all); }
    /** Exactly these places. */
    ToolPlaces only(long account, Set<Long> places) { Map<Long, Set<Long>> next = copy(); next.put(account, new TreeSet<>(places)); return new ToolPlaces(next); }

    /** Without what is gone. An account whose last project is gone is used nowhere, not everywhere. */
    ToolPlaces keepOnly(Set<Long> accountsHere, Set<Long> projectsHere) {
        Map<Long, Set<Long>> next = copy(); Set<Long> places = new TreeSet<>(projectsHere); places.add(CHATS);
        next.keySet().retainAll(accountsHere); next.values().forEach(all -> all.retainAll(places));
        return new ToolPlaces(next);
    }

    String write() {
        Map<String, Object> plain = new LinkedHashMap<>(), all = new LinkedHashMap<>();
        on.forEach((id, places) -> { List<Object> one = new ArrayList<>(); places.forEach(each -> one.add(String.valueOf(each))); plain.put(String.valueOf(id), one); });
        all.put("on", plain); return Json.write(all);
    }

    private static Map<Long, Set<Long>> numbers(Object from) {
        Map<Long, Set<Long>> to = new TreeMap<>();
        for (Map.Entry<String, Object> one : Json.object(from).entrySet()) { Set<Long> all = new TreeSet<>(); for (Object each : (List<?>) one.getValue()) all.add(Long.parseLong((String) each)); to.put(Long.parseLong(one.getKey()), all); }
        return to;
    }

    /** Something unreadable is refused, because it may have held a limit. [here] are all accounts there are; only what builds up to 36 kept needs it. */
    static ToolPlaces read(String kept, Set<Long> here) {
        try {
            Map<String, Object> all = kept == null ? new LinkedHashMap<>() : Json.object(kept);
            if (all.containsKey("on")) return new ToolPlaces(numbers(all.get("on")));
            if (kept != null && !(all.containsKey("accounts") && all.containsKey("projects"))) throw new IllegalArgumentException("Nothing known");
            return before(kept == null ? new TreeMap<>() : numbers(all.get("accounts")), kept == null ? new TreeMap<>() : numbers(all.get("projects")), here);
        } catch (RuntimeException odd) { throw new IllegalArgumentException("Where tools may be used could not be read"); }
    }

    /**
     * Builds up to 36 had accounts that were on in every chat and so in every project, [limited] ones with their projects, and
     * projects that [chose] their accounts. Chats stay as they were. A project keeps what was turned on for it by hand, and
     * nothing that was only on because it was on everywhere.
     */
    private static ToolPlaces before(Map<Long, Set<Long>> limited, Map<Long, Set<Long>> chose, Set<Long> here) {
        Map<Long, Set<Long>> to = new TreeMap<>();
        for (long account : here) {
            Set<Long> places = new TreeSet<>();
            if (limited.containsKey(account)) places.addAll(limited.get(account)); else places.add(CHATS);
            chose.forEach((project, all) -> { if (all.contains(account)) places.add(project); });
            to.put(account, places);
        }
        return new ToolPlaces(to);
    }

    @Override public boolean equals(Object other) { return other instanceof ToolPlaces && ((ToolPlaces) other).on.equals(on); }
    @Override public int hashCode() { return on.hashCode(); }
}
