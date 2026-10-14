# Air Bruxelles · Brusselse Lucht · Brussels Air

Appli qui indique **quand ouvrir et quand fermer les fenêtres** à Bruxelles (position fixe à Anderlecht pour l'instant :
constantes `LOCATION_*` dans `core/src/commonMain/kotlin/com/dan/airbxl/data/Api.kt`).
Android + site web (Compose Multiplatform), API Spring Boot, en français, néerlandais et anglais.

- Site : https://airbxl.pages.dev
- API : https://airbxl-api.onrender.com (`/actuator/health`)

## Documentation
Toute la documentation est dans le dossier [`docs/`](docs/) :
- 📖 **[Lire le code](docs/LIRE-LE-CODE.md)** — point d'entrée : l'appli racontée de la donnée à la notification,
  et l'ordre de lecture des fichiers.
- 🔍 [Revues critiques](docs/revues/) — une par cycle de mise en production.
- 🛠️ [CLAUDE.md](CLAUDE.md) — conventions, tests, CI, déploiement et secrets.

## Sources (gratuites, sans clé)
- **IRCELINE** : carte RIO-IFDM interpolée à la position (BelAQI officiel, comme BelAir) et mesures horaires des stations
  à moins de 8 km (PM2.5, PM10, NO2, O3), pondérées par la distance.
- **Open-Meteo** : température, humidité, point de rosée, vent, pluie, et prévisions horaires.
- **Open-Meteo Air Quality (CAMS/Copernicus)** : prévision de pollution et de pollen, recalée sur la mesure IRCELINE.
- **Sciensano (réseau AirAllergy)** : comptages quotidiens de pollens et de spores de moisissures à la station de Bruxelles
  (10 espèces, en saison). Pas d'API chez Sciensano : notre serveur lit les graphiques de la page publique
  [airallergy.sciensano.be/fr/station/bruxelles](https://airallergy.sciensano.be/fr/station/bruxelles) au plus toutes les 6 h
  et les sert sur `GET /pollen`. Source citée dans l'appli, avec un lien.
- **Capteurs du téléphone** (si présents) : température et humidité intérieures, baromètre.

## Algorithme (`core/.../logic/`)
Chaque heure est classée en 3 zones (`Advisor.kt`) :
- **Bleu – idéal** : *tous* les critères réunis — BelAQI ≤ 3, PM2.5 ≤ 10, PM10 ≤ 20, NO2 ≤ 20, O3 ≤ 80 µg/m³ (valeurs
  limites annuelles UE 2030, BelAQI « bon » ; justification seuil par seuil dans `Advisor.kt`), pluie < 20 %, vent ≤ 30 km/h, humidité après aération 30–60 %, pas plus chaud dehors que dedans, pollen nul
  (si allergie).
- **Jaune – acceptable** : jusqu'aux bornes BelAQI 4–5 (PM2.5 20, PM10 40, NO2 40, O3 120 ; au-dessus de l'OMS 24 h pour PM2.5 et NO2), BelAQI ≤ 5, pluie < 50 %, vent ≤ 50 km/h.
- **Rouge – à éviter** : au-delà.

Pollen (allergiques) : pour chaque espèce cochée, le plus fort entre la prévision Copernicus et le comptage Sciensano
récent (≤ 4 jours). La pluie rabat le pollen mesuré selon un modèle physique (`PollenWashout.kt` : captage par les gouttes,
renouvellement par le vent, séchage ; ~20 % restant sous 5 mm/h, retour en quelques heures). Orage : aucune réduction et
alerte « asthme d'orage ».
Moisissures (allergie cochée) : Alternaria et Cladosporium comptés par Sciensano, « élevé » au seuil critique de Sciensano
(500 et 3 000 spores/m³), même lessivage (moins efficace pour les petites spores de Cladosporium, `Moulds.kt`).
L'appli affiche dans chaque conseil une ligne « Pollen » et « Moisissures » (niveau, source, effet de la pluie) et
explique le modèle dans Réglages.

Planificateur (`Planner.kt`) : 2 aérations par jour à ~12 h d'intervalle (Bruxelles Environnement), aux meilleures heures
(plage réglable). Si la 2e tomberait en rouge → une seule aération. Plancher : au moins une par 24 h, même en rouge (5 min au
moment le moins pollué). Durée : 15 min (doux), 8–10 min (froid), raccourcie en jaune, 5 min en rouge.

## Architecture
| Module | Rôle |
|---|---|
| `core/` | Règles métier, accès aux API, client de notre API, traductions et formats (Android, web, serveur) |
| `shared/` | Appli Compose : écrans, contrôleur, plateforme web |
| `androidApp/` | Plateforme Android (capteurs, WorkManager, notifications) |
| `server/` | API Spring Boot + Postgres (comptes, réglages synchronisés, cron des alertes) |
| `cron/` | Worker Cloudflare qui déclenche les alertes, seulement quand c'est utile |
| `e2e/` | Tests Playwright sur le site |
| `i18n/` | Textes de l'appli : `messages_fr/nl/en.properties` |

**Pour comprendre le code : [`docs/LIRE-LE-CODE.md`](docs/LIRE-LE-CODE.md)** (voir aussi [Documentation](#documentation)).

## Lancer
- **Web (dev)** : `./gradlew :shared:wasmJsBrowserDevelopmentRun` puis http://localhost:8080
- **Android** : `./gradlew :androidApp:installDebug` (téléphone branché, débogage USB activé)
- **Serveur** : voir `CLAUDE.md`, section « Lancer » (Postgres local + variables d'environnement)
- **Tests** : `./gradlew :core:jvmTest :shared:testAndroidHostTest :server:test` (le serveur demande Docker) ; e2e : voir `CLAUDE.md`

## Alertes
- Android : vérification sur le téléphone toutes les ~15 min (WorkManager) + rappel de fermeture.
- Web : notifications du navigateur tant que l'onglet est ouvert. Les notifications envoyées par le serveur (onglet fermé)
  ne sont pas encore en place.

## Contrôle de conformité
La conformité RGPD et la sécurité (OWASP) de ce projet sont contrôlées par des agents d'IA indépendants (sous-agents
`rgpd` et `securite`), pas par un juriste ni un auditeur humain : c'est une analyse technique, pas une garantie.
- Dernier contrôle réel : **14 octobre 2026**, modèle **Claude Sonnet 5.5** (`claude-sonnet-5-5`), périmètre : comptages
  Sciensano (`GET /pollen`) et profil d'aération, pas un audit complet.
- Constats ouverts : RGPD — 1 moyen (pas encore de notice de confidentialité dans l'appli), 2 mineurs ;
  sécurité — 0 critique, 0 élevé, 0 moyen, 1 mineur accepté.
- Détail : [docs/rgpd.md](docs/rgpd.md) · [docs/securite.md](docs/securite.md).

## Hébergement (gratuit)
Cloudflare Pages (site), Render (API), Neon (base Postgres, sauvegarde quotidienne chiffrée et vérifiée par GitHub Actions),
Cloudflare Workers (cron). Déploiement automatique quand la CI est verte.
