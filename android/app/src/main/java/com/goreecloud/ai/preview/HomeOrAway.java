package com.goreecloud.ai.preview;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * When both are connected and the person leaves the choice to the app: does their own server answer this message, or
 * OpenRouter? The server comes first, because it costs nothing and keeps the question at home. OpenRouter gets what
 * the server cannot do, or does not do well enough. Decided on this phone, from kinds, sizes and results. No words are kept.
 */
final class HomeOrAway {
    enum Reason {
        ENOUGH("Your server is good enough for this, and it costs nothing."),
        LIKED("You liked what your server said to questions like this."),
        PRIVATE("This chat is private, so it stays with your server."),
        LIMIT("Today's spending limit is reached, and your server costs nothing."),
        OTHERS_DOWN("OpenRouter could not answer, so your server did."),
        MORE("It has pictures, sound or video, and your server reads words only."),
        TOOLS("It may need one of your tools, and your server cannot use them."),
        LONG("It is longer than your server can keep in view."),
        SLOW("Your server would have needed minutes just to read it."),
        BUSY("Your server could not be reached, or was busy."),
        MEMORY("Your server has almost no memory left."),
        STRONGER("You asked for a stronger model."),
        FELL_SHORT("You were not happy with your server's answers to questions like this."),
        SMALL("This is hard for the model on your server.");
        final String said;
        Reason(String said) { this.said = said; }
    }

    final boolean home;
    final Reason reason;
    private HomeOrAway(boolean home, Reason reason) { this.home = home; this.reason = reason; }
    static HomeOrAway home(Reason reason) { return new HomeOrAway(true, reason); }
    static HomeOrAway away(Reason reason) { return new HomeOrAway(false, reason); }

    /** What is known about the person's server when a message is sent. */
    static final class Server {
        final String model;
        /** In tokens, or 0 when the server does not say. */
        final int view;
        /** False for a short while after it did not answer. */
        final boolean there;
        final boolean outOfMemory;
        /** How many bytes it reads in a second before its first word comes, or 0 when that was never measured. */
        final double pace;
        Server(String model, int view, boolean there, boolean outOfMemory, double pace) {
            this.model = model == null ? "" : model; this.view = view; this.there = there; this.outOfMemory = outOfMemory; this.pace = pace;
        }
    }

    /** The message, in what matters here. Sizes are in bytes. */
    static final class Message {
        final SmartRouter.Kind kind;
        final int chat, files;
        /** Pictures, sound or video, now or in what it follows. */
        final boolean more;
        final boolean tools, privately, stronger;
        Message(SmartRouter.Kind kind, int chat, int files, boolean more, boolean tools, boolean privately, boolean stronger) {
            this.kind = kind; this.chat = chat; this.files = files; this.more = more; this.tools = tools; this.privately = privately; this.stronger = stronger;
        }
    }

    /** A person waits this long for a first word before another way is better. */
    static final int PATIENCE_SECONDS = 90;
    /** Taken for a model that does not say how large it is: good for everyday questions, not for hard ones. */
    private static final double UNKNOWN = 4;
    private static final int UNKNOWN_VIEW = 8_192;
    private static final Pattern SIZE = Pattern.compile("(?<![0-9.a-z])(?:([0-9]{1,2})x)?([0-9]{1,4}(?:\\.[0-9]{1,2})?)b(?![a-z0-9])");

    static HomeOrAway decide(Server server, Message message, List<SmartRouter.Entry> log, boolean limitReached) {
        // What cannot be done at home, whatever else is true.
        if (message.more) return away(Reason.MORE);
        if (message.tools) return away(Reason.TOOLS);
        if (!server.there) return away(Reason.BUSY);
        if (server.outOfMemory) return away(Reason.MEMORY);
        if (!fits(server.view, message.chat, message.files)) return away(Reason.LONG);
        // What must stay at home, if it can.
        if (message.privately) return home(Reason.PRIVATE);
        if (limitReached) return home(Reason.LIMIT);
        // Everything else is a question of how good and how quick the answer would be.
        if (message.stronger) return away(Reason.STRONGER);
        int liking = liking(message.kind, log);
        if (liking <= -2) return away(Reason.FELL_SHORT);
        if (server.pace > 0 && (message.chat + message.files) / server.pace > PATIENCE_SECONDS) return away(Reason.SLOW);
        if (size(server.model) >= needed(message.kind)) return home(Reason.ENOUGH);
        return liking >= 2 ? home(Reason.LIKED) : away(Reason.SMALL);
    }

