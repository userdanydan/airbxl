package com.dan.airbxl.logic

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
        fun localHour(ms: Long) = (((ms / 1000 + utcOffsetSeconds) / 3600) % 24).toInt()
        val awake = forecast.filter { localHour(it.hour.timeMs) in settings.wakeStartHour..settings.wakeEndHour }
        if (awake.isEmpty()) return Plan(emptyList(), listOf("Pas assez de prévisions disponibles."))

        val currentHourStart = nowMs - nowMs.mod(HOUR)
        // Si on vient d'aérer, la prochaine aération utile est ~9 h plus tard au plus tôt.
        val earliest = maxOf(currentHourStart, (lastAiredMs ?: 0L) + MIN_GAP_H * HOUR)
        val firstCandidates = awake.filter { it.hour.timeMs >= earliest - HOUR + 1 && it.hour.timeMs < earliest + 24 * HOUR }
            .filter { it.hour.timeMs + HOUR > nowMs }
        if (firstCandidates.isEmpty()) return Plan(emptyList(), listOf("Pas assez de prévisions disponibles."))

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
            notes += "2 aérations espacées de ${(pair.second.hour.timeMs - pair.first.hour.timeMs) / HOUR} h, " +
                "comme recommandé (2 fois par jour)."
        } else {
            sessions = listOf(bestSingle)
            val second = bestSecondAfter(bestSingle, awake)
            when {
                bestSingle.advice.zone == Zone.RED ->
                    notes += "Aucun créneau acceptable dans les 24 h. Aérez quand même une fois, brièvement, " +
                        "au moment le moins pollué : l'air intérieur se charge vite (CO2, humidité, COV)."
                second == null ->
                    notes += "Une seule aération planifiée : la prévision ne va pas assez loin pour la suivante."
                else -> {
                    val why = second.advice.issues.firstOrNull()?.text?.let { " ($it)" } ?: ""
                    notes += "Une seule aération conseillée : le meilleur créneau suivant (${fmtHour(second.hour.timeMs, utcOffsetSeconds)}) " +
                        "serait ${zoneWord(second.advice.zone)}$why. Mieux vaut garder fermé jusqu'à la prochaine."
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

    private fun zoneWord(z: Zone) = when (z) {
        Zone.BLUE -> "idéal"
        Zone.YELLOW -> "seulement acceptable"
        Zone.RED -> "à éviter"
    }

    private fun fmtHour(ms: Long, offset: Int) = "${(((ms / 1000 + offset) / 3600) % 24)}h"
}
