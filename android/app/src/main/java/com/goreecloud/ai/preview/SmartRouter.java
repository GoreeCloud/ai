package com.goreecloud.ai.preview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Decides how strong a model each message needs. OpenRouter then picks the exact model at that level, inside
 * the fixed price and privacy limits. Everything here runs on the phone and works from kinds, levels and
 * results only. It never sees, keeps or learns from what was said beyond the moment of sorting it.
 */
final class SmartRouter {
    enum Kind {
        QUICK("Quick questions", Level.LOW), WRITING("Writing and email", Level.LOW), LONG("Long documents", Level.LOW),
        THINKING("Harder problems", Level.MIDDLE), CODE("Code", Level.MIDDLE), BUILD("Websites and apps", Level.STRONG),
        FILES("Documents and files", Level.MIDDLE);
        final String label; final Level start;
        Kind(String label, Level start) { this.label = label; this.start = start; }
    }
    enum Level {
        LOW("Low-cost", "low"), MIDDLE("Balanced", "medium"), STRONG("Strong", "high");
        final String label, tier;
        Level(String label, String tier) { this.label = label; this.tier = tier; }
        Level up() { return this == LOW ? MIDDLE : STRONG; }
        Level down() { return this == STRONG ? MIDDLE : LOW; }
    }
    /** What the person did with a reply. An answer they simply used counts as kept. */
    enum Outcome { KEPT, LIKED, DISLIKED, REPLACED, BROKEN }
    enum Why { FOLLOWS, STEPPED_UP, TRYING_CHEAPER, ASKED_STRONGER, CEILING, DAY_LIMIT, SWITCHED }

    static final class Entry {
        final long at; final Kind kind; final Level level; final String model; final double cost; final Outcome outcome;
        Entry(long at, Kind kind, Level level, String model, double cost, Outcome outcome) {
            this.at = at; this.kind = kind; this.level = level; this.model = model == null ? "" : model;
            this.cost = cost; this.outcome = outcome;
        }
        Entry with(Outcome changed) { return new Entry(at, kind, level, model, cost, changed); }
    }
    static final class Choice {
        final Kind kind; final Level level; final List<String> avoid; final List<Why> why;
        Choice(Kind kind, Level level, List<String> avoid, List<Why> why) {
            this.kind = kind; this.level = level;
            this.avoid = Collections.unmodifiableList(new ArrayList<>(avoid)); this.why = Collections.unmodifiableList(new ArrayList<>(why));
        }
        /** The same message after the first try found no model or got no answer. */
        Choice switched(boolean lower) {
            List<Why> reasons = new ArrayList<>(why);
            if (!reasons.contains(Why.SWITCHED)) reasons.add(Why.SWITCHED);
            return new Choice(kind, lower ? level.down() : level, Collections.<String>emptyList(), reasons);
        }
    }
    static final class Learned {
        final Kind kind; final Level level; final int kept, total; final boolean steppedUp, tryingCheaper;
        Learned(Kind kind, Level level, int kept, int total, boolean steppedUp, boolean tryingCheaper) {
            this.kind = kind; this.level = level; this.kept = kept; this.total = total;
            this.steppedUp = steppedUp; this.tryingCheaper = tryingCheaper;
        }
    }

    static final int MAX_AVOID = 5;
    /** Good answers in a row before a cheaper level is tried, and the most it can grow to after that fails. */
    static final int PATIENCE = 20, MOST_PATIENCE = 160;
    private static final int LONG_BYTES = 12_000, FOLLOW_UP = 160;

