# AirBXL — Compose Multiplatform (Android + Web/Wasm)

Conseille quand ouvrir/fermer les fenêtres à Anderlecht. Fonctionnement et algorithme : voir `README.md`.

## Carte du code
- `shared/src/commonMain/.../logic/` : logique pure (Advisor, Planner, AlertEngine, Settings). **C'est là que vivent les règles métier.**
- `shared/src/commonMain/.../data/Api.kt` : appels IRCELINE + Open-Meteo (Ktor) → `Snapshot`.
- `shared/src/commonMain/.../AppController.kt` : orchestration (refresh, alertes, persistance).
- `shared/src/commonMain/.../ui/` : écrans Compose (pas de logique métier ici).
- `shared/src/wasmJsMain/` et `androidApp/` : implémentations de `PlatformServices`.
- Code et commentaires en français.

## Tests — pyramide
| Niveau | Où | Outil | Commande |
|---|---|---|---|
| Unitaires (la majorité) | `shared/src/commonTest` | kotlin.test | `./gradlew :shared:testAndroidHostTest` |
| Intégration (chemins critiques) | `shared/src/androidHostTest/.../integration` | Ktor `MockEngine` + fixtures réelles | idem |
| E2E (quelques parcours) | `e2e/tests` | Playwright sur le bundle Wasm de prod | voir ci-dessous |

- Itérer vite : `./gradlew :shared:testAndroidHostTest --tests '*AdvisorTest*'` (< 10 s). Suite complète avant de rendre la main.
- Couverture : `./gradlew :shared:koverVerify` (seuil 80 % lignes sur `logic`, `data`, `AppController` ; l'UI est exclue). Rapport : `:shared:koverHtmlReport`. Ne jamais baisser le seuil ni ajouter d'exclusion pour faire passer un build.
- Toute règle métier modifiée/ajoutée dans `logic/` → un test unitaire qui la décrit (nom de test = la règle, en français).
- Bug corrigé → test de non-régression au niveau le plus bas qui le reproduit.
- Intégration : seulement pour un nouvel appel réseau, un nouveau format de réponse ou un nouveau chemin dans `AppController`. Pas de vrai réseau dans les tests.
- E2E : seulement pour un nouveau parcours utilisateur majeur. L'UI est rendue dans un `<canvas>` : on vérifie via `localStorage` (`airbxl.*`), les requêtes et les erreurs JS, pas le texte.
- Ne pas tester : getters/data classes triviales, Composables purement visuels, code plateforme (`WebPlatform`, `Workers.kt`).

### Fixtures
`shared/src/androidHostTest/resources/fixtures/` = vraies réponses API enregistrées le 2026-10-05 (`FIXTURE_NOW_MS`), partagées par l'intégration **et** l'e2e. Pour les rafraîchir (changement d'API) : ré-enregistrer avec `curl` les URL de `Api.kt`, garder les stations < 8 km + 2 lointaines, puis mettre à jour `FIXTURE_NOW_MS` (`current.time` × 1000) et les attentes des tests.

### E2E en local
```bash
./gradlew :shared:wasmJsBrowserDistribution
cd e2e && npm ci && npx playwright install chromium && npx playwright test
```

## CI
`.github/workflows/ci.yml` (GitHub Actions) : job `check` (tests + `koverVerify` + `assembleDebug`) et job `e2e` en parallèle, sur push `main` et PR. Si la CI échoue, reproduire avec la même commande en local avant de corriger.

## Lancer l'appli
- Web : `./gradlew :shared:wasmJsBrowserDevelopmentRun` → http://localhost:8080
- Android : `./gradlew :androidApp:installDebug`
