package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Where each tool account may be used. An account is for every chat, or only for projects that were chosen for it. A
 * project uses the same tools as every chat, or only those that were chosen in it. An account that was given to a project
 * is used there, also when the project chose for itself. When in doubt, a tool is not used.
 */
final class ToolPlaces {
    static final ToolPlaces EVERYWHERE = new ToolPlaces(new TreeMap<>(), new TreeMap<>());
    /** Accounts that are not for every chat, with their projects. */
    private final Map<Long, Set<Long>> accounts;
    /** Projects that chose for themselves, with their accounts. */
    private final Map<Long, Set<Long>> projects;

    private ToolPlaces(Map<Long, Set<Long>> accounts, Map<Long, Set<Long>> projects) { this.accounts = accounts; this.projects = projects; }

    private static Map<Long, Set<Long>> copy(Map<Long, Set<Long>> from) { Map<Long, Set<Long>> to = new TreeMap<>(); from.forEach((id, all) -> to.put(id, new TreeSet<>(all))); return to; }
    private static Map<Long, Set<Long>> with(Map<Long, Set<Long>> from, long id, Set<Long> now) { Map<Long, Set<Long>> to = copy(from); if (now == null) to.remove(id); else to.put(id, new TreeSet<>(now)); return to; }

    /** [project] is 0 for a chat outside of projects. */
    boolean uses(long account, long project) {
        Set<Long> chosen = project == 0 ? null : projects.get(project);
        Set<Long> only = accounts.get(account);
        if (chosen != null && (only == null || !only.contains(project))) return chosen.contains(account);
        return only == null || project != 0 && only.contains(project);
    }
    boolean everywhere(long account) { return !accounts.containsKey(account); }
    boolean chooses(long project) { return projects.containsKey(project); }
    Set<Long> projectsOf(long account) { return new TreeSet<>(accounts.getOrDefault(account, new TreeSet<>())); }

    /** Null means every chat. */
    ToolPlaces account(long account, Set<Long> onlyIn) {
        Map<Long, Set<Long>> chose = copy(projects);
        // The newest decision counts. A project that chose for itself does not go on using what was taken from it here.
        if (onlyIn != null) for (Map.Entry<Long, Set<Long>> one : chose.entrySet()) if (onlyIn.contains(one.getKey())) one.getValue().add(account); else one.getValue().remove(account);
        return new ToolPlaces(with(accounts, account, onlyIn), chose);
    }
    /** One more project for an account. One that is for every chat stays so. */
    ToolPlaces give(long account, long project) {
        ToolPlaces next = new ToolPlaces(copy(accounts), copy(projects));
        if (next.accounts.containsKey(account)) next.accounts.get(account).add(project);
        if (next.projects.containsKey(project)) next.projects.get(project).add(account);
        return next;
    }
    /** Null means the same as in chats. */
    ToolPlaces project(long project, Set<Long> only) {
        Map<Long, Set<Long>> given = copy(accounts);
        // Turned off here means off here, also for an account that was given to this project.
        if (only != null) for (Map.Entry<Long, Set<Long>> one : given.entrySet()) if (!only.contains(one.getKey())) one.getValue().remove(project);
        return new ToolPlaces(given, with(projects, project, only));
    }

    /** Without what is gone. A choice that becomes empty stays a choice: it does not turn into "everywhere". */
    ToolPlaces keepOnly(Set<Long> accountsHere, Set<Long> projectsHere) {
        ToolPlaces next = new ToolPlaces(copy(accounts), copy(projects));
        next.accounts.keySet().retainAll(accountsHere); next.projects.keySet().retainAll(projectsHere);
        next.accounts.values().forEach(all -> all.retainAll(projectsHere)); next.projects.values().forEach(all -> all.retainAll(accountsHere));
        return next;
    }

    private static Map<String, Object> plain(Map<Long, Set<Long>> from) { Map<String, Object> to = new LinkedHashMap<>(); from.forEach((id, all) -> { List<Object> one = new ArrayList<>(); all.forEach(each -> one.add(String.valueOf(each))); to.put(String.valueOf(id), one); }); return to; }
    private static Map<Long, Set<Long>> read(Object from) {
        Map<Long, Set<Long>> to = new TreeMap<>();
        for (Map.Entry<String, Object> one : Json.object(from).entrySet()) { Set<Long> all = new TreeSet<>(); for (Object each : (List<?>) one.getValue()) all.add(Long.parseLong((String) each)); to.put(Long.parseLong(one.getKey()), all); }
        return to;
    }
    String write() { Map<String, Object> all = new LinkedHashMap<>(); all.put("accounts", plain(accounts)); all.put("projects", plain(projects)); return Json.write(all); }
    /** Nothing kept means everywhere. Something unreadable is refused, because it may have held a limit. */
    static ToolPlaces read(String kept) {
        if (kept == null) return EVERYWHERE;
        try { Map<String, Object> all = Json.object(kept); return new ToolPlaces(read(all.get("accounts")), read(all.get("projects"))); }
        catch (RuntimeException odd) { throw new IllegalArgumentException("Where tools may be used could not be read"); }
    }
    @Override public boolean equals(Object other) { return other instanceof ToolPlaces && ((ToolPlaces) other).accounts.equals(accounts) && ((ToolPlaces) other).projects.equals(projects); }
    @Override public int hashCode() { return accounts.hashCode() * 31 + projects.hashCode(); }
}
