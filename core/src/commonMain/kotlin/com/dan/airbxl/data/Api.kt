package com.dan.airbxl.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.statement.HttpResponse
import io.ktor.http.isSuccess
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/*
 * D'où viennent les données. Quatre sources publiques, gratuites et sans clé, interrogées en parallèle
 * et fusionnées dans un `Snapshot` (« ce qu'on sait à cet instant ») :
 *
 *  1. IRCELINE, carte RIO-IFDM (WMS) : la qualité de l'air interpolée à l'adresse exacte, ~100 m de
 *     résolution, et le BelAQI officiel. C'est la meilleure estimation de l'air « devant la fenêtre ».
 *  2. IRCELINE, mesures des stations (API SOS) : valeurs horaires réelles des stations à moins de 8 km,
 *     en secours de la carte, et pour l'utilisateur qui veut une station précise.
 *  3. Open-Meteo : météo actuelle et prévision horaire (température, humidité, pluie, vent).
 *  4. Open-Meteo Air Quality : prévision de pollution CAMS (Copernicus) et de pollen sur 3 jours.
 *
 * Seule la prévision CAMS permet de planifier, mais sa maille (~10 km) lisse les rues : on la RECALE sur
 * la mesure actuelle, avec un écart qui s'estompe sur ~6 h (voir `corrected`).
 *
 * Organisation du fichier : position de référence ; DTO (formes exactes des réponses JSON, `internal`) ;
 * modèle de l'appli (types propres utilisés partout ailleurs) ; AirRepository (téléchargement et fusion).
 */

/** Position de référence : domicile à Anderlecht. */
const val LOCATION_NAME = "Anderlecht"
const val LOCATION_LAT = 50.835504
const val LOCATION_LON = 4.300397

/** Rayon dans lequel on prend en compte les stations IRCELINE. */
const val STATION_RADIUS_KM = 8.0

/**
 * Heures écoulées gardées pour le lessivage du pollen par la pluie. 6 h : après une averse forte, l'air
 * a retrouvé ~90 % de son pollen au bout de ~6 h dans le modèle de [com.dan.airbxl.logic.PollenWashout] ;
 * au-delà, une pluie plus ancienne ne change plus rien.
 */
const val RECENT_HOURS = 6

/** Polluants mesurés par IRCELINE (identifiants "phenomenon" de l'API SOS). */
enum class Pollutant(val ircelineId: String, val label: String) {
    PM25("6001", "PM2.5"),
    PM10("5", "PM10"),
    NO2("8", "NO2"),
    O3("7", "O3"),
}

// ---------- DTO IRCELINE (https://geo.irceline.be/sos/api/v1) ----------

@Serializable
internal data class IrcTimeseries(
    val id: String,
    val station: IrcStation,
    val lastValue: IrcValue? = null,
)

@Serializable
internal data class IrcStation(val properties: IrcStationProps, val geometry: IrcGeometry? = null)

/** coordinates = [lon, lat, "NaN"] : le 3e élément est une chaîne, d'où JsonElement. */
@Serializable
internal data class IrcGeometry(val coordinates: List<JsonElement> = emptyList()) {
    val lon: Double? get() = coordinates.getOrNull(0)?.jsonPrimitive?.doubleOrNull
    val lat: Double? get() = coordinates.getOrNull(1)?.jsonPrimitive?.doubleOrNull
}

@Serializable
internal data class IrcStationProps(val id: Int, val label: String)

@Serializable
internal data class IrcValue(val timestamp: Long, val value: Double? = null)

@Serializable
internal data class WmsFeatureCollection(val features: List<WmsFeature> = emptyList())

@Serializable
internal data class WmsFeature(val properties: Map<String, JsonElement>? = null)

// ---------- DTO Open-Meteo ----------

@Serializable
internal data class OmWeather(
    val utc_offset_seconds: Int = 0,
    val current: OmWeatherCurrent,
    val hourly: OmWeatherHourly,
)

