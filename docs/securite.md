# Sécurité – AirBXL
Dernière vérification : 2026-10-14 · Référentiel : OWASP Top 10 2021, ASVS niveau 2 · Périmètre de ce tour : profil d'aération et récolte Sciensano (`GET /pollen`), pas un audit complet

## Surface d'attaque
| Entrée | Qui peut l'atteindre | Contrôles |
|---|---|---|
| `PUT /api/me/settings` (JSON `Settings`, désormais avec le profil) | Titulaire du compte (JWT) | Même endpoint qu'avant ; champs bornés (énumérations, booléens) ; `ignoreUnknownKeys` |
| Introduction et Réglages, sur l'appareil | La personne devant l'écran | Pas de champ libre pour l'allergie |
| `GET /pollen` | Tout le monde, sans compte | Lecture seule de données publiques ; servi depuis un cache mémoire/base (pas un appel à Sciensano par requête : au plus une récolte / 6 h et un essai / 30 min après échec) ; `Cache-Control` 30 min ; pas de limite de débit propre (même niveau que le reste de l'API) |
| Page HTML de Sciensano lue par le serveur | Sciensano (ou un intermédiaire) | Adresse fixe dans le code (pas de SSRF) ; HTTPS ; délais 10 s / 30 s ; taille contrôlée APRÈS lecture complète en mémoire (voir constat M1) ; lecture par expressions régulières (une, `yTick`, est quadratique sur entrée hostile, constat M2), sans exécuter de contenu ; graphique illisible = ignoré, jamais deviné ; aucune borne de plausibilité sur les valeurs (constat M3) |
| `POST /wake` du Worker cron | Quiconque connaît l'URL | En-tête `X-Cron-Secret` comparé en temps constant ; ne fait qu'avancer le prochain passage (une écriture KV) |

## Actifs et menaces
| Actif | Menace | Mesure |
|---|---|---|
| Profil de santé dans `user_settings.data` | Lecture par quelqu'un d'autre que le titulaire | L'endpoint reste authentifié ; pas de nouveau chemin public |
| Journaux | L'allergie se retrouve dans un log | `LoggingNotifier` écrit le titre de la notification et l'uid, pas le corps qui cite le pollen |
| Secret `HEALTHCHECK_URL` (sonde du cron) | Quelqu'un qui le connaît envoie de faux « tout va bien » et masque une panne | Gardé en secret (GitHub, Worker), jamais dans le code ni les logs ; la sonde ne fait jamais échouer le cron |

## Constats ouverts
| Gravité | Constat | Preuve | Proposition | Statut |
|---|---|---|---|---|
| MOYEN (M1) | Corps de la page lu entièrement avant le contrôle des 3 Mo ; redirections suivies par défaut (Ktor) | `PollenService.kt:33-35` (`bodyAsText()` puis `check(length)`) ; client sans plafond `AirbxlServerApplication.kt:34-39` | Plafonner en flux (`bodyAsChannel` + `readRemaining(limit)` ou en-tête `Content-Length`) ; `followRedirects = false` | **Corrigé 2026-10-14** : lecture plafonnée en flux (`readRemaining(MAX_PAGE_BYTES + 1)`), redirections désactivées ; tests `PollenApiTest` (réponse énorme, redirection) |
| MINEUR (M2) | Regex `yTick` à quantificateur imbriqué : coût quadratique possible sur entrée hostile (exige Sciensano compromis ou MITM TLS) ; `runBlocking` + regex non interruptible dans un thread virtuel | `SciensanoParser.kt:42` | Borner la taille du bloc par espèce (ex. 500 Ko) avant les regex ; remplacer `(?:<[^t][^>]*>)*` par `[^t]*?` simple | **Corrigé 2026-10-14** (borne) : bloc > 500 000 caractères ignoré avant toute regex (`MAX_CHART_CHARS`, test `SciensanoParserTest`) ; expression inchangée, coût borné par la taille du bloc |
| MINEUR (M3) | Valeurs aberrantes acceptées : `"Infinity"`/`1e308` passent `toDouble()` (Infinity devient ~2,1e8 après `roundToInt`), date de dernière mesure non comparée à l'horloge, réponse non bornée en nombre de séries | `SciensanoParser.kt:76,81,131` | Rejeter une valeur > plafond plausible (ex. 100 000 grains/m³, 1 000 000 spores) ou non finie ; rejeter `lastDay` dans le futur | **Corrigé 2026-10-14** : graduations non finies et valeurs > plafond → espèce ignorée ; `lastDay` > aujourd'hui + 1 → écartée ; nombre de séries borné par l'énumération (10) ; tests `SciensanoParserTest`, `PollenApiTest` |
| MINEUR (M4) | `GET /pollen` sans limite de débit propre : une requête publique réveille l'API Render (quota 750 h) ; la 1re requête après péremption bloque jusqu'à 30 s (`runBlocking`) ; Cloudflare ne met pas le JSON en cache par défaut | `PollenController.kt:21`, `PollenService.kt:119` | Accepté (même niveau que `/actuator/health`) ; règle de cache Cloudflare facultative | Accepté (décision de l'agent principal, même niveau que le reste de l'API) |

## Décisions
- 2026-10-14 : contrôle indépendant (agent `securite`, Sonnet 5.5, claude-sonnet-5-5) de la récolte Sciensano : pas de SSRF (URL constante `Sciensano.kt`), SQL paramétré (`PollenService.kt:58-63`), CORS et `permitAll` limités à `GET /pollen`, aucune nouvelle dépendance ; verdict non bloquant, M1 recommandé avant mise en prod. Essais dynamiques non faits (analyse de code seule).
- 2026-10-14 : récolte des comptages de Sciensano côté serveur (endpoint public `GET /pollen`, migration V4). Pas de nouvelle dépendance (Ktor déjà présent). Si la page de Sciensano était altérée, le pire cas est un chiffre de pollen faux affiché (valeurs bornées ≥ 0, espèces limitées à une liste fixe) ; pas d'exécution ni de stockage de leur HTML.
- 2026-10-13 : réveil du cron solidifié : réveil dans une clé KV à part, nouvel essai 20 min après un échec (pas de boucle qui garde l'API éveillée), fenêtres oubliées refermées après 3 h. `/wake` reste sans limite de débit propre (constat P2 de la revue du 2026-10-06, toujours ouvert).
- 2026-10-13 : pas de nouvel endpoint ni de nouvelle dépendance pour le profil. Les valeurs hors énumération sont rejetées par la désérialisation.
