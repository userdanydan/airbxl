# Air Bruxelles

Appli Compose Multiplatform (Android + Web/Wasm) qui indique **quand ouvrir et quand fermer les fenêtres**, pour une position à Anderlecht (constantes `LOCATION_*` dans `shared/.../data/Api.kt`).

## Sources (gratuites, sans clé)
- **IRCELINE** (API SOS `geo.irceline.be`) : PM2.5, PM10, NO2, O3 mesurés en temps réel (horaire) par les stations à moins de 8 km, moyenne pondérée par la distance (Molenbeek, Bd du Midi, Berchem, Forest…).
- **Open-Meteo** : température, humidité relative, point de rosée, vent, pluie (mise à jour toutes les 15 min) + prévisions horaires.
- **Open-Meteo Air Quality (CAMS/Copernicus)** : prévision de pollution et de pollen, recalée sur les mesures IRCELINE.
- **Capteurs du téléphone** (si présents) : température ambiante, humidité, baromètre.

## Algorithme
Chaque heure est classée en 3 zones (`logic/Advisor.kt`) :
- **Bleu – idéal** : *tous* les critères réunis — BelAQI ≤ 3, PM2.5 ≤ 10, PM10 ≤ 20, NO2 ≤ 20, O3 ≤ 80 µg/m³ (nettement sous l'OMS 2021),
  pas de pluie (< 20 %), vent ≤ 30 km/h, humidité après aération 30–60 %, pas plus chaud dehors que dedans, pollen nul (si allergie).
- **Jaune – acceptable** : jusqu'à ~les seuils OMS (PM2.5 20, PM10 40, NO2 40, O3 120), BelAQI ≤ 5, pluie < 50 %, vent ≤ 50 km/h.
- **Rouge – à éviter** : au-delà.

Planificateur (`logic/Planner.kt`) : 2 aérations/jour à ~12 h d'intervalle (Bruxelles Environnement), placées aux meilleures heures
(entre 7 h et 22 h, réglable). Si la 2e tomberait en rouge → une seule aération, fenêtres fermées jusqu'au lendemain.
Plancher : au moins une aération par 24 h, même en rouge (5 min au moment le moins pollué). Une pénalité d'attente évite de
repousser l'aération pour un gain minime. Durée : 15 min (doux), 8–10 min (froid), raccourcie en jaune, 5 min en rouge.

## Lancer
- **Web (dev)** : `./gradlew :shared:wasmJsBrowserDevelopmentRun` puis http://localhost:8080
- **Web (prod)** : `./gradlew :shared:wasmJsBrowserDistribution` → `shared/build/dist/wasmJs/productionExecutable/` (fichiers statiques à servir en HTTP)
- **Android** : `./gradlew :androidApp:installDebug` (téléphone branché, débogage USB activé), ou installer `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- **Tests** : `./gradlew :shared:testAndroidHostTest`

## Alertes
- Android : vérification en arrière-plan toutes les ~15 min (WorkManager) + rappel de fermeture après la durée conseillée.
- Web : notifications du navigateur tant que l'onglet est ouvert (pas de push serveur).
