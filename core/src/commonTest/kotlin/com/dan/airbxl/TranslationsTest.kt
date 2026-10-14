package com.dan.airbxl

import com.dan.airbxl.data.AirValues
import com.dan.airbxl.data.HourForecast
import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.i18n.allMessages
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.AlertEngine
import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.HourAdvice
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.OutdoorConditions
import com.dan.airbxl.logic.Planner
import com.dan.airbxl.logic.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Traductions (i18n/messages_*.properties). Mêmes clés et mêmes {n} dans les 3 langues : vérifié
 * au build par :core:generateMessages. Ici : la langue des réglages pilote bien les raisons, le plan
 * et les notifications, et aucun texte n'a été laissé en français par oubli.
 */
class TranslationsTest {
    private val polluted = AirValues(pm25 = 40.0, pm10 = 55.0, no2 = 50.0, o3 = 40.0)
    private val home = Indoor(21.0, 55.0)
    private fun settings(lang: Lang) = Settings(language = lang.code)

    @Test
    fun laLangueDesReglagesPiloteLesRaisonsDuConseil() {
        val out = OutdoorConditions(14.0, 60.0, 0.0, 80.0, 10.0, polluted, null)
        fun reasons(lang: Lang) = Advisor.evaluate(out, home, settings(lang)).issues.map { it.text }

        assertTrue("Pluie (80\u00a0% de risque)" in reasons(Lang.FR), reasons(Lang.FR).toString())
        assertTrue("Regen (80% kans)" in reasons(Lang.NL), reasons(Lang.NL).toString())
        assertTrue("Rain (80% chance)" in reasons(Lang.EN), reasons(Lang.EN).toString())
        assertEquals("BelAQI-index 7 (Slecht)", reasons(Lang.NL).first())
    }

    @Test
    fun anciensReglagesSansLangueRestentEnFrancais() {
        assertEquals(Lang.FR, Lang.of(null))
        assertEquals(Lang.EN, Lang.of("de")) // code inconnu
    }

    @Test
    fun premierLancementLangueDuSystemeSinonAnglais() {
        assertEquals(Lang.NL, Lang.fromSystem("nl-BE"))
        assertEquals(Lang.FR, Lang.fromSystem("fr_BE"))
        assertEquals(Lang.EN, Lang.fromSystem("de-DE"))
        assertEquals(Lang.EN, Lang.fromSystem(null))
    }

    @Test
    fun planEtNotificationsDansLaLangueDeLUtilisateur() {
        val hour = 3_600_000L
        val offset = 7200
        val day0 = 1_790_000_000_000L - (1_790_000_000_000L + offset * 1000L).mod(24 * hour)
        val clean = AirValues(4.0, 9.0, 8.0, 45.0)
        val s = settings(Lang.NL)
        val forecast = (0 until 48).map { i ->
            val h = HourForecast(day0 + i * hour, 14.0, 60.0, 0.0, 0.0, 0, 10.0, clean, null)
            HourAdvice(h, Advisor.forHour(h, home, s))
        }
        val plan = Planner.plan(forecast, day0 + 6 * hour, s, null)
        assertTrue(plan.notes.single().startsWith("2 keer verluchten"), plan.notes.toString())

        val at = plan.sessions.first().startMs + 60_000
        val advice = forecast.first { it.hour.timeMs == plan.sessions.first().startMs }.advice
        val (_, messages) = AlertEngine.evaluate(advice, plan, s, AlertState(), at) { formatTime(it, Tr(Lang.NL)) }
        assertEquals("Verlucht nu (ideaal)", messages.single().title)
        assertTrue(Regex("Volgende: \\d\\d:\\d\\d\\.").containsMatchIn(messages.single().body), messages.single().body)
    }

    @Test
    fun lesValeursSontInsereesALaBonnePlace() {
        assertEquals("over 2 u 05", Tr(Lang.NL)("countdown.hours", 2, "05"))
        assertEquals("14:05", formatTime(13L * 3_600_000 + 5 * 60_000, Tr(Lang.FR)))
        assertEquals("inconnue.cle", Tr(Lang.FR)("inconnue.cle")) // clé construite hors bornes : pas de plantage
    }

    /**
     * Conventions de chaque langue, données par l'API de la plateforme (java.text / java.time ici,
     * Intl dans le navigateur — même base CLDR, voir Formats.kt). Une régression ici = une API
     * détournée ou une locale mal choisie.
     */
    @Test
    fun nombresPourcentagesEtHeuresSelonLesConventionsDeLaLangue() {
        val fr = Tr(Lang.FR); val nl = Tr(Lang.NL); val en = Tr(Lang.EN)
        assertEquals(listOf("21,5", "21,5", "21.5"), listOf(fr.num(21.48), nl.num(21.48), en.num(21.48)))
        assertEquals(listOf("-6,0", "-6,0", "-6.0"), listOf(fr.num(-6.0), nl.num(-6.0), en.num(-6.0)))
        assertEquals(listOf("1.234", "1,234"), listOf(nl.int(1234), en.int(1234)))
        assertEquals("1234", fr.int(1234).filter { it.isDigit() }) // séparateur : espace insécable fine (CLDR)
        assertEquals(listOf("55\u00a0%", "55%", "55%"), listOf(fr.percent(55.4), nl.percent(55.4), en.percent(55.4)))
        assertEquals(listOf("07:05", "07:05", "07:05"), listOf(fr.clock(7, 5), nl.clock(7, 5), en.clock(7, 5)))
        assertEquals("19:00", nl.hour(19))
    }

    /**
     * Un texte identique au français dans une autre langue trahit un oubli de traduction.
     * Exceptions : textes réellement identiques (sigles, noms propres, mots communs).
     */
    @Test
    fun aucunTexteLaisseEnFrancaisDansLesAutresLangues() {
        val sameEverywhere = setOf(
            "app.subtitle", "settings.language.title", "air.source", "forecast.hour_title",
            "advice.pollutant.not_ideal", "advice.pollen", "belaqi.1", "zone.yellow", "alert.test.title",
            "metric.temperature_short", "metric.wind", "forecast.zone_count", "pollen.level.1",
            "advice.pollutant.too_high", "account.title", "settings.indoor.title",
            // Noms latins des moisissures : les mêmes dans toutes les langues.
            "sciensano.CLADOSPORIUM", "sciensano.ALTERNARIA", "sciensano.BASIDIOSPORES",
            // Unités : « grains/m³ » et « spores/m³ » s'écrivent pareil en anglais.
            "pollen.unit.pollen", "pollen.unit.spore",
            "mould.species.0", "mould.species.1",
        )
        val fr = allMessages(Lang.FR)
        for (lang in listOf(Lang.NL, Lang.EN)) {
            val untranslated = allMessages(lang).filter { (k, v) -> k !in sameEverywhere && v == fr[k] }.keys
            assertTrue(untranslated.isEmpty(), "Textes identiques au français en ${lang.code} : $untranslated")
        }
    }
}
