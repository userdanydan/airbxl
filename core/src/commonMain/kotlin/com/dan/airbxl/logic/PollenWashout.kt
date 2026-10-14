package com.dan.airbxl.logic

import kotlin.math.exp
import kotlin.math.pow

/**
 * Lessivage du pollen par la pluie : quelle part du pollen reste dans l'air, heure par heure.
 *
 * Pourquoi un modèle physique : les études mesurent l'effet, mais n'en donnent pas un taux unique.
 * Observations qu'il doit reproduire :
 *  - pluie faible (bruine) : peu ou pas de baisse ; baisse nette à partir de ~5 mm/h (Kluska, Piotrowicz &
 *    Kasprzyk 2020, Agricultural and Forest Meteorology 291, comptages horaires aulne/bouleau/graminées) ;
 *  - ≥ 2 mm sur la journée suffit à faire baisser les graminées (Davies 1974, Londres) ; −37 % en moyenne les
 *    jours de pluie par rapport aux jours de soleil (Zhanjiang 2020) ;
 *  - après la pluie, les concentrations remontent en quelques heures (le pollen est réémis et ramené par le vent).
 *
 * Le modèle, pour une colonne d'air au-dessus d'Anderlecht, avec f = pollen restant / pollen d'un air sec :
 *  1. Captage par les gouttes (lessivage sous le nuage) : taux Λ = 3·E·R / (2·D), R l'intensité de pluie,
 *     D le diamètre typique des gouttes (Marshall-Palmer : D ≈ 0,89·R^0,21 mm), E l'efficacité de captage.
 *     Avec R en mm/h, Λ (par heure) = 1,5·E·R^0,79 / 0,89.
 *  2. Renouvellement : le vent remplace l'air lavé par de l'air venu d'ailleurs, au rythme k = vent / taille de
 *     la zone de pluie ([RAIN_AREA_KM]), jamais moins que l'échange turbulent avec l'air au-dessus.
 *  3. Pendant la pluie, f tend vers l'équilibre k / (k + Λ) avec la constante de temps 1 / (k + Λ).
 *  4. Après la pluie, f revient vers 1 avec la constante de temps « séchage + renouvellement » : les anthères
 *     ne relâchent leur pollen qu'une fois sèches (plus lent par air humide, plus rapide avec du vent).
 *  5. Orage : AUCUN crédit de lessivage. Au début d'un orage, les grains gorgés d'eau éclatent (choc osmotique)
 *     et libèrent des fragments allergisants assez fins pour descendre dans les bronches : c'est « l'asthme
 *     d'orage ». Le conseil le signale à part (voir [Advisor]).
 *
 * Ordres de grandeur (vent 10 km/h) : bruine 0,2 mm/h → ~82 % restant après 1 h ; 1 mm/h → ~52 % ;
 * 5 mm/h → ~19 % ; puis, par 90 % d'humidité, retour à ~42 % après 1 h, ~70 % après 3 h, ~89 % après 6 h.
 *
 * Choix prudent, pour les allergiques : les hypothèses incertaines (taille de la zone de pluie, efficacité)
 * sont prises du côté qui SOUS-estime le lessivage : on ne promet pas un air propre qui ne l'est pas.
 *
 * Ce modèle s'applique aux mesures de Sciensano (moyennes journalières, qui ne savent rien de la pluie de
 * l'heure), PAS à la prévision Copernicus, qui calcule déjà elle-même le dépôt humide : le réduire une
 * seconde fois compterait la pluie deux fois.
 */
object PollenWashout {

    /**
     * Efficacité de captage d'un grain de pollen (20–30 µm) par une goutte de pluie millimétrique.
     * Les grains de cette taille ne contournent pas la goutte (régime d'impaction inertielle) : efficacités
     * de 0,5 à ~1 dans la littérature sur le lessivage des grosses particules. 0,7 = valeur centrale.
     */
    const val COLLECTION_EFFICIENCY = 0.7

    /**
     * Taille de la zone de pluie (km) qui fixe le renouvellement de l'air par le vent. 10 km : une averse ou
     * une cellule convective. Une pluie frontale couvre bien plus (100 km et plus) et laverait l'air plus
     * longtemps ; prendre 10 km sous-estime donc le lessivage (choix prudent, voir l'en-tête).
     */
    const val RAIN_AREA_KM = 10.0

