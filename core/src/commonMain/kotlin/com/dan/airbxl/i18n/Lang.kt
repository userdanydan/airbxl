package com.dan.airbxl.i18n

import com.dan.airbxl.logic.Settings

/**
 * Langues de l'appli : les deux langues officielles de Bruxelles, plus l'anglais pour les
 * nombreux habitants qui ne parlent ni l'une ni l'autre.
 *
 * Les textes eux-mêmes sont dans i18n/messages_{fr,nl,en}.properties (racine du dépôt), compilés
 * en Kotlin par la tâche Gradle :core:generateMessages (voir core/build.gradle.kts).
 *
 * Le code (« fr », « nl », « en ») est stocké dans [Settings.language], synchronisé avec le compte,
 * et envoyé au serveur (en-tête Accept-Language) : il choisit aussi la langue des notifications du
 * cron, des messages d'erreur et des e-mails.
 */
enum class Lang(
    val code: String,
    /** Nom de la langue dans la langue elle-même (sélecteur). */
    val nativeName: String,
    /**
     * Locale des conventions de nombres et d'heures (voir Formats.kt) : français et néerlandais de
     * Belgique ; anglais britannique (point décimal), cohérent avec l'orthographe des textes.
     */
    val localeTag: String,
) {
    FR("fr", "Français", "fr-BE"),
    NL("nl", "Nederlands", "nl-BE"),
    EN("en", "English", "en-GB");

    companion object {
        /**
         * Langue stockée → [Lang]. Absente (réglages antérieurs aux traductions, tous en français)
         * → français ; code inconnu → anglais.
         */
        fun of(code: String?): Lang = when (code) {
            null -> FR
            else -> entries.firstOrNull { it.code == code } ?: EN
        }

        /**
         * Premier lancement : langue du téléphone ou du navigateur (« nl-BE », « fr », « de-DE »…).
         * Français et néerlandais reconnus quelle que soit la région ; toute autre langue → anglais,
         * la langue commune la plus probable à Bruxelles.
         */
        fun fromSystem(languageTag: String?): Lang {
            val primary = languageTag?.substringBefore('-')?.substringBefore('_')?.lowercase()
            return entries.firstOrNull { it.code == primary } ?: EN
        }
    }
}

/**
 * Traducteur pour une langue : `t(K.ADVICE_RAIN, 80)` → « Pluie (80 % de risque) ».
 * Les {0}, {1}… du texte sont remplacés par les arguments, dans l'ordre.
 */
class Tr(val lang: Lang) {
    private val messages = when (lang) {
        Lang.FR -> messagesFr
        Lang.NL -> messagesNl
        Lang.EN -> messagesEn
    }

    // ---------- Nombres et heures, selon les conventions de la langue (API de la plateforme) ----------

    /** Nombre à [decimals] décimales : « 21,5 » (fr, nl), « 21.5 » (en). */
    fun num(value: Double, decimals: Int = 1): String = platformDecimal(value, decimals, lang.localeTag)

    /** Entier avec séparateur de milliers : « 1 234 » (fr), « 1.234 » (nl), « 1,234 » (en). */
    fun int(value: Number): String = platformInteger(value.toLong(), lang.localeTag)

    /** Pourcentage arrondi ; [percent] est déjà en % : « 55 % » (fr), « 55% » (nl, en). */
    fun percent(percent: Double): String = platformPercent(percent, lang.localeTag)

    /** Heure courte : « 07:05 ». */
    fun clock(hour: Int, minute: Int): String = platformClock(hour, minute, lang.localeTag)

    /** Heure pleine (axes, réglages, notes du plan) : « 07:00 ». */
    fun hour(hour: Int): String = clock(hour, 0)

    operator fun invoke(key: String, vararg args: Any?): String {
        // Clé inconnue : impossible avec les constantes K ; possible avec une clé construite
        // (ex. "belaqi.$niveau") hors bornes. On affiche la clé plutôt que de planter.
        val template = messages[key] ?: return key
        return args.foldIndexed(template) { i, text, arg -> text.replace("{$i}", arg.toString()) }
    }
}

/** Langue effective des réglages. */
val Settings.lang: Lang get() = Lang.of(language)

/** Traducteur dans la langue des réglages (utilisé par Advisor, Planner, AlertEngine, le serveur…). */
val Settings.tr: Tr get() = Tr(lang)

/** Toutes les clés et textes d'une langue (tests de traduction). */
internal fun allMessages(lang: Lang): Map<String, String> = when (lang) {
    Lang.FR -> messagesFr
    Lang.NL -> messagesNl
    Lang.EN -> messagesEn
}
