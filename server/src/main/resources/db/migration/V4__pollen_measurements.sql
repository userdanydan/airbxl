-- Comptages quotidiens de Sciensano (station de Bruxelles), récoltés par PollenService et servis sur
-- GET /pollen. Une seule ligne (id = 1) : on ne garde que la dernière récolte, l'historique reste chez
-- Sciensano. Gardée en base pour survivre aux redémarrages de l'API (Render l'endort après 15 min) sans
-- retélécharger la page de Sciensano à chaque réveil. Aucune donnée personnelle.
create table pollen_measurements (
    id         smallint primary key check (id = 1),
    data       jsonb       not null, -- PollenMeasurements sérialisé (kotlinx, mêmes types que l'appli)
    fetched_at timestamptz not null  -- heure de la récolte (= data.fetchedAtMs)
);
