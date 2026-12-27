package com.goreecloud.ai.preview

import android.content.SharedPreferences
import java.time.LocalDate
import java.time.ZoneId

/** What the Smart Router needs to know about today. Shared by messages sent by hand and by scheduled ones. */
internal class RouterDay(private val kept: SharedPreferences) {
    private fun start() = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** One running total for the day. It includes private chats, and forgetting what was learned does not reset it. */
    fun spent(): Double = if (kept.getLong("router_spent_day", 0L) == start()) Double.fromBits(kept.getLong("router_spent", 0L)) else 0.0

    @Synchronized fun add(cost: Double): Boolean {
        if (cost <= 0) return false
        val total = spent() + cost
        kept.edit().putLong("router_spent_day", start()).putLong("router_spent", total.toRawBits()).apply()
        return true
    }

    /** Every finished answer of today, whoever gave it. A count, nothing else. */
    fun answers() = if (kept.getLong("answers_day", 0L) == start()) kept.getInt("answers", 0) else 0
    @Synchronized fun answered() { val count = answers() + 1; kept.edit().putLong("answers_day", start()).putInt("answers", count).apply() }

    /** In cents. Zero means none. */
    fun limit() = kept.getInt("router_day_limit", 50)
    fun over() = limit() > 0 && spent() * 100 >= limit()

    /** The person's own ceiling, lowered for today where OpenRouter found nothing inside the price and privacy limits. */
    fun ceiling(): SmartRouter.Level {
        var level = SmartRouter.Level.entries.firstOrNull { it.name == kept.getString("router_level", null) } ?: SmartRouter.Level.STRONG
        while (level != SmartRouter.Level.LOW && kept.getLong("router_none_" + level.tier, 0L) == start()) level = level.down()
        return level
    }
    fun none(level: SmartRouter.Level) = kept.edit().putLong("router_none_" + level.tier, start()).apply()
}

/** What kind of work a chat has been about, found again from its last few messages. */
internal fun workBefore(base: OpenRouterHistory): SmartRouter.Kind? {
    var kind: SmartRouter.Kind? = null
    base.exchanges().takeLast(6).forEach { kind = SmartRouter.kind(it.prompt, 0, kind) }
    return kind
}

/**
 * The next try for a message that got no answer at all: without the models left out, then one level lower when nothing
 * fits the limits, or the same level again when a model was down. Null when trying again would not help.
 */
internal fun nextTry(choice: SmartRouter.Choice, failed: LocalTurnController.Failure?, day: RouterDay): SmartRouter.Choice? {
    val none = failed == LocalTurnController.Failure.NO_ELIGIBLE_MODEL
    val down = failed == LocalTurnController.Failure.GATEWAY_UNAVAILABLE || failed == LocalTurnController.Failure.EMPTY_REPLY
    if (!none && !down || none && choice.level == SmartRouter.Level.LOW && choice.avoid.isEmpty()) return null
    val lower = none && choice.avoid.isEmpty()
    if (lower) day.none(choice.level)
    return choice.switched(lower)
}

private fun explainServer(problem: LocalTurnController.Failure?) = when (problem) {
    LocalTurnController.Failure.AUTHORIZATION_REJECTED -> "Your server refused this app's access token. Check it in Settings, under AI."
    LocalTurnController.Failure.GATEWAY_RATE_LIMITED, LocalTurnController.Failure.GATEWAY_UNAVAILABLE -> "Your server is busy, or its model is not running."
    LocalTurnController.Failure.MODEL_LOADING -> "Your server is still loading its model. Try again in a moment."
    LocalTurnController.Failure.NO_ELIGIBLE_MODEL -> "Your server does not offer that model any more. Choose another one below the message box."
    LocalTurnController.Failure.CONTEXT_FULL -> "This is longer than the model on your server can keep in view. Shorten it, or start a new chat."
    LocalTurnController.Failure.TIMEOUT -> "Your server stopped answering."
    LocalTurnController.Failure.INVALID_REPLY, LocalTurnController.Failure.INCOMPLETE_REPLY -> "Your server stopped before the answer was finished."
    LocalTurnController.Failure.EMPTY_REPLY -> "The model on your server sent an empty answer."
    LocalTurnController.Failure.REPLY_LIMIT -> "The reply reached the length limit, so it is incomplete."
    else -> "Your server cannot be reached."
} + (if (problem == LocalTurnController.Failure.REPLY_LIMIT) "" else " Your message was not sent anywhere else.")

/** What went wrong, in words for the person. */
internal fun explained(problem: LocalTurnController.Failure?, mode: RouterMode?, own: Boolean, freeKeepsData: Boolean) = if (own) explainServer(problem) else if (mode == RouterMode.FREE && problem in setOf(LocalTurnController.Failure.NO_ELIGIBLE_MODEL,
        LocalTurnController.Failure.GATEWAY_RATE_LIMITED, LocalTurnController.Failure.GATEWAY_UNAVAILABLE)) (if (problem == LocalTurnController.Failure.NO_ELIGIBLE_MODEL && !freeKeepsData)
        "No free model that keeps no data is available right now." else "The free models are busy or used up for now.") + " Nothing was charged. Try later, or choose another Router Mode."
else when (problem) {
    LocalTurnController.Failure.AUTHORIZATION_REJECTED -> "OpenRouter refused this key or request. Check your key in Settings, under AI."
    LocalTurnController.Failure.GATEWAY_RATE_LIMITED -> "Too many requests. Wait a moment, then ask again."
    LocalTurnController.Failure.CREDITS_REQUIRED -> "Your OpenRouter account needs credits."
    LocalTurnController.Failure.NO_ELIGIBLE_MODEL -> "No model matched the privacy and price limits. Nothing was generated."
    LocalTurnController.Failure.GATEWAY_UNAVAILABLE -> "OpenRouter or the model is unavailable right now."
    LocalTurnController.Failure.TIMEOUT -> "The model took too long to answer."
    LocalTurnController.Failure.INVALID_REPLY -> "The reply was in a form this app cannot read."
    LocalTurnController.Failure.INCOMPLETE_REPLY -> "The reply ended early, so it is incomplete."
    LocalTurnController.Failure.EMPTY_REPLY -> "The model sent an empty reply."
    LocalTurnController.Failure.REPLY_LIMIT -> "The reply reached the length limit, so it is incomplete."
    else -> "The connection failed. Check your internet connection."
}
