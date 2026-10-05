-- Comptes gérés par le serveur (e-mail + mot de passe), à la place de Firebase.
alter table users
    add column email           text not null,
    add column password_hash   text not null,
    add column email_verified  boolean not null default false,
    add column failed_logins   int not null default 0,
    add column locked_until    timestamptz;

create unique index users_email on users (lower(email));

-- Jetons de rafraîchissement : seul le hash SHA-256 est stocké. Une « famille » = une session
-- (rotation à chaque usage ; réutilisation d'un ancien jeton ⇒ toute la famille est révoquée).
create table refresh_tokens (
    token_hash  text primary key,
    uid         text not null references users on delete cascade,
    family      uuid not null,
    expires_at  timestamptz not null,
    revoked_at  timestamptz,
    created_at  timestamptz not null default now()
);
create index refresh_tokens_family on refresh_tokens (family);

create table password_reset_tokens (
    token_hash  text primary key,
    uid         text not null references users on delete cascade,
    expires_at  timestamptz not null,
    used_at     timestamptz
);
