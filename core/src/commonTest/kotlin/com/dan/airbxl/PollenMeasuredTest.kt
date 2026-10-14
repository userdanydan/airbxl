package com.dan.airbxl

import com.dan.airbxl.data.AirValues
import com.dan.airbxl.data.DayCount
import com.dan.airbxl.data.HourForecast
import com.dan.airbxl.data.Pollen
import com.dan.airbxl.data.PollenMeasurements
import com.dan.airbxl.data.SciensanoTaxon
import com.dan.airbxl.data.TaxonSeries
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.AllergyStrength
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.PollenSource
import com.dan.airbxl.logic.PollenTaxon
import com.dan.airbxl.logic.PollenWashout
import com.dan.airbxl.logic.PollenWashout.Hour
import com.dan.airbxl.logic.Settings
import com.dan.airbxl.logic.Zone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pollen mesuré par Sciensano et lessivage par la pluie : règles de [PollenWashout] et leur effet sur le
 * conseil d'[Advisor]. Les ordres de grandeur attendus sont ceux annoncés dans l'en-tête de [PollenWashout].
 */
class PollenMeasuredTest {
    private fun dry(humidity: Double = 70.0, wind: Double = 10.0) = Hour(0.0, wind, humidity, 0)
    private fun rain(mmH: Double, wind: Double = 10.0) = Hour(mmH, wind, 95.0, 61)
    private fun afterOneHour(h: Hour) = PollenWashout.remainingFractions(listOf(h)).single()

    // ---------- Modèle de lessivage ----------

    @Test
    fun `sans pluie, tout le pollen reste`() {
        assertEquals(listOf(1.0, 1.0, 1.0), PollenWashout.remainingFractions(listOf(dry(), dry(), dry())))
    }

    @Test
    fun `bruine - effet faible (environ 80 % restent après 1 h)`() {
        assertTrue(afterOneHour(rain(0.2)) in 0.75..0.9)
    }

    @Test
    fun `pluie modérée de 1 mm par heure - environ la moitié rabattue en 1 h`() {
        assertTrue(afterOneHour(rain(1.0)) in 0.45..0.6)
    }

    @Test
    fun `pluie forte de 5 mm par heure - baisse nette (moins d'un quart restant)`() {
        assertTrue(afterOneHour(rain(5.0)) < 0.25)
    }

    @Test
    fun `le vent ramène de l'air non lavé - moins de lessivage par vent fort`() {
        assertTrue(afterOneHour(rain(5.0, wind = 30.0)) > afterOneHour(rain(5.0, wind = 10.0)) + 0.15)
    }

    @Test
    fun `après une averse forte, le pollen revient en quelques heures (90 % d'humidité)`() {
        val f = PollenWashout.remainingFractions(listOf(rain(5.0)) + List(6) { dry(humidity = 90.0) })
        assertTrue(f[1] in 0.35..0.5, "1 h après : ${f[1]}")
        assertTrue(f[3] in 0.6..0.8, "3 h après : ${f[3]}")
        assertTrue(f[6] in 0.85..0.95, "6 h après : ${f[6]}")
    }

    @Test
    fun `air sec - les fleurs sèchent vite et le pollen revient plus tôt qu'à 90 % d'humidité`() {
        val humid = PollenWashout.remainingFractions(listOf(rain(5.0), dry(humidity = 90.0)))[1]
        val dryAir = PollenWashout.remainingFractions(listOf(rain(5.0), dry(humidity = 55.0)))[1]
        assertTrue(dryAir > humid)
    }

    @Test
    fun `orage - aucun crédit de lessivage, même sous une pluie forte`() {
        assertEquals(1.0, afterOneHour(Hour(8.0, 10.0, 95.0, weatherCode = 95)))
        assertTrue(PollenWashout.isThunderstorm(99))
        assertTrue(!PollenWashout.isThunderstorm(65))
    }

    // ---------- Mesures Sciensano dans le conseil ----------

    private val nowMs = 1_791_194_400_000L // 5 octobre 2026, 12 h UTC
    private val today = localDay(nowMs)
    private val home = Indoor(21.0, 55.0)
    private val birchAllergic = Settings(pollenTaxa = setOf(PollenTaxon.BIRCH), pollenAllergy = true, allergyStrength = AllergyStrength.STRONG)
    private val clean = AirValues(pm25 = 4.0, pm10 = 9.0, no2 = 8.0, o3 = 45.0)

    private fun measurements(birch: Double, lastDay: Long) = PollenMeasurements(
        fetchedAtMs = nowMs,
        series = listOf(TaxonSeries(SciensanoTaxon.BIRCH, lastDay, listOf(DayCount(lastDay, birch)))),
    )

    private fun hour(weatherCode: Int = 0, copernicusBirch: Double = 0.0) = HourForecast(
        timeMs = nowMs, temperature = 14.0, humidity = 60.0, precipitation = 0.0, precipitationProbability = 0.0,
        weatherCode = weatherCode, windSpeed = 10.0, air = clean, pollen = Pollen(0.0, copernicusBirch, 0.0, 0.0, 0.0),
    )

