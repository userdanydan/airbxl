# RGPD – AirBXL
Dernière vérification : 2026-10-13 · Champ : public en ligne (site et API) · Analyse technique, pas un avis juridique

## Inventaire des données personnelles
| Donnée | Finalité | Base légale | Où | Durée | Effacement |
|---|---|---|---|---|---|
| Adresse e-mail, hash du mot de passe | Compte facultatif | Contrat (création du compte) | Postgres `users` (Neon, Francfort) | Vie du compte | `DELETE /api/me` (cascade) |
| Jeton de rafraîchissement (hash seulement) | Session | Contrat | `refresh_tokens` | 30 jours, rotation | Révocation, suppression de compte |
| Lien de réinitialisation (hash) | Mot de passe oublié | Contrat | `password_reset_tokens` | 1 heure, usage unique | Consommation ou suppression de compte |
| Réglages dont le profil d'aération : taxons de pollen, gêne, acariens, attitude face à l'humidité | Adapter le conseil et les alertes du cron | Consentement (art. 9 : donnée de santé). Passer l'introduction n'enregistre aucune allergie | JSON `Settings` : localStorage / préférences Android, et `user_settings.data` si un compte existe | Vie du compte, ou jusqu'au changement dans Réglages | Modification dans Réglages, suppression de compte, effacement local |
| État des alertes (fenêtres ouvertes, zones) | Ne pas renvoyer la même alerte | Contrat si compte ; intérêt légitime de l'appareil sinon | `alert_states` et stockage local | Vie du compte / de l'installation | Suppression de compte, effacement local |
| Abonnement push (endpoint, clés) | Notification | Consentement (autorisation du navigateur ou d'Android) | `push_subscriptions` | Jusqu'au désabonnement ou à la suppression | Cascade à la suppression de compte |
| Adresse IP | Limitation de débit | Intérêt légitime | Mémoire du processus (`RateLimiter`), pas de journal du profil | Fenêtre courte (minutes à 1 h) | Oubli en mémoire |
| Position fixe Anderlecht | Interroger IRCELINE et Open-Meteo | Pas une position choisie par personne : coordonnées du quartier, identiques pour tous | Requête sortante, pas stockée comme préférence | Le temps de la requête | — |

Le profil ne part pas vers Sciensano, IRCELINE ni Open-Meteo : ces appels ne contiennent que le lieu commun et les paramètres météo. La personnalisation se fait ensuite dans `Advisor`.

## Flux sortants (réseau, tiers, sous-traitants)
| Destination | Données envoyées | Pourquoi | Région / DPA |
|---|---|---|---|
| IRCELINE, Open-Meteo | Coordonnées d'Anderlecht, pas le profil | Mesures et prévisions | À confirmer dans les conditions de chaque service |
| Neon Postgres, Render (API), Cloudflare (Pages, Worker) | Compte, réglages, état | Hébergement | Francfort pour Neon et Render (décrit dans `CLAUDE.md`) ; DPA à confirmer, pas revu ce tour |
| SMTP éventuel | Adresse e-mail, contenu du message | Mot de passe oublié | Selon `spring.mail.host` |
| healthchecks.io (facultatif, si le secret `HEALTHCHECK_URL` existe) | Aucune donnée personnelle : un `POST` vide envoyé par le Worker Cloudflare (adresse IP de Cloudflare, pas celle d'un utilisateur) | Être prévenu par e-mail si le cron s'arrête | Service hors appli ; à vérifier au moment d'activer la sonde |

## Constats ouverts
| Gravité | Constat | Proposition | Statut |
|---|---|---|---|
| Moyen | Pas de notice de confidentialité dans l'appli (art. 13), alors que le profil de santé est maintenant demandé à l'ouverture | Page courte : qui, quoi, pourquoi, durée, droits, contact, APD. À valider avant de la rédiger | Ouvert, déjà signalé en revue du 2026-10-06 |
| Mineur | Le corps d'une alerte « fermez » peut citer le pollen (« bouleau »). Le journal du serveur n'écrit que le titre (`Notifier`), pas ce corps | Laisser le texte sur l'appareil ; ne pas ajouter le corps aux journaux | Vérifié dans `Notifier.kt` |

## Décisions
- 2026-10-13 : le profil stocke des cases (taxons, gêne, acariens, humidité), pas un texte libre ni un diagnostic. L'introduction est passable. Sciensano n'est pas appelé.
