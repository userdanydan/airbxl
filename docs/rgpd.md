# RGPD – AirBXL
Dernière vérification : 2026-10-14 (agent `rgpd`, Sonnet 5.5, claude-sonnet-5-5 ; jalon avant mise en production des comptages Sciensano) · Champ : public en ligne (site et API) · Analyse technique, pas un avis juridique

## Inventaire des données personnelles
| Donnée | Finalité | Base légale | Où | Durée | Effacement |
|---|---|---|---|---|---|
| Adresse e-mail, hash du mot de passe | Compte facultatif | Contrat (création du compte) | Postgres `users` (Neon, Francfort) | Vie du compte | `DELETE /api/me` (cascade) |
| Jeton de rafraîchissement (hash seulement) | Session | Contrat | `refresh_tokens` | 30 jours, rotation | Révocation, suppression de compte |
| Lien de réinitialisation (hash) | Mot de passe oublié | Contrat | `password_reset_tokens` | 1 heure, usage unique | Consommation ou suppression de compte |
| Réglages dont le profil d'aération : taxons de pollen, allergie aux moisissures, gêne, acariens, attitude face à l'humidité | Adapter le conseil et les alertes du cron | Consentement (art. 9 : donnée de santé). Passer l'introduction n'enregistre aucune allergie | JSON `Settings` : localStorage / préférences Android, et `user_settings.data` si un compte existe | Vie du compte, ou jusqu'au changement dans Réglages | Modification dans Réglages, suppression de compte, effacement local |
| État des alertes (fenêtres ouvertes, zones) | Ne pas renvoyer la même alerte | Contrat si compte ; intérêt légitime de l'appareil sinon | `alert_states` et stockage local | Vie du compte / de l'installation | Suppression de compte, effacement local |
| Abonnement push (endpoint, clés) | Notification | Consentement (autorisation du navigateur ou d'Android) | `push_subscriptions` | Jusqu'au désabonnement ou à la suppression | Cascade à la suppression de compte |
| Adresse IP | Limitation de débit | Intérêt légitime | Mémoire du processus (`RateLimiter`), pas de journal du profil | Fenêtre courte (minutes à 1 h) | Oubli en mémoire |
| Position fixe Anderlecht | Interroger IRCELINE et Open-Meteo | Pas une position choisie par personne : coordonnées du quartier, identiques pour tous | Requête sortante, pas stockée comme préférence | Le temps de la requête | — |
| Comptages Sciensano (pollens, spores) | Conseil et carte « Pollens » | Sans objet : données publiques, aucune personne | Postgres `pollen_measurements` (1 ligne, écrasée à chaque récolte), copie locale de l'appareil (`pollen_measurements`) | Dernière récolte seulement | Écrasement ; copie locale : effacement local |

Le profil ne part pas vers Sciensano, IRCELINE ni Open-Meteo : ces appels ne contiennent que le lieu commun et les paramètres météo. La personnalisation se fait ensuite dans `Advisor`.

## Flux sortants (réseau, tiers, sous-traitants)
| Destination | Données envoyées | Pourquoi | Région / DPA |
|---|---|---|---|
| IRCELINE, Open-Meteo | Coordonnées d'Anderlecht, pas le profil | Mesures et prévisions | À confirmer dans les conditions de chaque service |
| Neon Postgres, Render (API), Cloudflare (Pages, Worker) | Compte, réglages, état | Hébergement | Francfort pour Neon et Render (décrit dans `CLAUDE.md`) ; DPA à confirmer, pas revu ce tour |
| SMTP éventuel | Adresse e-mail, contenu du message | Mot de passe oublié | Selon `spring.mail.host` |
| Sciensano (airallergy.sciensano.be), appelé par NOTRE serveur | Aucune donnée personnelle : une requête GET de la page publique de la station de Bruxelles, au plus toutes les 6 h, depuis l'IP de Render, User-Agent « AirBXL » | Comptages de pollens et de moisissures | Organisme public belge |
| Notre API `GET /pollen`, appelée par l'appli | Rien d'identifiant (pas de jeton, pas de compte) ; l'IP de l'appareil est vue par Render comme pour toute requête | Afficher les comptages | Render (Francfort) |
| healthchecks.io (facultatif, si le secret `HEALTHCHECK_URL` existe) | Aucune donnée personnelle : un `POST` vide envoyé par le Worker Cloudflare (adresse IP de Cloudflare, pas celle d'un utilisateur) | Être prévenu par e-mail si le cron s'arrête | Service hors appli ; à vérifier au moment d'activer la sonde |

## Constats ouverts
| Gravité | Constat | Proposition | Statut |
|---|---|---|---|
| Moyen | Pas de notice de confidentialité dans l'appli (art. 13), alors que le profil de santé est maintenant demandé à l'ouverture | Page courte : qui, quoi, pourquoi, durée, droits, contact, APD. À valider avant de la rédiger | Ouvert, déjà signalé en revue du 2026-10-06 |
| Mineur | Le `User-Agent` envoyé à Sciensano annonce « lecture 1 fois par jour au plus » (`PollenService.kt:42`) alors que la relecture se fait toutes les 6 h au plus (`REFRESH_MS`, ligne 86) ; idem commentaire `Sciensano.kt:23` | Aligner le texte sur la réalité (honnêteté envers Sciensano) | **Corrigé 2026-10-14** : « lecture toutes les 6 h au plus » |
| Mineur | Réutilisation des données Sciensano : conditions d'utilisation non lues (hors RGPD, relève de la skill licences) | Vérifier la licence/mentions avant publication | À confirmer |
| Mineur | Le corps d'une alerte « fermez » peut citer le pollen (« bouleau »). Le journal du serveur n'écrit que le titre (`Notifier`), pas ce corps | Laisser le texte sur l'appareil ; ne pas ajouter le corps aux journaux | Vérifié dans `Notifier.kt` |

## Décisions
- 2026-10-14 : contrôle jalon des comptages Sciensano, aucun bloquant. Vérifié : `PollenApi.latest()` = GET sans en-tête ni paramètre (`Sciensano.kt:98`) ; `/pollen` public, sans jeton ni lecture du profil (`PollenController.kt`) ; `SciensanoClient` à URL fixe ; logs = comptes d'espèces et messages d'erreur seulement ; source citée dans la carte (`pollen.card.source`, `pollen.card.link`).
- 2026-10-14 : case « Moisissures » ajoutée au profil (même nature de donnée que les pollens cochés : art. 9, case passable, pas de texte libre).
- 2026-10-14 : comptages Sciensano récoltés par le serveur. Le profil d'allergie n'est jamais envoyé à Sciensano ni à `GET /pollen` : la personnalisation reste dans `Advisor`, sur l'appareil (et dans le cron pour les comptes).
- 2026-10-13 : le profil stocke des cases (taxons, gêne, acariens, humidité), pas un texte libre ni un diagnostic. L'introduction est passable. (À cette date, Sciensano n'était pas appelé ; voir la décision du 2026-10-14.)