    // These read everyday English. "Private school", "let me know" and "return policy" must not look like code.
    private static final String THING = "(web ?sites?|web ?pages?|landing pages?|home ?pages?|apps?|games?|dashboards?|calculators?|programs?|bots?|chatbots?|browser extensions?"
            + "|plugins?|widgets?|scripts?|sites?)";
    private static final Pattern BUILDING = Pattern.compile("\\b(build|create|make|develop|design|code|write|generate|program|put together)"
            + "(?: (?!for\\b|about\\b|at\\b|with\\b|to\\b|of\\b|on\\b|in\\b|before\\b|after\\b|during\\b|from\\b|and\\b|sure\\b)[\\w'’-]+){0,6} " + THING
            + "\\b(?! (plan|night|day|time|of|idea|snack|store|review))");
    private static final Pattern CODE = Pattern.compile("```|</?[a-z][a-z0-9]*( [a-z-]+=|>|/>)"
            + "|\\b(html|css|javascript|typescript|python|kotlin|java|golang|c\\+\\+|sql|regex|bash|php|json|yaml|docker|dockerfile|github|gitlab|git|debug|stack ?trace|source code"
            + "|codebase|refactor|unit tests?|apis?|command line|null pointer|syntax error)(?!\\w)"
            + "|\\b(rust|swift|ruby) (code|program|function|error|crate|struct|class|script)\\b"
            + "|\\b(my|this|that|the|some|your|following|fix|review|explain) code\\b(?! of)|\\bcode (review|snippet|sample|example)\\b"
            + "|\\bfunction (that|which|called|named|returns)\\b|\\b(throws?|throwing|threw|catch|unhandled) (an )?exceptions?\\b"
            + "|\\b(won't|doesn't|does not|will not|fails to) compile\\b|\\bcompil(er|e|ation) errors?\\b"
            + "|\\bdef \\w+\\(|\\bclass \\w+ ?[({:]|\\bimport [\\w.]+ ?(;|\\n|$)|\\b(const|let|var) \\w+ ?=|\\bfun(c|ction)? \\w+\\("
            + "|\\b(public|private|protected) (static|class|void|int|string|final|fun|val)\\b|[;{}][ \\t]*\\n");
    private static final Pattern WRITING = Pattern.compile("\\b(write|rewrite|reword|draft|proofread|translate|summari[sz]e|shorten|e-?mail|letter|essay|story|poem|speech|caption"
            + "|cover letter|thank[- ]you note|reply to|tone|grammar|invitation|toast|blog)\\b");
    private static final Pattern THINKING = Pattern.compile("\\b(prove|proof|solve|equation|calculate|probability|derive|step[- ]by[- ]step|analy[sz]e|compare|pros and cons|trade-?offs?"
            + "|strategy|plan|budget|diagnose|troubleshoot|figure out|which .{0,40} should|decide|optimi[sz]e|estimate)\\b");
    private static final Pattern STANDALONE = Pattern.compile("^\\s*(who|when|where|what|which|how many|how much|how old|is|are|was|were|did|does|do|can|define)\\b.*\\?\\s*$", Pattern.DOTALL);

    private SmartRouter() {}

    /** Sorts one message. [before] is the kind of the message it follows in this chat, or null. */
    static Kind kind(String prompt, int fileBytes, Kind before) {
        String text = prompt.toLowerCase(Locale.ROOT);
        if (BUILDING.matcher(text).find()) return Kind.BUILD;
        if (MadeFile.wanted(prompt)) return Kind.FILES;
        if (CODE.matcher(text).find()) return Kind.CODE;
        if (OpenRouterHistory.size(prompt) + fileBytes >= LONG_BYTES) return Kind.LONG;
        if (WRITING.matcher(text).find()) return Kind.WRITING;
        if (THINKING.matcher(text).find() || prompt.length() > 1_200) return Kind.THINKING;
        // "Make the header blue" belongs with the page it changes. A complete question stands alone.
        if (before != null && prompt.length() <= FOLLOW_UP && !STANDALONE.matcher(text).matches()) return before;
        return Kind.QUICK;
    }

    static boolean follows(String prompt, int fileBytes, Kind before) {
        return before != null && before != Kind.QUICK && kind(prompt, fileBytes, null) == Kind.QUICK && kind(prompt, fileBytes, before) == before;
    }

