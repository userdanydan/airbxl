# AirBXL — Compose Multiplatform (Android + Web/Wasm) + API Spring Boot

Conseille quand ouvrir/fermer les fenêtres à Anderlecht. Fonctionnement et algorithme : voir `README.md`.
**Pour comprendre le code : `docs/LIRE-LE-CODE.md`** (parcours de lecture). Tout nouveau fichier ou fonction suit le literate programming (skill `literate-programming`) ; ajouter un fichier important ⇒ le placer dans ce parcours.

## Carte du code
| Module | Rôle | Cibles |
|---|---|---|
| `core/` | **Règles métier** (`logic/` : Advisor, Planner, AlertEngine, Settings, PollenWashout) + accès API (`data/Api.kt` : IRCELINE, Open-Meteo → `Snapshot` ; `data/Sciensano.kt` : comptages de pollens et client de `GET /pollen` ; `data/AccountApi.kt` : client de NOTRE API, session et synchro des réglages) + `Time.kt`. Aucune UI. | JVM, Android, Wasm |
| `shared/` | Appli Compose : `AppController.kt` (orchestration, alertes, persistance locale), `ui/` (écrans, pas de logique métier), `wasmJsMain/` (plateforme web) | Android, Wasm |
| `androidApp/` | Plateforme Android (capteurs, WorkManager, notifications) | Android |
| `server/` | API Spring Boot 4 (Kotlin) : `/auth/*` (comptes maison : inscription, connexion, refresh, mot de passe oublié), `/api/me/*` (réglages, abonnements push, fenêtres, suppression de compte), `/jobs/tick` (cron, en-tête `X-Cron-Secret`), `/pollen` (public : comptages Sciensano récoltés par `PollenService`/`SciensanoParser`), Postgres + Flyway (`src/main/resources/db/migration`) | JVM 21 |

