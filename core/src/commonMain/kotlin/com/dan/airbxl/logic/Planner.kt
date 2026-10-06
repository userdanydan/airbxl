package com.dan.airbxl.logic

import com.dan.airbxl.i18n.K
import com.dan.airbxl.localHour
import com.dan.airbxl.i18n.tr
import kotlin.math.abs

/*
 * Planificateur : à partir du conseil heure par heure (Advisor.forecast), choisit QUAND aérer dans les
 * 24 prochaines heures et combien de temps. C'est un petit problème d'optimisation : chaque créneau a
 * un « coût » (mauvais air = cher, attendre longtemps = cher, ne faire qu'une aération = cher), et on
 * garde la combinaison la moins chère. Les poids sont réglés pour que le résultat corresponde au bon
 * sens : voir les constantes ci-dessous et les cas concrets dans AdvisorTest (« Planificateur »).
 */

/** Une aération planifiée : l'heure choisie (avec son conseil) et sa durée conseillée en minutes. */
data class Session(val slot: HourAdvice, val minutes: Int) {
    val startMs: Long get() = slot.hour.timeMs
    val zone: Zone get() = slot.advice.zone
}

/** Le plan des prochaines 24 h, tel qu'affiché dans la carte « Plan d'aération ». */
data class Plan(
    /** 1 ou 2 aérations, dans l'ordre chronologique. */
    val sessions: List<Session>,
    /** Explications à afficher (pourquoi 2, pourquoi 1 seule, pourquoi en zone rouge…). */
    val notes: List<String>,
) {
    /** Prochaine aération : celle qui déclenche l'alerte « aérez maintenant » quand son heure arrive. */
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

    /**
     * Écart entre les deux aérations : ~12 h (matin / soir) recommandé, toléré de 9 à 15 h pour pouvoir
     * glisser vers un meilleur créneau. En dessous de 9 h, la seconde aération apporte peu.
     */
    private const val MIN_GAP_H = 9
    private const val MAX_GAP_H = 15

    /**
     * Coût d'un créneau : on cherche à minimiser. Bleu 0, jaune 1, rouge 5 (une aération en rouge fait
     * entrer la pollution qu'on veut éviter : à ne choisir qu'en dernier recours). Le score (0–100)
     * départage deux heures de la même zone, avec un poids faible (au plus 0,5).
     */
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

    /**
     * Calcule le plan. Démarche :
     *  1. on ne garde que les heures de la plage d'éveil (réglages) ;
     *  2. la 1re aération est cherchée dans les 24 h, mais pas moins de 9 h après la dernière aération
     *     déclarée (aérer deux fois de suite n'apporte rien) ;
     *  3. on compare la meilleure PAIRE (~12 h d'écart) à la meilleure aération UNIQUE + le coût de
     *     renoncer à la 2e : on garde la moins chère, et jamais de paire contenant du rouge ;
     *  4. les notes expliquent le choix à l'utilisateur (pourquoi 2, pourquoi 1, pourquoi du rouge).
     *
     * [lastAiredMs] : dernière aération déclarée par l'utilisateur (bouton « j'ouvre les fenêtres »).
     */
    fun plan(
        forecast: List<HourAdvice>,
        nowMs: Long,
        settings: Settings,
        lastAiredMs: Long?,
    ): Plan {
        val t = settings.tr // notes rédigées dans la langue de l'utilisateur
        val awake = forecast.filter { localHour(it.hour.timeMs) in settings.wakeStartHour..settings.wakeEndHour }
        if (awake.isEmpty()) return Plan(emptyList(), listOf(t(K.PLAN_NOT_ENOUGH)))

        val currentHourStart = nowMs - nowMs.mod(HOUR)
        // Si on vient d'aérer, la prochaine aération utile est ~9 h plus tard au plus tôt.
        val earliest = maxOf(currentHourStart, (lastAiredMs ?: 0L) + MIN_GAP_H * HOUR)
        // Candidates pour la 1re aération : l'heure en cours compte encore (on peut aérer tout de suite),
        // jusqu'à 24 h plus tard ; pas d'heure déjà terminée.
        val firstCandidates = awake.filter { it.hour.timeMs >= earliest - HOUR + 1 && it.hour.timeMs < earliest + 24 * HOUR }
            .filter { it.hour.timeMs + HOUR > nowMs }
        if (firstCandidates.isEmpty()) return Plan(emptyList(), listOf(t(K.PLAN_NOT_ENOUGH)))

        // Coût de la 1re aération = qualité du créneau + attente (sans cela, l'algorithme repousserait
        // l'aération au lendemain pour un gain infime, pendant que l'air intérieur se dégrade).
        fun firstCost(a: HourAdvice) =
            cost(a.advice) + WAIT_COST_PER_HOUR * maxOf(0L, (a.hour.timeMs - earliest) / HOUR)

        // Meilleure paire (≈ 12 h d'écart ; 0,03 par heure d'écart à 12 h pour préférer le rythme régulier).
        // Recherche exhaustive : au plus 24 × 48 combinaisons, négligeable.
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
        // Meilleure aération unique (toujours définie : c'est le plancher « au moins une par 24 h »)
        val bestSingle = firstCandidates.minBy { firstCost(it) }
        val singleCost = firstCost(bestSingle) + SKIP_COST

        val notes = mutableListOf<String>()
        val sessions: List<HourAdvice>
        val pair = bestPair
        // Deux aérations seulement si aucune n'est en rouge ET si c'est moins cher qu'une seule.
        if (pair != null && pair.first.advice.zone != Zone.RED && pair.second.advice.zone != Zone.RED && bestPairCost <= singleCost) {
            sessions = listOf(pair.first, pair.second)
            notes += t(K.PLAN_TWO_SESSIONS, (pair.second.hour.timeMs - pair.first.hour.timeMs) / HOUR)
        } else {
            sessions = listOf(bestSingle)
            // Pour expliquer le refus d'une 2e aération, on montre le meilleur créneau possible et sa raison.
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

    /** Meilleur créneau à 9–15 h de [first] (null si la prévision ne va pas assez loin). */
    private fun bestSecondAfter(first: HourAdvice, awake: List<HourAdvice>): HourAdvice? =
        awake.filter {
            val gapH = (it.hour.timeMs - first.hour.timeMs) / HOUR
            gapH in MIN_GAP_H..MAX_GAP_H
        }.minByOrNull { cost(it.advice) }
}