@Serializable
internal data class OmWeatherCurrent(
    val time: Long,
    val temperature_2m: Double,
    val relative_humidity_2m: Double,
    val dew_point_2m: Double,
    val apparent_temperature: Double,
    val precipitation: Double,
    val weather_code: Int,
    val wind_speed_10m: Double,
    val wind_gusts_10m: Double,
)

@Serializable
internal data class OmWeatherHourly(
    val time: List<Long>,
    val temperature_2m: List<Double?>,
    val relative_humidity_2m: List<Double?>,
    val precipitation_probability: List<Double?>,
    val precipitation: List<Double?>,
    val weather_code: List<Int?>,
    val wind_speed_10m: List<Double?>,
)

@Serializable
internal data class OmAir(
    val current: OmAirCurrent,
    val hourly: OmAirHourly,
)

@Serializable
internal data class OmAirCurrent(
    val time: Long,
    val pm10: Double? = null,
    val pm2_5: Double? = null,
    val nitrogen_dioxide: Double? = null,
    val ozone: Double? = null,
)

@Serializable
internal data class OmAirHourly(
    val time: List<Long>,
    val pm10: List<Double?>,
    val pm2_5: List<Double?>,
    val nitrogen_dioxide: List<Double?>,
    val ozone: List<Double?>,
    val alder_pollen: List<Double?> = emptyList(),
    val birch_pollen: List<Double?> = emptyList(),
    val grass_pollen: List<Double?> = emptyList(),
    val mugwort_pollen: List<Double?> = emptyList(),
    val ragweed_pollen: List<Double?> = emptyList(),
)

// ---------- Modèle applicatif ----------

/** Dernière mesure d'une station IRCELINE pour un polluant, avec sa distance à la position de référence. */
data class StationReading(
    val stationId: Int,
    val stationLabel: String,
    val value: Double,
    val timestampMs: Long,
    val distanceKm: Double,
)

/** Mesures réelles IRCELINE pour un polluant, autour de la position de référence. */
data class MeasuredPollutant(
    val pollutant: Pollutant,
    val readings: List<StationReading>,
) {
    /**
     * stationId = null : moyenne pondérée par l'inverse du carré de la distance
     * (la station la plus proche pèse le plus).
     */
    fun valueFor(stationId: Int?): Double? {
        if (stationId != null) return readings.firstOrNull { it.stationId == stationId }?.value
        if (readings.isEmpty()) return null
        val weights = readings.map { 1.0 / maxOf(it.distanceKm, 0.5).let { d -> d * d } }
        return readings.indices.sumOf { readings[it].value * weights[it] } / weights.sum()
    }

    /** Heure de la mesure la plus récente (« mesure de 11:00 » dans l'appli). */
    fun timestampFor(stationId: Int?): Long? =
        (if (stationId == null) readings else readings.filter { it.stationId == stationId })
            .maxOfOrNull { it.timestampMs }
}

/** Concentrations en µg/m³ des 4 polluants du BelAQI ; null = donnée indisponible (jamais 0 par défaut). */
data class AirValues(
    val pm25: Double?,
    val pm10: Double?,
    val no2: Double?,
    val o3: Double?,
)

/** Pollen par espèce, en grains/m³ (prévision CAMS). */
data class Pollen(
    val alder: Double,
    val birch: Double,
    val grass: Double,
    val mugwort: Double,
    val ragweed: Double,
) {
    val max: Double get() = maxOf(alder, birch, grass, mugwort, ragweed)
}

/** Météo observée à l'instant (Open-Meteo, mise à jour toutes les 15 min). */
data class CurrentWeather(
    val timeMs: Long,
    val temperature: Double,
    val humidity: Double,
    val dewPoint: Double,
    val apparentTemperature: Double,
    val precipitation: Double,
    val weatherCode: Int,
    val windSpeed: Double,
    val windGusts: Double,
)

