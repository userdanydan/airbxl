package com.dan.airbxl.server

import com.dan.airbxl.data.SciensanoTaxon
import org.junit.jupiter.api.Test
import java.time.LocalDate
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lecture de la vraie page « Station de Bruxelles » de Sciensano, enregistrée le 2026-10-14
 * (testdata/api/sciensano_station_bruxelles.html). Les valeurs attendues viennent de la newsletter de
 * Sciensano (tableaux chiffrés exacts) et des dates affichées sur la page.
 */
class SciensanoParserTest {
    private val page = requireNotNull(javaClass.getResource("/api/sciensano_station_bruxelles.html")).readText()
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    @Test
    fun `les 10 espèces publiées pour Bruxelles sont lues, avec leur date de dernière mesure`() {
        val series = SciensanoParser.parse(page).associateBy { it.taxon }
        assertEquals(SciensanoTaxon.entries.toSet(), series.keys)
        assertEquals(day(2026, 9, 30), series.getValue(SciensanoTaxon.MUGWORT).lastDay)
        assertEquals(day(2026, 10, 7), series.getValue(SciensanoTaxon.CLADOSPORIUM).lastDay)
        assertEquals(day(2026, 5, 30), series.getValue(SciensanoTaxon.BIRCH).lastDay)
        // Le dernier comptage est bien celui du jour de la dernière mesure.
        series.values.forEach { assertEquals(it.lastDay, it.days.last().day, it.taxon.name) }
    }

    @Test
    fun `armoise 17-23 août 2026 - la somme des jours lus égale le total de la newsletter (5 grains)`() {
        val mugwort = SciensanoParser.parse(page, keptDays = Int.MAX_VALUE).first { it.taxon == SciensanoTaxon.MUGWORT }
        val week = mugwort.days.filter { it.day in day(2026, 8, 17)..day(2026, 8, 23) }
        assertEquals(7, week.size)
        assertEquals(5.0, week.sumOf { it.value }, 0.5)
    }

    @Test
    fun `moisissures de la même semaine - concordance avec la newsletter à la résolution du graphique près`() {
        val all = SciensanoParser.parse(page, keptDays = Int.MAX_VALUE).associateBy { it.taxon }
        fun weekSum(t: SciensanoTaxon) = all.getValue(t).days.filter { it.day in day(2026, 8, 17)..day(2026, 8, 23) }.sumOf { it.value }
        // Newsletter n° 25 : Cladosporium 50 370, Alternaria 355 (1 pixel = ~33 et ~1 spore sur ces échelles).
        assertTrue(abs(weekSum(SciensanoTaxon.CLADOSPORIUM) - 50_370) < 7 * 40)
        assertTrue(abs(weekSum(SciensanoTaxon.ALTERNARIA) - 355) < 7 * 2)
    }

    @Test
    fun `seuls les 14 derniers jours sont gardés, un par jour sans trou`() {
        SciensanoParser.parse(page).forEach { s ->
            assertEquals(SciensanoParser.KEPT_DAYS, s.days.size, s.taxon.name)
            assertEquals((s.lastDay - 13..s.lastDay).toList(), s.days.map { it.day }, s.taxon.name)
            assertTrue(s.days.all { it.value >= 0 })
        }
    }

    @Test
    fun `un graphique devenu illisible est ignoré, les autres restent lus`() {
        // On casse l'axe vertical du premier graphique (noisetier) seulement.
        val firstChart = page.indexOf("taxonomy-term-description")
        val nextChart = page.indexOf("taxonomy-term-description", firstChart + 1)
        val broken = page.substring(0, firstChart) + page.substring(firstChart, nextChart).replace("class=\"tick\"", "class=\"x\"") + page.substring(nextChart)
        val series = SciensanoParser.parse(broken)
        assertNull(series.firstOrNull { it.taxon == SciensanoTaxon.HAZEL })
        assertEquals(9, series.size)
    }

    /** Remplace le bloc du premier graphique (noisetier) par sa version transformée. */
    private fun withFirstChart(transform: (String) -> String): String {
        val first = page.indexOf("taxonomy-term-description")
        val next = page.indexOf("taxonomy-term-description", first + 1)
        return page.substring(0, first) + transform(page.substring(first, next)) + page.substring(next)
    }

    @Test
    fun `valeur hors de toute plausibilité (axe altéré) - espèce ignorée plutôt qu'une fausse alerte`() {
        // Dernière graduation du noisetier « 550 » remplacée par 10^12 : toutes ses valeurs deviennent absurdes.
        val series = SciensanoParser.parse(withFirstChart { it.replace(">550<", ">1000000000000<") })
        assertNull(series.firstOrNull { it.taxon == SciensanoTaxon.HAZEL })
        assertEquals(9, series.size)
    }

    @Test
    fun `graphique anormalement grand - ignoré avant toute expression régulière`() {
        val series = SciensanoParser.parse(withFirstChart { it + "<p>" + "a".repeat(SciensanoParser.MAX_CHART_CHARS) + "</p>" })
        assertNull(series.firstOrNull { it.taxon == SciensanoTaxon.HAZEL })
        assertEquals(9, series.size)
    }

    @Test
    fun `page sans graphique (mise en page changée) - aucune série plutôt que des chiffres inventés`() {
        assertEquals(emptyList(), SciensanoParser.parse("<html><body>Maintenance</body></html>"))
    }

    @Test
    fun `points de passage d'une courbe lissée - départ puis fin de chaque segment`() {
        assertEquals(
            listOf(0.0 to 712.0, 4.0 to 711.0, 7.5 to 700.25),
            SciensanoParser.knots("M0,712C1.33,711.5,2.67,711,4,711C5,711,6,705,7.5,700.25"),
        )
    }

    @Test
    fun `dates en français de la page`() {
        assertEquals(day(2026, 9, 30), SciensanoParser.parseFrenchDate("Mercredi, 30 septembre, 2026"))
        assertEquals(day(2026, 8, 1), SciensanoParser.parseFrenchDate("Samedi, 1 août, 2026"))
    }
}
