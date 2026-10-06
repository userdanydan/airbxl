package com.dan.airbxl.i18n

/*
 * Mise en forme des nombres et des heures selon les conventions de chaque langue, confiée à l'API
 * de la plateforme plutôt qu'écrite à la main :
 *  - Android et serveur (JVM) : java.text.NumberFormat et java.time.format.DateTimeFormatter ;
 *  - navigateur (Wasm, sans API Java) : Intl.NumberFormat et Intl.DateTimeFormat.
 * Les deux s'appuient sur la même base de conventions internationale (CLDR) : résultats identiques,
 * vérifiés par TranslationsTest et, côté navigateur, par l'e2e « langues ».
 * Exemples : 21,5 / 1 234 / 55 % (fr-BE) · 21,5 / 1.234 / 55% (nl-BE) · 21.5 / 1,234 / 55% (en-GB) ; 07:05 partout.
 */

/** [value] avec exactement [decimals] décimales. */
internal expect fun platformDecimal(value: Double, decimals: Int, localeTag: String): String

/** Entier avec séparateur de milliers. */
internal expect fun platformInteger(value: Long, localeTag: String): String

/** Pourcentage sans décimale ; [percent] est déjà en % (55.0 → « 55 % »). */
internal expect fun platformPercent(percent: Double, localeTag: String): String

/** Heure courte (« 07:05 »), format court officiel de la locale. */
internal expect fun platformClock(hour: Int, minute: Int, localeTag: String): String