/** Une heure de la prévision : météo prévue + air prévu (recalé) + pollen. Unité de base du Planner. */
data class HourForecast(
    val timeMs: Long,
    val temperature: Double,
    val humidity: Double,
    val precipitation: Double,
    val precipitationProbability: Double,
    val weatherCode: Int,
    val windSpeed: Double,
    /** Prévision CAMS (Copernicus), corrigée par les mesures IRCELINE. */
    val air: AirValues,
    val pollen: Pollen?,
)

/**
 * Météo d'une heure déjà écoulée. Sert au lessivage du pollen par la pluie ([com.dan.airbxl.logic.PollenWashout]) :
 * une averse d'il y a 2 h laisse encore un air « lavé », il faut donc connaître la pluie, le vent et
 * l'humidité des heures précédentes, pas seulement ceux de l'heure en cours.
 */
@Serializable
data class PastHour(
    val timeMs: Long,
    /** mm tombés pendant l'heure (Open-Meteo `precipitation`, = intensité moyenne en mm/h). */
    val precipitation: Double,
    /** km/h à 10 m. */
    val windSpeed: Double,
    /** % d'humidité relative à 2 m. */
    val humidity: Double,
    /** Code météo OMM (95 à 99 = orage). */
    val weatherCode: Int,
)

/**
 * Carte interpolée RIO-IFDM d'IRCELINE (celle de l'app BelAir) lue à la position exacte :
 * mesures des stations + occupation du sol + trafic, résolution ~100 m, mise à jour horaire.
 */
data class InterpolatedAir(
    val values: AirValues,
    /** Indice BelAQI officiel calculé par IRCELINE pour ce point. */
    val belAqi: Int?,
)

/**
 * Tout ce qu'on sait à un instant, assemblé par [AirRepository.load] : météo actuelle, air mesuré
 * (carte et stations), air du modèle, et prévision horaire. Immuable : un rafraîchissement produit un
 * nouveau Snapshot. Les fonctions ci-dessous choisissent la meilleure source selon le réglage station.
 */
data class Snapshot(
    val fetchedAtMs: Long,
    val weather: CurrentWeather,
    val interpolated: InterpolatedAir?,
    val measured: Map<Pollutant, MeasuredPollutant>,
    val modelAirNow: AirValues,
    val pollenNow: Pollen?,
    val hourly: List<HourForecast>,
    /** Les [RECENT_HOURS] heures écoulées avant la première heure de [hourly], de la plus ancienne à la plus récente. */
    val recentHours: List<PastHour> = emptyList(),
    /**
     * Comptages quotidiens de Sciensano (station de Bruxelles), récoltés par NOTRE serveur (`GET /pollen`) :
     * null tant qu'ils ne sont pas arrivés (l'API Render peut mettre une minute à se réveiller) ou si elle
     * est injoignable. Le conseil fonctionne sans, avec la seule prévision Copernicus.
     */
    val pollenMeasurements: PollenMeasurements? = null,
) {
    /** Stations proches disponibles, de la plus proche à la plus lointaine. */
    val stations: List<StationReading>
        get() = measured.values.flatMap { it.readings }
            .distinctBy { it.stationId }
            .sortedBy { it.distanceKm }

    /** Air mesuré par les stations : la station choisie, ou la moyenne pondérée des stations proches. */
    fun stationAir(stationId: Int?): AirValues = AirValues(
        pm25 = measured[Pollutant.PM25]?.valueFor(stationId),
        pm10 = measured[Pollutant.PM10]?.valueFor(stationId),
        no2 = measured[Pollutant.NO2]?.valueFor(stationId),
        o3 = measured[Pollutant.O3]?.valueFor(stationId),
    )

    /** true si on utilise l'interpolation RIO-IFDM (mode auto et données disponibles). */
    fun usesInterpolation(stationId: Int?): Boolean = stationId == null && interpolated != null

    /**
     * Valeurs IRCELINE : interpolation RIO-IFDM à la position (mode auto),
     * sinon stations (station choisie, ou stations proches pondérées).
     */
    fun measuredAir(stationId: Int?): AirValues {
        val st = stationAir(stationId)
        val rio = interpolated?.values?.takeIf { stationId == null } ?: return st
        return AirValues(rio.pm25 ?: st.pm25, rio.pm10 ?: st.pm10, rio.no2 ?: st.no2, rio.o3 ?: st.o3)
    }

    /** BelAQI officiel IRCELINE à la position (null si station choisie à la main ou indisponible). */
    fun officialBelAqi(stationId: Int?): Int? = interpolated?.belAqi?.takeIf { stationId == null }

    /** Mesure IRCELINE si disponible, sinon modèle CAMS. */
    fun airNow(stationId: Int?): AirValues {
        val m = measuredAir(stationId)
        return AirValues(
            pm25 = m.pm25 ?: modelAirNow.pm25,
            pm10 = m.pm10 ?: modelAirNow.pm10,
            no2 = m.no2 ?: modelAirNow.no2,
            o3 = m.o3 ?: modelAirNow.o3,
        )
    }
}

