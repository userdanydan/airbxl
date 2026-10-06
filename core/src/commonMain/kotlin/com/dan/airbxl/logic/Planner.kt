package com.dan.airbxl.logic

import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.tr
import kotlin.math.abs

data class Session(val slot: HourAdvice, val minutes: Int) {
    val startMs: Long get() = slot.hour.timeMs
    val zone: Zone get() = slot.advice.zone
}

data class Plan(
    /** 1 ou 2 aérations, dans l'ordre chronologique. */
    val sessions: List<Session>,
    /** Explications à afficher (pourquoi 2, pourquoi 1 seule, pourquoi en zone rouge…). */
    val notes: List<String>,
) {
    val next: Session? get() = sessions.firstOrNull()
}

/**
 * Planifie les aérations des prochaines 24 h.
 *
 * Objectif (Bruxelles Environnement) : 2 aérations par jour, espacées d'environ 12 h.
 * Mais une aération dans un air pollué fait entrer ce qu'on veut éviter : si le 2e créneau
 * possible est ROUGE, mieux vaut n'aérer qu'une fois et garder fermé jusqu'au lendemain.
 * Plancher : au moins UNE aération par 24 h, même en zone rouge (aération éclair au moment
 * le moins pollué), car l'air intérieur se dégrade plus vite que l'air extérieur
 * (CO2, humidité, COV, formaldéhyde…).
 */
object Planner {
    private const val HOUR = 3_600_000L
    private const val MIN_GAP_H = 9
    private const val MAX_GAP_H = 15

    /** Coût d'un créneau : on cherche à minimiser. Rouge très pénalisé. */
    private fun cost(a: Advice): Double = when (a.zone) {
        Zone.BLUE -> 0.0
        Zone.YELLOW -> 1.0
        Zone.RED -> 5.0
    } + (100 - a.score) / 200.0

    /** Coût de renoncer à la 2e aération (air intérieur moins renouvelé). */
    private const val SKIP_COST = 1.6

    /**
     * Coût par heure d'attente avant la 1re aération : l'air intérieur se charge (CO2, humidité, COV).
     * 0.06/h ⇒ attendre ~17 h « coûte » autant que de passer d'idéal à acceptable.
     */
    private const val WAIT_COST_PER_HOUR = 0.06

    fun plan(
        forecast: List<HourAdvice>,
        nowMs: Long,
        utcOffsetSeconds: Int,
        settings: Settings,
        lastAiredMs: Long?,
    ): Plan {
        val t = settings.tr // notes rédigées dans la langue de l'utilisateur
        fun localHour(ms: Long) = (((ms / 1000 + utcOffsetSeconds) / 3600) % 24).toInt()
        val awake = forecast.filter { localHour(it.hour.timeMs) in settings.wakeStartHour..settings.wakeEndHour }
        if (awake.isEmpty()) return Plan(emptyList(), listOf(t(K.PLAN_NOT_ENOUGH)))

        val currentHourStart = nowMs - nowMs.mod(HOUR)
        // Si on vient d'aérer, la prochaine aération utile est ~9 h plus tard au plus tôt.
        val earliest = maxOf(currentHourStart, (lastAiredMs ?: 0L) + MIN_GAP_H * HOUR)
        val firstCandidates = awake.filter { it.hour.timeMs >= earliest - HOUR + 1 && it.hour.timeMs < earliest + 24 * HOUR }
            .filter { it.hour.timeMs + HOUR > nowMs }
        if (firstCandidates.isEmpty()) return Plan(emptyList(), listOf(t(K.PLAN_NOT_ENOUGH)))

        fun firstCost(a: HourAdvice) =
            cost(a.advice) + WAIT_COST_PER_HOUR * maxOf(0L, (a.hour.timeMs - earliest) / HOUR)

        // Meilleure paire (≈ 12 h d'écart)
        var bestPair: Pair<HourAdvice, HourAdvice>? = null
        var bestPairCost = Double.MAX_VALUE
        for (a in firstCandidates) {
            for (b in awake) {
                val gapH = (b.hour.timeMs - a.hour.timeMs) / HOUR
                if (gapH < MIN_GAP_H || gapH > MAX_GAP_H) continue
                val c = firstCost(a) + cost(b.advice) + 0.03 * abs(gapH - 12)
                if (c < bestPairCost) { bestPairCost = c; bestPair = a to b }
            }
        }
        // Meilleure aération unique
        val bestSingle = firstCandidates.minBy { firstCost(it) }
        val singleCost = firstCost(bestSingle) + SKIP_COST

        val notes = mutableListOf<String>()
        val sessions: List<HourAdvice>
        val pair = bestPair
        if (pair != null && pair.first.advice.zone != Zone.RED && pair.second.advice.zone != Zone.RED && bestPairCost <= singleCost) {
            sessions = listOf(pair.first, pair.second)
            notes += t(K.PLAN_TWO_SESSIONS, (pair.second.hour.timeMs - pair.first.hour.timeMs) / HOUR)
        } else {
            sessions = listOf(bestSingle)
            val second = bestSecondAfter(bestSingle, awake)
            when {
                bestSingle.advice.zone == Zone.RED -> notes += t(K.PLAN_ONLY_RED)
                second == null -> notes += t(K.PLAN_FORECAST_TOO_SHORT)
                else -> {
                    val hour = t.hour(localHour(second.hour.timeMs))
                    val quality = t("plan.quality.${second.advice.zone.name.lowercase()}")
                    val reason = second.advice.issues.firstOrNull()?.text
                    notes += if (reason == null) t(K.PLAN_SINGLE, hour, quality) else t(K.PLAN_SINGLE_REASON, hour, quality, reason)
                }
            }
        }
        return Plan(sessions.map { Session(it, it.advice.suggestedMinutes) }, notes)
    }

    private fun bestSecondAfter(first: HourAdvice, awake: List<HourAdvice>): HourAdvice? =
        awake.filter {
            val gapH = (it.hour.timeMs - first.hour.timeMs) / HOUR
            gapH in MIN_GAP_H..MAX_GAP_H
        }.minByOrNull { cost(it.advice) }
}
