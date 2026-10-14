# Lire le code d'AirBXL

Ce guide raconte l'appli comme une histoire, de la donnée brute à la notification, et dit **dans quel ordre lire
les fichiers**. Chaque fichier commence par un en-tête qui explique son rôle ; chaque fonction qui porte une règle
explique la règle (métier) et le choix d'implémentation (technique). Ce guide relie le tout.

---

## 1. La question à laquelle l'appli répond

« **Puis-je ouvrir mes fenêtres maintenant, et sinon quand ?** », pour un logement à Anderlecht.

Aérer renouvelle l'air intérieur (CO2, humidité, polluants intérieurs), mais fait entrer l'air extérieur. L'appli
compare donc, heure par heure, ce qu'on gagne et ce qu'on fait entrer :

- la **pollution** dehors (particules fines PM2.5 et PM10, dioxyde d'azote NO2, ozone O3, indice belge BelAQI) ;
- la **météo** (pluie, vent, température) ;
- l'**humidité** que l'air entrant donnera une fois réchauffé, modulée par le profil (gêne, possibilité de la faire redescendre, acariens) ;
- le **pollen** CAMS, seulement pour les taxons cochés (bouleau, aulne, graminées, armoise, ambroisie).

Elle en tire, pour chaque heure, une **zone** : **bleu** (idéal), **jaune** (acceptable), **rouge** (à éviter), puis un
**plan** (2 aérations par jour, recommandation de Bruxelles Environnement) et des **alertes**.

---

## 2. Vue d'ensemble

```
                 IRCELINE (qualité de l'air)        Open-Meteo (météo, pollen, prévision CAMS)
                              \                        /
                               v                      v
  core/data/Api.kt  ──  AirRepository.load()  →  Snapshot  (toutes les données d'un instant)
                                                     ↑ + comptages de pollens Sciensano (GET /pollen de notre API,
                                                       récoltés par server/PollenService sur airallergy.sciensano.be)
                                                     │
  core/logic/        Advisor   → Advice par heure (zone, score, raisons)
                     Planner   → Plan (quand aérer, combien de temps)
                     AlertEngine → AlertMessage (« Aérez maintenant », « Fermez »)
                                                     │
            ┌────────────────────────────────────────┴───────────────────────────────┐
            v                                                                        v
  shared/  AppController (appli Android + site web)                 server/  TickService (API Spring Boot)
           └ ui/ : écrans Compose                                            └ alertes calculées pour les comptes
           └ alertes locales (WorkManager / onglet ouvert)                     (envoi : pas encore, journalisées)
                                                                             ← déclenché par cron/worker.js
```

**Idée maîtresse : une règle métier n'existe qu'à un endroit, `core/`.** L'appli Android, le site web et le serveur
appellent exactement le même code Kotlin. C'est pour cela que `core` est compilé pour trois cibles (JVM, Android,
navigateur Wasm).

---

## 3. Parcours de lecture

Lire dans cet ordre. Entre parenthèses : ce qu'on y apprend.

