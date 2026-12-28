package com.goreecloud.ai.preview;

import java.util.Locale;

/** What the provider reported about one reply. Display only; never an invoice or a routing input. */
final class OpenRouterRun {
    static final long UNKNOWN = -1;
    final String model;
    final long inputTokens, outputTokens, millis;
    final double cost;
    /** The provider was one that may keep what it was sent. */
    final boolean mayKeep;

    OpenRouterRun(String model, long inputTokens, long outputTokens, double cost, long millis) { this(model, inputTokens, outputTokens, cost, millis, false); }
    OpenRouterRun(String model, long inputTokens, long outputTokens, double cost, long millis, boolean mayKeep) {
        this.mayKeep = mayKeep;
        this.model = model == null || !OpenRouterReply.validModel(model) ? "" : model;
        this.inputTokens = Math.max(UNKNOWN, inputTokens);
        this.outputTokens = Math.max(UNKNOWN, outputTokens);
        this.cost = cost >= 0 && cost < 1_000_000 ? cost : UNKNOWN;
        this.millis = Math.max(UNKNOWN, millis);
    }

    /** The part after the vendor, such as gemini-flash for google/gemini-flash. */
    String shortModel() {
        return model.isEmpty() ? "Model not reported" : ServerModels.from(model) ? ServerModels.said(model) : model.substring(model.indexOf('/') + 1);
    }

    String time() {
        if (millis < 0) return "";
        return millis < 60_000 ? String.format(Locale.US, "%.1f s", millis / 1000.0)
                : (millis / 60_000) + " min " + (millis % 60_000) / 1000 + " s";
    }

    String price() {
        if (cost < 0) return "";
        if (cost == 0) return "Free";
        if (cost < 0.0001) return "under $0.0001";
        return String.format(Locale.US, cost < 0.01 ? "$%.4f" : "$%.2f", cost);
    }
}
