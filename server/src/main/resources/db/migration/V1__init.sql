create table users (
    uid        text primary key,            -- uid Firebase
    created_at timestamptz not null default now()
);

create table user_settings (
    uid        text primary key references users on delete cascade,
    data       jsonb not null,               -- Settings (:core), même JSON que les applis
    updated_at timestamptz not null
);

create table alert_states (
    uid        text primary key references users on delete cascade,
    data       jsonb not null,               -- AlertState (:core)
    updated_at timestamptz not null
);

create table push_subscriptions (
    id         bigserial primary key,
    uid        text not null references users on delete cascade,
    kind       text not null check (kind in ('WEB_PUSH', 'FCM')),
    endpoint   text not null unique,         -- URL Web Push ou jeton FCM
    p256dh     text,
    auth       text,
    created_at timestamptz not null default now()
);

create index push_subscriptions_uid on push_subscriptions (uid);