    /** Replays the results for one kind in order. The same log always teaches the same thing. */
    static Learned learned(Kind kind, List<Entry> log) {
        Level level = kind.start;
        int trouble = 0, smooth = 0, patience = PATIENCE, kept = 0, total = 0;
        boolean cheaper = false, up = false;
        for (Entry entry : log) {
            // The person's own server has no levels. What it did is weighed by HomeOrAway.
            if (entry.kind != kind || ServerModels.from(entry.model)) continue;
            total++;
            boolean good = entry.outcome == Outcome.KEPT || entry.outcome == Outcome.LIKED;
            if (good) kept++;
            // Results from another level say nothing about this one.
            if (entry.level != level) continue;
            if (good) {
                int was = smooth;
                smooth += entry.outcome == Outcome.LIKED ? 2 : 1;
                if (smooth / 5 > was / 5 && trouble > 0) trouble--;
                if (smooth >= patience && level != Level.LOW) { level = level.down(); cheaper = true; up = false; trouble = 0; smooth = 0; }
            } else {
                smooth = 0;
                trouble += entry.outcome == Outcome.DISLIKED ? 2 : 1;
                if (trouble >= 2 && level != Level.STRONG) {
                    level = level.up();
                    if (cheaper) patience = Math.min(MOST_PATIENCE, patience * 2);
                    cheaper = false; up = level.compareTo(kind.start) > 0; trouble = 0;
                }
            }
        }
        return new Learned(kind, level, kept, total, up, cheaper);
    }

    /** Models this person turned down for this kind more often than they liked them, newest first. */
    static List<String> avoided(Kind kind, List<Entry> log) {
        Map<String, Integer> score = new LinkedHashMap<>();
        for (int i = log.size() - 1; i >= 0; i--) {
            Entry entry = log.get(i);
            if (entry.kind != kind || entry.model.isEmpty() || ServerModels.from(entry.model)) continue;
            int change = entry.outcome == Outcome.DISLIKED ? 1 : entry.outcome == Outcome.LIKED ? -1 : 0;
            Integer now = score.get(entry.model);
            score.put(entry.model, (now == null ? 0 : now) + change);
        }
        List<String> avoid = new ArrayList<>();
        for (Map.Entry<String, Integer> one : score.entrySet()) if (one.getValue() >= 2 && avoid.size() < MAX_AVOID) avoid.add(one.getKey());
        return avoid;
    }

    static Choice choose(String prompt, int fileBytes, Kind before, List<Entry> log, Level strongest, boolean dayLimitReached,
            boolean stronger, String notModel) {
        Kind kind = kind(prompt, fileBytes, before);
        List<Why> why = new ArrayList<>();
        if (follows(prompt, fileBytes, before)) why.add(Why.FOLLOWS);
        Learned learned = learned(kind, log);
        Level level = learned.level;
        if (learned.steppedUp) why.add(Why.STEPPED_UP);
        if (learned.tryingCheaper) why.add(Why.TRYING_CHEAPER);
        if (stronger) { level = level.up(); why.add(Why.ASKED_STRONGER); }
        if (level.compareTo(strongest) > 0) { level = strongest; why.add(Why.CEILING); }
        if (dayLimitReached && level != Level.LOW) { level = Level.LOW; why.add(Why.DAY_LIMIT); }
        List<String> avoid = new ArrayList<>();
        if (notModel != null && !notModel.isEmpty()) avoid.add(notModel);
        for (String model : avoided(kind, log)) if (!avoid.contains(model) && avoid.size() < MAX_AVOID) avoid.add(model);
        return new Choice(kind, level, avoid, why);
    }

    /**
     * The same room for every kind of message. Many models think before they write, and that counts too: in the
     * first live trial a short explanation took 1,657 tokens, and a third of the replies were cut off at 4,096.
     * Unused room costs nothing. The founder approved the higher ceiling for one reply on 2026-12-24.
     */
    static int replyLimit(Kind kind) { return OpenRouterRequest.MAX_BUILD_TOKENS; }

    /** A tool needs no more than that. */
    static int replyLimit(Kind kind, boolean interactive) { return replyLimit(kind); }

    /** Reported cost since a moment, in dollars. Replies without a reported cost are not guessed. */
    static double spent(List<Entry> log, long since) {
        double sum = 0;
        for (Entry entry : log) if (entry.at >= since && entry.cost > 0) sum += entry.cost;
        return sum;
    }

    static int[] counts(List<Entry> log, long since) {
        int[] counts = new int[Level.values().length];
        for (Entry entry : log) if (entry.at >= since && !ServerModels.from(entry.model)) counts[entry.level.ordinal()]++;
        return counts;
    }

    /** Answers of the person's own server since a moment. */
    static int atHome(List<Entry> log, long since) {
        int count = 0;
        for (Entry entry : log) if (entry.at >= since && ServerModels.from(entry.model)) count++;
        return count;
    }

    static List<Kind> kinds() { return Arrays.asList(Kind.values()); }
}
