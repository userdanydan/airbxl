# Sécurité – AirBXL
Dernière vérification : 2026-10-13 · Référentiel : OWASP Top 10 2021, ASVS niveau 2 · Périmètre de ce tour : profil d'aération, pas un audit complet

## Surface d'attaque
| Entrée | Qui peut l'atteindre | Contrôles |
|---|---|---|
| `PUT /api/me/settings` (JSON `Settings`, désormais avec le profil) | Titulaire du compte (JWT) | Même endpoint qu'avant ; champs bornés (énumérations, booléens) ; `ignoreUnknownKeys` |
| Introduction et Réglages, sur l'appareil | La personne devant l'écran | Pas de champ libre pour l'allergie |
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
| — | Aucun constat nouveau sur ce changement | `Notifier.kt` journalise `message.title` seulement | — | — |

## Décisions
- 2026-10-13 : réveil du cron solidifié : réveil dans une clé KV à part, nouvel essai 20 min après un échec (pas de boucle qui garde l'API éveillée), fenêtres oubliées refermées après 3 h. `/wake` reste sans limite de débit propre (constat P2 de la revue du 2026-10-06, toujours ouvert).
- 2026-10-13 : pas de nouvel endpoint ni de nouvelle dépendance pour le profil. Les valeurs hors énumération sont rejetées par la désérialisation.
