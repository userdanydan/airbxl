package com.dan.airbxl

import com.dan.airbxl.data.AirValues
import com.dan.airbxl.data.DayCount
import com.dan.airbxl.data.HourForecast
import com.dan.airbxl.data.PollenMeasurements
import com.dan.airbxl.data.SciensanoTaxon
import com.dan.airbxl.data.TaxonSeries
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.AllergyStrength
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.Moulds
import com.dan.airbxl.logic.PollenWashout
import com.dan.airbxl.logic.Settings
import com.dan.airbxl.logic.SporeContext
import com.dan.airbxl.logic.Zone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Moisissures (Alternaria, Cladosporium) dans le conseil des allergiques : règles de [Moulds] et d'[Advisor]. */
class MouldsTest {
    private val nowMs = 1_791_194_400_000L // 5 octobre 2026
    private val today = localDay(nowMs)
    private val home = Indoor(21.0, 55.0)
    private val mouldAllergic = Settings(mouldAllergy = true, allergyStrength = AllergyStrength.STRONG)
    private val clean = AirValues(pm25 = 4.0, pm10 = 9.0, no2 = 8.0, o3 = 45.0)
    private fun hour(weatherCode: Int = 0) = HourForecast(nowMs, 14.0, 60.0, 0.0, 0.0, weatherCode, 10.0, clean, null)
    private fun spores(alternaria: Double = 0.0, cladosporium: Double = 0.0) =
        SporeContext(mapOf(SciensanoTaxon.ALTERNARIA to alternaria, SciensanoTaxon.CLADOSPORIUM to cladosporium), ageDays = 1, lastAgeDays = 1)

    @Test
    fun `seuils - élevé au seuil critique de Sciensano, Alternaria modéré dès le seuil de symptômes`() {
        assertEquals(0, Moulds.level(SciensanoTaxon.ALTERNARIA, 99.0))
        assertEquals(1, Moulds.level(SciensanoTaxon.ALTERNARIA, 100.0))
        assertEquals(2, Moulds.level(SciensanoTaxon.ALTERNARIA, 500.0))
        assertEquals(1, Moulds.level(SciensanoTaxon.CLADOSPORIUM, 2_000.0))
        assertEquals(2, Moulds.level(SciensanoTaxon.CLADOSPORIUM, 3_000.0))
        assertNull(Moulds.level(SciensanoTaxon.BASIDIOSPORES, 10_000.0))
    }

    @Test
    fun `allergique aux moisissures, Alternaria au-dessus du seuil critique - rouge, avec la raison`() {
        val advice = Advisor.forHour(hour(), home, mouldAllergic, moulds = spores(alternaria = 600.0))
        assertEquals(Zone.RED, advice.zone)
        assertTrue(advice.issues.any { "Alternaria" in it.text }, advice.issues.toString())
        assertEquals(2, advice.mould!!.level)
    }

    @Test
    fun `sans allergie aux moisissures cochée - aucun effet et pas de ligne moisissures`() {
        val advice = Advisor.forHour(hour(), home, Settings(), moulds = spores(alternaria = 600.0))
        assertEquals(Zone.BLUE, advice.zone)
        assertNull(advice.mould)
    }

    @Test
    fun `comptage de plus de 4 jours - ignoré, mais l'âge du dernier est connu pour l'afficher`() {
        val m = PollenMeasurements(nowMs, listOf(TaxonSeries(SciensanoTaxon.ALTERNARIA, today - 7, listOf(DayCount(today - 7, 800.0)))))
        assertTrue(Moulds.recent(m, nowMs).isEmpty())
        assertEquals(7, Moulds.lastAgeDays(m, nowMs))
    }

    @Test
    fun `pluie - les petites spores de Cladosporium sont moins lessivées que le pollen et Alternaria`() {
        val rain = listOf(PollenWashout.Hour(3.0, 10.0, 95.0, 61))
        val pollenLike = PollenWashout.remainingFractions(rain, Moulds.washoutEfficiency(SciensanoTaxon.ALTERNARIA)).single()
        val cladosporium = PollenWashout.remainingFractions(rain, Moulds.washoutEfficiency(SciensanoTaxon.CLADOSPORIUM)).single()
        assertTrue(cladosporium > pollenLike + 0.15, "Cladosporium $cladosporium, Alternaria $pollenLike")
    }

    @Test
    fun `orage avec des spores d'Alternaria - avertissement d'asthme d'orage`() {
        val advice = Advisor.forHour(hour(weatherCode = 95), home, mouldAllergic, moulds = spores(alternaria = 20.0))
        assertTrue(advice.issues.any { "asthme d'orage" in it.text }, advice.issues.toString())
    }
}