    @Test
    fun `Copernicus annonce 0 mais Sciensano a compté du bouleau hier - le conseil suit la mesure`() {
        val measured = Advisor.measuredPollen(measurements(birch = 150.0, lastDay = today - 1), nowMs)
        val advice = Advisor.forHour(hour(copernicusBirch = 0.0), home, birchAllergic, measured)
        assertEquals(Zone.RED, advice.zone, advice.issues.toString())
    }

    @Test
    fun `comptage de plus de 4 jours (espèce plus publiée, fin de saison) - ignoré`() {
        val measured = Advisor.measuredPollen(measurements(birch = 150.0, lastDay = today - 5), nowMs)
        assertEquals(0.0, measured!!.birch)
        assertEquals(Zone.BLUE, Advisor.forHour(hour(), home, birchAllergic, measured).zone)
    }

    @Test
    fun `pluie récente - le bouleau mesuré est rabattu, le conseil s'adoucit et le dit`() {
        val measured = Advisor.measuredPollen(measurements(birch = 150.0, lastDay = today - 1), nowMs)
        // 20 % restant : 150 → 30 grains/m³, niveau « modéré » au lieu de « élevé ».
        val advice = Advisor.forHour(hour(), home, birchAllergic, measured, remaining = 0.2)
        assertEquals(Zone.YELLOW, advice.zone, advice.issues.toString())
        assertTrue(advice.positives.any { "Pluie récente" in it }, advice.positives.toString())
    }

    @Test
    fun `la prévision Copernicus n'est pas lessivée une seconde fois (elle compte déjà la pluie)`() {
        val advice = Advisor.forHour(hour(copernicusBirch = 150.0), home, birchAllergic, measured = null, remaining = 0.2)
        assertEquals(Zone.RED, advice.zone)
    }

    @Test
    fun `orage pendant la saison du bouleau - rouge et avertissement d'asthme d'orage`() {
        val measured = Advisor.measuredPollen(measurements(birch = 5.0, lastDay = today - 1), nowMs)
        val advice = Advisor.forHour(hour(weatherCode = 95), home, birchAllergic, measured)
        assertEquals(Zone.RED, advice.zone)
        assertTrue(advice.issues.any { "asthme d'orage" in it.text }, advice.issues.toString())
    }

    @Test
    fun `orage hors saison (aucun pollen coché) - pas d'avertissement d'asthme d'orage`() {
        val advice = Advisor.forHour(hour(weatherCode = 95), home, birchAllergic, Pollen(0.0, 0.0, 0.0, 0.0, 0.0))
        assertTrue(advice.issues.none { "asthme d'orage" in it.text }, advice.issues.toString())
    }

    @Test
    fun `niveaux affichés - arbres, herbacées et moisissures chacun sur son échelle, basidiospores sans niveau`() {
        assertEquals(2, Advisor.measuredLevel(SciensanoTaxon.OAK, 150.0)) // arbre : élevé dès 100
        assertEquals(3, Advisor.measuredLevel(SciensanoTaxon.GRASS, 150.0)) // herbacée : très élevé dès 150
        assertEquals(3, Advisor.measuredLevel(SciensanoTaxon.CLADOSPORIUM, 9_000.0)) // > 2 × seuil critique Sciensano
        assertEquals(null, Advisor.measuredLevel(SciensanoTaxon.BASIDIOSPORES, 9_000.0))
    }

    // ---------- Ce que l'écran affiche du pollen ----------

    @Test
    fun `sans espèce cochée - pas de statut pollen (l'écran invite à cocher ses allergies)`() {
        assertEquals(null, Advisor.forHour(hour(copernicusBirch = 150.0), home, Settings()).pollen)
    }

    @Test
    fun `comptage Sciensano d'hier - statut mesuré, avec son âge et la part rabattue par la pluie`() {
        val m = measurements(birch = 150.0, lastDay = today - 1)
        val age = Advisor.measuredAgeDays(m, birchAllergic.effectivePollenTaxa(), nowMs)
        val status = Advisor.forHour(hour(), home, birchAllergic, Advisor.measuredPollen(m, nowMs), remaining = 0.6, measuredAgeDays = age).pollen!!
        assertEquals(PollenSource.MEASURED, status.source)
        assertEquals(1, status.measuredAgeDays)
        assertEquals(0.6, status.remaining)
        assertEquals(1, status.level) // 150 × 0,6 = 90 grains/m³ : modéré pour un arbre
    }

    @Test
    fun `pas de comptage récent - statut prévision Copernicus, la pluie n'est pas annoncée deux fois`() {
        val status = Advisor.forHour(hour(copernicusBirch = 30.0), home, birchAllergic, remaining = 0.6).pollen!!
        assertEquals(PollenSource.FORECAST, status.source)
        assertEquals(1.0, status.remaining)
        assertEquals(1, status.level)
    }

    @Test
    fun `ni comptage ni prévision - statut aucune donnée`() {
        val noPollen = hour().copy(pollen = null)
        assertEquals(PollenSource.NONE, Advisor.forHour(noPollen, home, birchAllergic).pollen!!.source)
    }

    @Test
    fun `sans profil allergique, les mesures de pollen ne changent rien`() {
        val measured = Advisor.measuredPollen(measurements(birch = 500.0, lastDay = today - 1), nowMs)
        assertEquals(Zone.BLUE, Advisor.forHour(hour(), home, Settings(), measured).zone)
    }
}
