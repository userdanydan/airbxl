-- Le blocage après échecs de connexion se fait désormais en mémoire, par couple (IP, adresse) :
-- voir RateLimiter et AuthService.login. Le blocage par compte en base permettait à n'importe qui de
-- bloquer le compte d'autrui et révélait l'existence des comptes. Colonnes devenues inutiles.
alter table users
    drop column failed_logins,
    drop column locked_until;