/**
 * Une source de données principale (Open-Meteo) a répondu par une erreur HTTP (429 quota, 5xx panne…)
 * ou n'a pas répondu à temps. Distincte d'un JSON invalide : l'appli peut dire « source indisponible ».
 */
class SourceUnavailableException(val source: String, val status: Int?) :
    Exception("$source indisponible" + (status?.let { " (HTTP $it)" } ?: ""))

/**
 * Client HTTP de production : délais bornés. Sans eux, une API lente bloquerait le rafraîchissement
 * (appli) ou le passage du cron (serveur) indéfiniment.
 */
fun defaultHttpClient(): HttpClient = HttpClient {
    install(HttpTimeout) {
        connectTimeoutMillis = 10_000
        requestTimeoutMillis = 20_000
    }
}

/**
 * Télécharge les quatre sources et les fusionne. Le [client] HTTP est injectable : en production celui de
 * [defaultHttpClient], dans les tests un client simulé qui rejoue des réponses réelles enregistrées
 * (testdata/api).
 *
 * Politique de panne : les sources IRCELINE sont « bonus » (une panne donne des listes vides, on se
 * rabat sur le modèle) ; les sources Open-Meteo sont indispensables (sans elles pas de prévision, donc
 * pas de plan) : leur panne lève [SourceUnavailableException], affichée à l'utilisateur.
 */