    /** All that OpenRouter would see has to fit. A quarter of the view stays free for the answer. */
    static boolean fits(int view, int chat, int files) {
        long tokens = view > 0 ? view : UNKNOWN_VIEW;
        return chat <= ServerModels.room((int) tokens) && (long) chat + files <= tokens * 9 / 4;
    }

    /**
     * How large a model has to be for each kind, in billions of parameters. A rule of thumb to begin with: what the
     * person likes and dislikes counts for more.
     */
    static double needed(SmartRouter.Kind kind) {
        switch (kind) {
            case QUICK: case WRITING: return 3;
            case LONG: return 4;
            case THINKING: case FILES: return 12;
            case CODE: return 14;
            default: return 27;
        }
    }

    /** In billions of parameters, read from a name such as Qwen3-4B or gemma-3-12b-it. */
    static double size(String model) {
        Matcher found = SIZE.matcher(model.toLowerCase(Locale.ROOT).replace('_', '-'));
        if (!found.find()) return UNKNOWN;
        double size = Double.parseDouble(found.group(2));
        // Several experts, of which only some work on each word.
        return found.group(1) == null ? size : size * Integer.parseInt(found.group(1)) / 2;
    }

    /** Whether the server's own answers of this kind were liked, newest results only. Simply using an answer says little. */
    static int liking(SmartRouter.Kind kind, List<SmartRouter.Entry> log) {
        int liking = 0, seen = 0;
        for (int i = log.size() - 1; i >= 0 && seen < 12; i--) {
            SmartRouter.Entry one = log.get(i);
            if (one.kind != kind || !ServerModels.from(one.model)) continue;
            seen++;
            switch (one.outcome) {
                case LIKED: liking += 2; break;
                case DISLIKED: liking -= 2; break;
                case REPLACED: case BROKEN: liking -= 1; break;
                default:
            }
        }
        return liking;
    }

    private static final Set<String> EVERYDAY = new HashSet<>(Arrays.asList("about", "after", "also", "another", "answer", "before", "between", "could", "does", "each", "file", "files",
            "first", "from", "give", "given", "good", "have", "help", "into", "just", "know", "last", "like", "line", "list", "make", "many", "more", "most", "much", "name", "need", "next", "number", "only",
            "other", "over", "please", "read", "return", "returns", "same", "should", "show", "some", "such", "tell", "text", "than", "that", "their", "them", "then", "there", "these", "they", "this", "time",
            "tool", "used", "user", "using", "want", "what", "when", "where", "which", "will", "with", "word", "words", "work", "would", "write", "your", "data", "from", "find", "search", "create", "update", "information"));

    /** Whether a message could be meant for one of the tools: it shares a telling word with a tool's own title or name. */
    static boolean mayNeed(String message, Collection<String> tools) {
        Set<String> words = telling(message);
        for (String tool : tools) for (String word : telling(tool)) if (words.contains(word)) return true;
        return false;
    }

    private static Set<String> telling(String text) {
        Set<String> out = new HashSet<>();
        for (String word : text.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT).split("[^\\p{L}]+")) {
            if (word.length() < 4 || EVERYDAY.contains(word)) continue;
            out.add(word.length() > 4 && word.endsWith("s") ? word.substring(0, word.length() - 1) : word);
        }
        return out;
    }

    /** A measured pace, mixed with what was measured before. Very short questions say nothing about reading. */
    static double pace(double before, int bytes, double seconds) {
        if (bytes < 1_500 || seconds < 0.5) return before;
        double now = bytes / seconds;
        return before <= 0 ? now : before * 0.6 + now * 0.4;
    }
}