- Une règle métier se code **une seule fois dans `core/`** : l'appli et le serveur (`TickService`) l'appellent. Ne jamais la dupliquer côté serveur.
- Le serveur stocke `Settings`/`AlertState` en JSON (kotlinx, mêmes types que l'appli). Changement de schéma → nouvelle migration `V<n>__*.sql`, jamais modifier une migration existante.
- Comptes : **pas de Firebase ni de fournisseur d'identité externe**. Mots de passe BCrypt (`PasswordEncoder` délégant), jetons d'accès JWT HS256 émis par `TokenService` (15 min), refresh opaques stockés hashés (30 j, rotation + révocation de famille), lien de réinitialisation à usage unique (1 h). Ne jamais révéler si un e-mail a un compte. E-mails via `Mailer` (SMTP si `spring.mail.host`, sinon journalisés).
- Compte côté appli (facultatif) : `AccountApi` (refresh token stocké, jeton d'accès en mémoire, 1 rafraîchissement sur 401 puis déconnexion) ; `AppController` : création de compte = réglages de l'appareil envoyés, connexion = réglages du compte appliqués, chaque changement envoyé 1 s après le dernier. Erreurs serveur au format Problem Details (`detail` affiché tel quel). Carte « Compte » : `ui/AccountSection.kt`.
- Notifications : interface `Notifier` (pour l'instant `LoggingNotifier` ; Web Push à venir). Android : alertes locales WorkManager, pas de FCM.
- Code et commentaires en français.

## Langues de l'appli (FR / NL / EN)
- **Tous les textes visibles** (écrans, raisons des conseils, plan, notifications, erreurs et e-mails du serveur) sont dans `i18n/messages_{fr,nl,en}.properties` (UTF-8, `{0}` = valeur insérée). Le code n'en contient aucun.
- `:core:generateMessages` les compile en Kotlin (`K.*` = constantes des clés, `Tr` = traducteur). Le build **échoue** si une clé manque dans une langue ou si les `{n}` diffèrent du français. Ajouter un texte = ajouter la clé dans les 3 fichiers.
- Usage : UI `val t = LocalTr.current; t(K.TAB_NOW)` ; logique `settings.tr` ; serveur `ApiError(status, K.SERVER_…)` traduit selon `Accept-Language`, notifications du cron dans `settings.language` de chaque utilisateur.
- **Nombres, pourcentages, heures : jamais formatés à la main** (pas de `toString()`, `"$x %"`, `"${h}h"`). Toujours `t.num(x)`, `t.int(n)`, `t.percent(p)`, `t.clock(h, m)`, `t.hour(h)` : API Java (`java.text`/`java.time`) sur Android et serveur, `Intl` dans le navigateur, mêmes conventions CLDR (fr-BE « 21,5 » « 55 % » ; nl-BE « 21,5 » « 55% » ; en-GB « 21.5 » « 55% » ; « 07:05 » partout). Implémentations : `core/src/*/i18n/Formats.*.kt`.
- Langue : `Settings.language` (« fr »/« nl »/« en »), initialisée à la langue du téléphone/navigateur (fr-* → fr, nl-* → nl, sinon en), changeable dans Réglages, synchronisée avec le compte.
- Exceptions : nom de l'appli et canal de notification Android (`androidApp/src/main/res/values*/strings.xml`), titre de chargement web (`index.html`).
- Néerlandais de Belgique (Leefmilieu Brussel : « verluchten ») ; `TranslationsTest` signale tout texte resté identique au français.

## Tests — pyramide
| Niveau | Où | Outil | Commande |
|---|---|---|---|
| Unitaires (la majorité) | `core/src/commonTest`, `shared/src/commonTest` | kotlin.test | `./gradlew :core:jvmTest` |
| Intégration appli | `core/src/jvmTest`, `shared/src/androidHostTest/.../integration` | Ktor `MockEngine` + réponses réelles enregistrées | `./gradlew :shared:testAndroidHostTest` |
| Intégration serveur | `server/src/test` | `@SpringBootTest` + MockMvc + **Postgres 17 Testcontainers** (Docker requis) | `./gradlew :server:test` |
| E2E (quelques parcours) | `e2e/tests` | Playwright sur le bundle Wasm de prod | voir ci-dessous |

- Itérer vite : `./gradlew :core:jvmTest --tests '*AdvisorTest*'` (< 10 s) ; serveur : `./gradlew :server:test --tests '*TickTest*'` (~40 s, un seul conteneur Postgres partagé). Suite complète avant de rendre la main.
- Docker arrêté (`Cannot connect to the Docker daemon`) → `open -a Docker`, puis relancer.
- Couverture : `./gradlew :core:koverVerify :shared:koverVerify :server:koverVerify` (seuil 80 % lignes par module ; UI Compose exclue). Ne jamais baisser un seuil ni ajouter d'exclusion pour faire passer un build.
- Toute règle métier modifiée/ajoutée dans `core/logic/` → test unitaire qui la décrit (nom = la règle, en français).
- Bug corrigé → test de non-régression au niveau le plus bas qui le reproduit.
- Intégration : seulement pour un nouvel appel réseau, un nouvel endpoint, une nouvelle requête SQL ou un nouveau chemin dans `AppController`/`TickService`. Pas de vrai réseau dans les tests.
- Serveur : temps contrôlé par `MutableClock` (avancer l'horloge, jamais attendre) ; notifications/e-mails vérifiés via `RecordingNotifier`/`RecordingMailer`. Tests d'auth (`AuthApiTest`) : vrais jetons et vrai vérificateur. Autres tests : compte créé par `jdbc.createUser(uid)` et auth simulée avec `jwt().jwt { it.subject(uid) }`.
- E2E : navigateur en `fr-BE` par défaut (`playwright.config.ts`) ; le test « langues » change la locale.
- E2E formulaires Compose Web : champs = `getByRole('textbox').nth(i)` (sans nom), saisie `page.keyboard.type` ; la touche Entrée ne valide pas ; cliquer d'abord à côté puis sur le bouton (`submitLogin`). API simulée : répondre aussi au préflight CORS `OPTIONS`. `openApp` simule `GET /pollen` (503) : un test ne doit jamais appeler la vraie API.
- E2E : seulement pour un nouveau parcours utilisateur majeur. L'UI est un `<canvas>` mais Compose expose un arbre d'accessibilité : asserter avec `getByText`/`getByRole`, cliquer avec le helper `tap()` (le canvas intercepte les clics DOM). Pas de coordonnées en dur, pas de `waitForTimeout`. Signal « données chargées » : `localStorage` `airbxl.alert_state` (écrit avant l'affichage — ne suffit pas à garantir que l'UI est prête).
- Ne pas tester : getters/data classes triviales, Composables purement visuels, code plateforme (`WebPlatform`, `Workers.kt`).

### Fixtures
`testdata/api/` = vraies réponses API enregistrées le 2026-10-05 (`FIXTURE_NOW_MS`) ; `sciensano_station_bruxelles.html` = page Sciensano enregistrée le 2026-10-14 (vérifiée contre la newsletter n° 25), partagées par **toutes** les intégrations (core, shared, server) et l'e2e. Pour les rafraîchir (changement d'API) : ré-enregistrer avec `curl` les URL de `core/.../data/Api.kt`, garder les stations < 8 km + 2 lointaines, puis mettre à jour `FIXTURE_NOW_MS` (`current.time` × 1000) dans chaque `Fixtures.kt`/`TestSupport.kt` et les attentes des tests.

### E2E en local
```bash
./gradlew :shared:wasmJsBrowserDistribution
cd e2e && npm ci && npx playwright install chromium && npx playwright test
```

## CI
`.github/workflows/ci.yml` (GitHub Actions) : 3 jobs en parallèle sur push `main` et PR — `check` (core + shared + `assembleDebug`), `server` (tests Testcontainers + couverture + `bootJar`), `e2e` — puis `deploy` (sur `main` uniquement, si `DEPLOY_ENABLED`). Après chaque mise en production : revue critique (skill `revue-post-deploiement`, archives dans `docs/revues/`). Si la CI échoue, reproduire avec la même commande en local avant de corriger.

## Déploiement (0 €, sans carte)
| Brique | Où | Comment |
|---|---|---|
| Front Wasm | Cloudflare Pages (`airbxl`) | job `deploy` de la CI (après check + server + e2e, sur `main`) |
| Cron **à la demande** → `/jobs/tick` | Cloudflare Worker `cron/` (déclencheur */10, KV `STATE`) | job `deploy` (secrets `API_URL`, `CRON_SECRET` ; KV créé par `cron/ensure-kv.sh`) |
| API | Render Free (`render.yaml`, Francfort) | Render construit `server/Dockerfile` lui-même quand la CI est verte (`checksPass`) |
| Base | Neon Postgres (Francfort) | URL dans les variables Render ; migrations Flyway au démarrage |

Réveil à la demande (quota Render de 750 h partagé entre les services du compte) : `/jobs/tick` renvoie `nextTickAt` (prochaine aération planifiée, rappel de fermeture, fenêtres ouvertes → +15 min, au plus tard +2 h s'il y a des abonnés car la prévision change ; sans abonné +6 h et aucune source interrogée). Fenêtres déclarées ouvertes depuis 3 h = considérées refermées (`AlertEngine.WINDOWS_FORGOTTEN_MS`). Le Worker ne réveille l'API qu'à cette heure ; échec → nouvel essai dans 20 min. L'API demande un passage anticipé (`CronWaker` → `POST /wake` du Worker, variable `AIRBXL_CRON_WAKE_URL`) quand un utilisateur ouvre ses fenêtres, s'abonne ou change ses réglages ; le Worker le garde dans une clé KV à part (`wakeRequestedAt`) pour qu'un passage en cours ne l'écrase pas. Sonde facultative : secret GitHub `HEALTHCHECK_URL` (healthchecks.io, période 10 min) pingué à chaque déclenchement, `/fail` si l'API échoue. Tests du Worker : `cd cron && node --test`.

Sauvegarde : `.github/workflows/backup.yml` (chaque jour 03:17 UTC + à la demande) : `pg_dump` sans rôles Neon, **restauré dans une base jetable pour vérification**, chiffré GPG et relu, gardé 30 jours en artefact ; restauration décrite en tête du fichier. Mises à jour de dépendances : Dependabot (hebdo).

Sécurité de l'API : limites par IP et blocage par couple (IP, adresse) en mémoire (`RateLimiter`, IP réelle = `CF-Connecting-IP`) ; un seul e-mail de réinitialisation / adresse / 5 min ; tolérance de 30 s à la réutilisation d'un refresh token (requêtes simultanées) ; jamais de contenu d'e-mail dans les logs.

Secrets : **source unique = Infisical** (https://eu.infisical.com, projet `airbxl`, environnement `prod`), jamais dans le code ni dans le chat.
- Dossier `/render` ⇄ service Render `airbxl-api` (sync `render-airbxl-api`, redéploie le service) : base, `AIRBXL_JWT_SECRET`, `AIRBXL_CRON_SECRET`, `AIRBXL_CRON_WAKE_URL`, `ALLOWED_ORIGINS`, `AIRBXL_WEB_BASE_URL`.
- Dossier `/github` → secrets du dépôt (sync `github-airbxl`, sans suppression) : `CRON_SECRET` et `NEON_DATABASE_URL` par **référence** à `/render`, `BACKUP_PASSPHRASE`, `HEALTHCHECK_URL` (facultatif). `CLOUDFLARE_API_TOKEN` / `CLOUDFLARE_ACCOUNT_ID` restent gérés à la main dans GitHub.
- Modifier un secret = le modifier dans Infisical ; les syncs propagent. Vérifier par les **noms** (`infisical export --format=json … | keys`), jamais `infisical secrets` (affiche les valeurs).
- Variables GitHub (non secrètes) : `API_URL`, `DEPLOY_ENABLED`, `BACKUP_ENABLED`.

## Lancer
- Web : `./gradlew :shared:wasmJsBrowserDevelopmentRun` → http://localhost:8080
- Android : `./gradlew :androidApp:installDebug`
- Serveur : Postgres local puis `SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/airbxl SPRING_DATASOURCE_USERNAME=… SPRING_DATASOURCE_PASSWORD=… AIRBXL_JWT_SECRET=<32+ caractères> AIRBXL_CRON_SECRET=… ./gradlew :server:bootRun`. Variables de prod : voir `server/src/main/resources/application.yaml`. Image : `./gradlew :server:bootJar && docker build -f server/Dockerfile .`