class AirRepository(
    private val client: HttpClient = defaultHttpClient(),
) {
    // ignoreUnknownKeys : les API ajoutent des champs sans prévenir ; coerceInputValues : un null là où on
    // attend une valeur par défaut prend la valeur par défaut au lieu de faire échouer tout le décodage.
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /**
     * Charge tout, EN PARALLÈLE (4 polluants IRCELINE + météo + modèle + 5 couches de carte : une dizaine
     * de requêtes, qui prendraient plusieurs secondes l'une après l'autre). [nowMs] sert à écarter les
     * mesures trop anciennes et les heures de prévision passées.
     */
    suspend fun load(nowMs: Long): Snapshot = coroutineScope {
        val measured = Pollutant.entries.map { p -> async { p to fetchIrceline(p, nowMs) } }
        val weather = async { fetchWeather() }
        val air = async { fetchAirModel() }
        val interpolated = async { fetchInterpolated() }

        val w = weather.await()
        val a = air.await()
        val measuredMap = measured.associate { d ->
            val (p, readings) = d.await()
            p to MeasuredPollutant(p, readings)
        }
        buildSnapshot(nowMs, w, a, interpolated.await(), measuredMap)
    }

    /**
     * Mesures d'un polluant par toutes les stations belges, réduites à celles qui comptent : à moins de
     * [STATION_RADIUS_KM] et mesurées il y a moins de 3 h (certaines stations sont arrêtées depuis des mois
     * mais restent dans l'API avec leur dernière valeur). Panne ou réponse illisible : liste vide.
     */
    private suspend fun fetchIrceline(p: Pollutant, nowMs: Long): List<StationReading> = runCatching {
        val body = client.get(
            "https://geo.irceline.be/sos/api/v1/timeseries?phenomenon=${p.ircelineId}&expanded=true"
        ).bodyAsText()
        json.decodeFromString<List<IrcTimeseries>>(body)
            .mapNotNull { ts ->
                val g = ts.station.geometry ?: return@mapNotNull null
                val distance = distanceKm(g.lat ?: return@mapNotNull null, g.lon ?: return@mapNotNull null)
                if (distance > STATION_RADIUS_KM) return@mapNotNull null
                val lv = ts.lastValue ?: return@mapNotNull null
                val v = lv.value ?: return@mapNotNull null
                // On ignore les stations dont la dernière mesure a plus de 3 h.
                if (nowMs - lv.timestamp > 3 * 3_600_000L || v < 0) return@mapNotNull null
                StationReading(
                    stationId = ts.station.properties.id,
                    stationLabel = ts.station.properties.label,
                    value = v,
                    timestampMs = lv.timestamp,
                    distanceKm = distance,
                )
            }
    }.getOrDefault(emptyList())

    /** Lit les couches RIO-IFDM (WMS GetFeatureInfo) au point exact. */
    private suspend fun fetchInterpolated(): InterpolatedAir? = coroutineScope {
        val belAqi = async { fetchRioLayer("belaqi") }
        val pm25 = async { fetchRioLayer("pm25_hmean") }
        val pm10 = async { fetchRioLayer("pm10_hmean") }
        val no2 = async { fetchRioLayer("no2_hmean") }
        val o3 = async { fetchRioLayer("o3_hmean") }
        val values = AirValues(pm25.await(), pm10.await(), no2.await(), o3.await())
        val index = belAqi.await()?.roundToInt()?.takeIf { it in 1..10 }
        if (index == null && values == AirValues(null, null, null, null)) null
        else InterpolatedAir(values, index)
    }

    /**
     * Une couche de la carte RIO-IFDM (BelAQI, PM2.5…) lue au point exact, par une requête WMS « GetFeatureInfo »
     * sur une minuscule zone autour de la position. Valeur absente ou négative (hors carte) : null.
     */
    private suspend fun fetchRioLayer(layer: String): Double? = runCatching {
        val d = 0.0005
        val bbox = "${LOCATION_LON - d},${LOCATION_LAT - d},${LOCATION_LON + d},${LOCATION_LAT + d}"
        val url = "https://geo.irceline.be/rioifdm/wms?SERVICE=WMS&VERSION=1.1.1&REQUEST=GetFeatureInfo" +
            "&LAYERS=$layer&QUERY_LAYERS=$layer&STYLES=&SRS=EPSG:4326&BBOX=$bbox" +
            "&WIDTH=3&HEIGHT=3&X=1&Y=1&INFO_FORMAT=application/json"
        json.decodeFromString<WmsFeatureCollection>(client.get(url).bodyAsText())
            .features.firstOrNull()?.properties?.get("GRAY_INDEX")
            ?.jsonPrimitive?.doubleOrNull
            ?.takeIf { it >= 0 && it.isFinite() }
    }.getOrNull()

    /** Distance approximative (projection équirectangulaire, suffisante à quelques km). */
    private fun distanceKm(lat: Double, lon: Double): Double {
        val kmPerDegLon = 111.32 * cos(LOCATION_LAT * kotlin.math.PI / 180)
        return hypot((lon - LOCATION_LON) * kmPerDegLon, (lat - LOCATION_LAT) * 110.57)
    }

    /**
     * Météo actuelle et prévision horaire (instants en secondes Unix, UTC) : les [RECENT_HOURS] heures écoulées
     * (pluie récente, nécessaire même juste après minuit) puis 72 h. `forecast_hours` et non `forecast_days` :
     * combiné à `past_hours`, `forecast_days` est ignoré par Open-Meteo, qui renvoie alors 16 jours.
     */
    private suspend fun fetchWeather(): OmWeather {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$LOCATION_LAT&longitude=$LOCATION_LON" +
            "&current=temperature_2m,relative_humidity_2m,dew_point_2m,apparent_temperature,precipitation,weather_code,wind_speed_10m,wind_gusts_10m" +
            "&hourly=temperature_2m,relative_humidity_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m" +
            "&timezone=Europe%2FBrussels&forecast_hours=72&past_hours=$RECENT_HOURS&timeformat=unixtime"
        return json.decodeFromString(fetchPrimary("Open-Meteo", url))
    }

    /** Modèle CAMS : pollution actuelle et prévue, pollen prévu, sur 3 jours. */
    private suspend fun fetchAirModel(): OmAir {
        val url = "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=$LOCATION_LAT&longitude=$LOCATION_LON" +
            "&current=pm10,pm2_5,nitrogen_dioxide,ozone" +
            "&hourly=pm10,pm2_5,nitrogen_dioxide,ozone,alder_pollen,birch_pollen,grass_pollen,mugwort_pollen,ragweed_pollen" +
            "&timezone=Europe%2FBrussels&forecast_days=3&timeformat=unixtime"
        return json.decodeFromString(fetchPrimary("Open-Meteo Air Quality", url))
    }

    /**
     * Sources principales (météo, modèle d'air) : sans elles pas de conseil, donc une panne doit
     * remonter clairement. Statut HTTP vérifié avant de lire le corps (une page d'erreur HTML n'est pas
     * du JSON) ; délai dépassé ou réseau coupé → même exception.
     */
    private suspend fun fetchPrimary(source: String, url: String): String {
        val res: HttpResponse = try {
            client.get(url)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SourceUnavailableException(source, null)
        }
        if (!res.status.isSuccess()) throw SourceUnavailableException(source, res.status.value)
        return res.bodyAsText()
    }

    /**
     * Fusion des sources : référence « mesurée » = la carte à la position (sinon la moyenne pondérée des
     * stations) ; prévision = météo Open-Meteo + air CAMS recalé sur cette référence ; on ne garde que
     * l'heure en cours et les 47 suivantes.
     */
    private fun buildSnapshot(
        nowMs: Long,
        w: OmWeather,
        a: OmAir,
        interpolated: InterpolatedAir?,
        measured: Map<Pollutant, MeasuredPollutant>,
    ): Snapshot {
        val modelNow = AirValues(a.current.pm2_5, a.current.pm10, a.current.nitrogen_dioxide, a.current.ozone)
        val stationsAvg = AirValues(
            measured[Pollutant.PM25]?.valueFor(null),
            measured[Pollutant.PM10]?.valueFor(null),
            measured[Pollutant.NO2]?.valueFor(null),
            measured[Pollutant.O3]?.valueFor(null),
        )
        // Référence pour recaler la prévision : l'interpolation à la position, sinon les stations.
        val rio = interpolated?.values
        val measuredAvg = AirValues(
            rio?.pm25 ?: stationsAvg.pm25,
            rio?.pm10 ?: stationsAvg.pm10,
            rio?.no2 ?: stationsAvg.no2,
            rio?.o3 ?: stationsAvg.o3,
        )
        val airIndex = a.hourly.time.withIndex().associate { (i, t) -> t to i }
        val nowSec = nowMs / 1000

        // Heures écoulées (pluie, vent, humidité) : l'air peut encore être « lavé » par une averse récente.
        val recent = w.hourly.time.indices
            .filter { i -> w.hourly.time[i] + 3600 < nowSec && w.hourly.time[i] + 3600 * (RECENT_HOURS + 1) >= nowSec }
            .map { i ->
                PastHour(
                    timeMs = w.hourly.time[i] * 1000,
                    precipitation = w.hourly.precipitation[i] ?: 0.0,
                    windSpeed = w.hourly.wind_speed_10m[i] ?: 0.0,
                    humidity = w.hourly.relative_humidity_2m[i] ?: w.current.relative_humidity_2m,
                    weatherCode = w.hourly.weather_code[i] ?: 0,
                )
            }.takeLast(RECENT_HOURS)

        val hours = w.hourly.time.indices.mapNotNull { i ->
            val t = w.hourly.time[i]
            if (t + 3600 < nowSec) return@mapNotNull null
            val j = airIndex[t]
            val hoursAhead = ((t - nowSec).coerceAtLeast(0)) / 3600.0
            fun model(list: List<Double?>) = j?.let { list.getOrNull(it) }
            HourForecast(
                timeMs = t * 1000,
                temperature = w.hourly.temperature_2m[i] ?: w.current.temperature_2m,
                humidity = w.hourly.relative_humidity_2m[i] ?: w.current.relative_humidity_2m,
                precipitation = w.hourly.precipitation[i] ?: 0.0,
                precipitationProbability = w.hourly.precipitation_probability[i] ?: 0.0,
                weatherCode = w.hourly.weather_code[i] ?: 0,
                windSpeed = w.hourly.wind_speed_10m[i] ?: 0.0,
                air = AirValues(
                    pm25 = corrected(model(a.hourly.pm2_5), modelNow.pm25, measuredAvg.pm25, hoursAhead),
                    pm10 = corrected(model(a.hourly.pm10), modelNow.pm10, measuredAvg.pm10, hoursAhead),
                    no2 = corrected(model(a.hourly.nitrogen_dioxide), modelNow.no2, measuredAvg.no2, hoursAhead),
                    o3 = corrected(model(a.hourly.ozone), modelNow.o3, measuredAvg.o3, hoursAhead),
                ),
                pollen = j?.let { pollenAt(a.hourly, it) },
            )
        }.take(48)

        val c = w.current
        return Snapshot(
            fetchedAtMs = nowMs,
            weather = CurrentWeather(
                timeMs = c.time * 1000,
                temperature = c.temperature_2m,
                humidity = c.relative_humidity_2m,
                dewPoint = c.dew_point_2m,
                apparentTemperature = c.apparent_temperature,
                precipitation = c.precipitation,
                weatherCode = c.weather_code,
                windSpeed = c.wind_speed_10m,
                windGusts = c.wind_gusts_10m,
            ),
            interpolated = interpolated,
            measured = measured,
            modelAirNow = modelNow,
            pollenNow = hours.firstOrNull()?.pollen,
            hourly = hours,
            recentHours = recent,
        )
    }

    /** Pollen de l'heure [i] ; null si le modèle ne fournit pas de pollen (hors saison ou hors zone couverte). */
    private fun pollenAt(h: OmAirHourly, i: Int): Pollen? {
        if (h.grass_pollen.isEmpty()) return null
        return Pollen(
            alder = h.alder_pollen.getOrNull(i) ?: 0.0,
            birch = h.birch_pollen.getOrNull(i) ?: 0.0,
            grass = h.grass_pollen.getOrNull(i) ?: 0.0,
            mugwort = h.mugwort_pollen.getOrNull(i) ?: 0.0,
            ragweed = h.ragweed_pollen.getOrNull(i) ?: 0.0,
        )
    }

    /**
     * Le modèle CAMS est à maille large ; on le recale sur la mesure réelle IRCELINE
     * avec un écart qui s'estompe sur ~6 h (au-delà, on fait confiance au modèle).
     */
    private fun corrected(model: Double?, modelNow: Double?, measuredNow: Double?, hoursAhead: Double): Double? {
        if (model == null) return measuredNow
        if (modelNow == null || measuredNow == null) return model
        val bias = measuredNow - modelNow
        val weight = kotlin.math.exp(-hoursAhead / 6.0)
        return (model + bias * weight).coerceAtLeast(0.0)
    }
}
