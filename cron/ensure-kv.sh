#!/usr/bin/env bash
# Avant le déploiement du Worker (job deploy de la CI) : retrouve le stockage KV « airbxl-cron-state »,
# le crée s'il n'existe pas encore, et écrit son identifiant dans wrangler.toml (à la place de __KV_ID__).
# Idempotent : relancé à chaque déploiement sans rien recréer.
set -euo pipefail
title="airbxl-cron-state"
find_id() {
  npx wrangler kv namespace list | node -e '
    let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
      const ns = JSON.parse(s).find(n => n.title === process.argv[1] || n.title.endsWith("-" + process.argv[1]));
      console.log(ns ? ns.id : "");
    });' "$title"
}
id="$(find_id)"
if [ -z "$id" ]; then
  npx wrangler kv namespace create "$title" > /dev/null
  id="$(find_id)"
fi
test -n "$id"
sed -i.bak "s/__KV_ID__/$id/" wrangler.toml && rm -f wrangler.toml.bak
echo "Stockage KV $title : $id"