    /**
     * Renouvellement minimal (par heure) même sans vent : échange turbulent avec l'air au-dessus de la
     * couche lavée. Évite qu'un air calme reste « parfaitement lavé » pendant des heures.
     */
    const val MIN_RENEWAL_PER_HOUR = 0.3

    /**
     * Efficacité de captage des spores de Cladosporium (4 à 12 µm, plus petites qu'un grain de pollen) : à cette
     * taille, une partie suit le flux d'air autour de la goutte au lieu de la heurter. Valeur basse de la plage
     * d'impaction (~0,2–0,5) : on suppose un lessivage plus faible que pour le pollen. Les spores d'Alternaria
     * (20 à 60 µm) se comportent comme le pollen ([COLLECTION_EFFICIENCY]).
     * Limite connue : ces moisissures sont des « spores de temps sec » (libérées par temps sec et venteux) ;
     * d'autres spores (basidiospores, ascospores) AUGMENTENT après la pluie : elles ne sont pas dans le profil.
     */
    const val SMALL_SPORE_EFFICIENCY = 0.3

    /** En dessous (mm/h), pas de lessivage : 0,1 mm/h est aussi la résolution des données d'Open-Meteo. */
    const val MIN_RAIN_MM_H = 0.1

    /** Codes météo OMM des orages (95 : orage, 96 et 99 : orage avec grêle), tels que fournis par Open-Meteo. */
    fun isThunderstorm(weatherCode: Int): Boolean = weatherCode in 95..99

    /** Météo d'une heure, réduite à ce qui compte pour le lessivage. */
    data class Hour(
        /** mm/h. */
        val precipitation: Double,
        /** km/h. */
        val windSpeed: Double,
        /** % d'humidité relative. */
        val humidity: Double,
        val weatherCode: Int,
    )

    /**
     * Part du pollen restant (0 à 1) à la FIN de chaque heure de [hours], données dans l'ordre chronologique,
     * en partant d'un air non lavé avant la première. Donner quelques heures passées en tête de liste
     * (voir `Snapshot.recentHours`) : une averse d'il y a 2 h compte encore.
     */
    fun remainingFractions(hours: List<Hour>, efficiency: Double = COLLECTION_EFFICIENCY): List<Double> {
        var f = 1.0
        return hours.map { h ->
            val renewal = renewalPerHour(h.windSpeed)
            f = when {
                isThunderstorm(h.weatherCode) -> 1.0 // pas de crédit : voir l'en-tête (asthme d'orage)
                h.precipitation >= MIN_RAIN_MM_H -> {
                    val scavenging = scavengingPerHour(h.precipitation, efficiency)
                    val equilibrium = renewal / (renewal + scavenging)
                    equilibrium + (f - equilibrium) * exp(-(renewal + scavenging))
                }
                else -> 1 - (1 - f) * exp(-1 / (dryingHours(h.humidity, h.windSpeed) + 1 / renewal))
            }
            f
        }
    }

    /** Taux de captage par la pluie Λ, par heure, pour une intensité [rainMmH] (voir l'en-tête, point 1). */
    fun scavengingPerHour(rainMmH: Double, efficiency: Double = COLLECTION_EFFICIENCY): Double =
        if (rainMmH < MIN_RAIN_MM_H) 0.0 else 1.5 * efficiency * rainMmH.pow(0.79) / 0.89

    /** Renouvellement de l'air par le vent, par heure (voir l'en-tête, point 2). */
    fun renewalPerHour(windKmH: Double): Double = maxOf(MIN_RENEWAL_PER_HOUR, windKmH / RAIN_AREA_KM)

    /**
     * Temps (h) avant que les fleurs, sèches, relâchent à nouveau leur pollen. Les anthères s'ouvrent quand
     * l'air s'assèche : ~1 h par air sec (< 70 %), ~2 h entre 70 et 85 %, ~3 h au-delà ; le vent accélère
     * l'évaporation (à 20 km/h, deux fois plus vite).
     */
    fun dryingHours(humidity: Double, windKmH: Double): Double {
        val base = when {
            humidity < 70 -> 1.0
            humidity < 85 -> 2.0
            else -> 3.0
        }
        return base / (1 + windKmH / 20)
    }
}