### Étape 1 — Les règles métier (`core/src/commonMain/kotlin/com/dan/airbxl/logic/`)
1. `Settings.kt` — les réglages de l'utilisateur et l'état des alertes (ce que l'appli retient).
2. `Advisor.kt` — **le cœur** : comment une heure devient bleue, jaune ou rouge, et pourquoi ces seuils (UE, OMS 2021,
   BelAQI, humidité 40–60 %). Lire `evaluate()` de haut en bas : chaque bloc numéroté est un critère.
3. `Planner.kt` — comment on choisit 1 ou 2 aérations dans les 24 h (coût d'un créneau, pénalité d'attente).
4. `AlertEngine.kt` — quand envoyer « aérez maintenant » ou « fermez ».
4 bis. `PollenWashout.kt` — le lessivage du pollen par la pluie : modèle physique (captage par les gouttes, renouvellement
   par le vent, séchage), comparé aux études publiées, et l'exception de l'orage (asthme d'orage).
4 ter. `Moulds.kt` — les moisissures (Alternaria, Cladosporium) : seuils (dont ceux de Sciensano), comptages récents,
   lessivage selon la taille des spores.

### Étape 2 — D'où viennent les données (`core/.../data/Api.kt`)
5. `AirRepository.load()` — les 4 sources interrogées en parallèle, le filtrage des stations (< 8 km, mesure < 3 h),
   la moyenne pondérée par la distance, et le **recalage** de la prévision CAMS sur la mesure réelle.
6. `Snapshot` — l'instantané qui sert à tout le reste (avec les 6 heures écoulées, pour la pluie récente).
6 bis. `Sciensano.kt` — les comptages quotidiens de pollens et de moisissures de Sciensano (station de Bruxelles) :
   ce qu'ils mesurent, leurs limites (une moyenne d'hier, publiée seulement en saison), et le client de `GET /pollen`.

### Étape 3 — Temps, langues, nombres (`core/.../Time.kt`, `core/.../i18n/`)
7. `Time.kt` — l'heure de Bruxelles et le changement d'heure.
8. `i18n/Lang.kt` et `i18n/Formats.kt` — 3 langues ; textes dans `i18n/messages_*.properties` ; nombres et heures
   mis en forme par l'API de la plateforme (Java ou navigateur).

### Étape 4 — L'appli (`shared/`, `androidApp/`)
9. `shared/.../Platform.kt` — ce que chaque plateforme doit fournir (stockage, capteurs, notifications).
10. `shared/.../AppController.kt` — **le chef d'orchestre** : charge les données, calcule le conseil, déclenche les
    alertes, gère le compte. Les écrans ne font qu'afficher son état.
11. `shared/.../ui/App.kt` puis les écrans `NowScreen.kt`, `PollenCard.kt` (comptages Sciensano), `ForecastScreen.kt`, `SettingsScreen.kt`, `HealthProfile.kt` (introduction et rubrique Santé), `AccountSection.kt`.
12. `shared/src/wasmJsMain/.../main.kt` (site web) et `androidApp/.../AndroidPlatform.kt`, `Workers.kt` (Android).

### Étape 5 — Le compte et la synchronisation
13. `core/.../data/AccountApi.kt` — connexion à notre serveur, jetons, rafraîchissement, synchro des réglages.

### Étape 6 — Le serveur (`server/src/main/kotlin/com/dan/airbxl/server/`)
14. `AirbxlServerApplication.kt` — démarrage, configuration, choix des implémentations.
15. `SecurityConfig.kt`, `TokenService.kt`, `AuthService.kt`, `AuthController.kt`, `RateLimiter.kt` — les comptes et leur
    protection (chaque mesure dit quelle attaque elle empêche).
16. `MeController.kt`, `UserStore.kt`, `AccountStore.kt` — les données d'un utilisateur et la base Postgres
    (schéma : `src/main/resources/db/migration/`).
17. `TickService.kt`, `JobsController.kt`, `CronWaker.kt`, `Notifier.kt` — les alertes calculées par le serveur
    (leur envoi en Web Push n'existe pas encore : `LoggingNotifier` les journalise) et le réveil à la demande ; `cron/worker.js` est le déclencheur côté Cloudflare.
18. `ApiErrors.kt`, `Mailer.kt`, `JsonConfig.kt` — erreurs traduites, e-mails, format JSON.
19. `SciensanoParser.kt`, `PollenService.kt`, `PollenController.kt` — la récolte des comptages de Sciensano : lecture des
    graphiques de leur page publique (pas d'API chez eux), récolte au plus toutes les 6 h, gardée en base, servie sur
    `GET /pollen` (public).

### Étape 7 — Comment on vérifie et on livre
19. Les tests sont rangés par niveau (voir `CLAUDE.md`, « Tests — pyramide ») : ils se lisent comme la liste des
    règles, leurs noms sont des phrases.
20. `.github/workflows/ci.yml` (tests, puis déploiement), `backup.yml` (sauvegarde vérifiée), `render.yaml` (API).

---

## 4. Un exemple suivi de bout en bout

> Mardi, 16 h, l'air est propre, il fait 14 °C dehors et 21 °C dedans.

1. **Données** — `AirRepository.load()` lit la carte IRCELINE à la position (BelAQI 3), la météo (14 °C, 60 %) et la
   prévision CAMS des 48 h suivantes, recalée sur la mesure.
2. **Conseil** — `Advisor.evaluate()` : BelAQI 3 ≤ 3 ✓ ; polluants sous les seuils « idéal » ✓ ; l'air à 14 °C / 60 %,
   réchauffé à 21 °C, donnera ~39 % d'humidité (≥ 30 %, donc pas « trop sec ») ✓ ; pas plus chaud dehors ✓ ;
   pas de pluie ✓. Tous les critères sont réunis : zone **bleue**, et la liste des points positifs est affichée.
3. **Plan** — `Planner.plan()` cherche la meilleure paire de créneaux espacés de ~12 h dans la plage 7 h–22 h ;
   l'heure en cours compte aussi : ici, probablement tout de suite (16 h, bleu) et le lendemain vers 7 h.
   (Un créneau plus tard n'est choisi que s'il est nettement meilleur : chaque heure d'attente coûte.)
4. **Alerte** — dans l'heure qui suit le début de l'aération planifiée, `AlertEngine.evaluate()` le voit : « Aérez
   maintenant (idéal), ouvrez grand ~15 min ». Sur Android, c'est `Workers.kt` qui fait ce calcul toutes les ~15 min
   (WorkManager peut retarder) ; sur le serveur, `TickService`, lancé par `cron/worker.js` au premier déclenchement
   (toutes les 10 min) après l'heure demandée, plus le temps de réveil de l'API (~1 min). L'alerte du serveur est
   aujourd'hui seulement journalisée (Web Push à venir).
5. **Affichage** — `NowScreen` montre la zone, ses raisons, le plan ; tous les textes viennent de
   `i18n/messages_<langue>.properties`, les nombres sont mis en forme selon la langue (« 14,0° » / « 14.0° »).

---

## 5. Où chercher quoi

| Je veux… | Fichier |
|---|---|
| changer un seuil de pollution | `core/.../logic/Advisor.kt` (`limits`) + test dans `AdvisorTest` |
| changer un texte ou une traduction | `i18n/messages_fr.properties` (+ nl, en) |
| comprendre pourquoi une heure est rouge | `Advisor.evaluate()`, raisons dans `Advice.issues` |
| ajouter un réglage | `Settings.kt` + `SettingsScreen.kt` + textes i18n |
| changer le profil d'aération (allergies, humidité) | `Settings.kt` (réponses) + `Advisor.kt` (`humidityEffect`, pollen) + `ui/HealthProfile.kt` |
| changer l'effet de la pluie sur le pollen | `core/.../logic/PollenWashout.kt` (constantes justifiées) + `PollenMeasuredTest` |
| changer un seuil de moisissures | `core/.../logic/Moulds.kt` + `MouldsTest` |
| comprendre d'où vient un comptage de pollen | `server/.../SciensanoParser.kt` (+ `SciensanoParserTest`, vérifié contre la newsletter) |
| Sciensano a changé sa page | `SciensanoParser.kt` ; ré-enregistrer `testdata/api/sciensano_station_bruxelles.html` |
| ajouter un endpoint | `server/.../MeController.kt` (+ test MockMvc) |
| changer le schéma de la base | nouvelle migration `server/src/main/resources/db/migration/V<n>__*.sql` |
| voir comment c'est déployé | `CLAUDE.md`, section « Déploiement » |
