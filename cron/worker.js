// Cron Cloudflare (gratuit) : déclenche le passage des alertes sur l'API… seulement quand c'est utile.
//
// Le déclencheur tourne toutes les 10 min, mais n'appelle l'API que si l'heure du « prochain passage
// utile » est atteinte. Cette heure est renvoyée par l'API à chaque passage (TickReport.nextTickAt :
// prochaine aération planifiée, rappel de fermeture, surveillance des fenêtres ouvertes, sinon 6 h) et
// gardée dans le stockage KV gratuit de Cloudflare. Entre deux, l'API Render (et la base Neon) dorment :
// les 750 h/mois gratuites de Render sont partagées entre tous les services du compte.
//
// L'API peut aussi demander un passage anticipé (POST /wake) quand un utilisateur change quelque chose.
//
// Secrets (wrangler secret put, envoyés par la CI) : API_URL, CRON_SECRET. Stockage KV lié : STATE.

const NEXT_KEY = 'nextTickAt';

/** Faut-il appeler l'API maintenant ? Pas d'heure connue (premier passage, réveil demandé) ⇒ oui. */
export function isDue(now, nextTickAt) {
  return !Number.isFinite(nextTickAt) || now >= nextTickAt;
}

/** Comparaison en temps constant (le secret ne doit pas se deviner caractère par caractère). */
function sameSecret(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

export async function runScheduled(env, now = Date.now()) {
  const stored = await env.STATE.get(NEXT_KEY);
  const next = stored === null ? NaN : Number(stored);
  if (!isDue(now, next)) return { called: false, next };

  // Render Free peut dormir : le premier appel le réveille (30-60 s), on attend la réponse.
  const res = await fetch(`${env.API_URL}/jobs/tick`, {
    method: 'POST',
    headers: { 'X-Cron-Secret': env.CRON_SECRET },
    signal: AbortSignal.timeout(120_000),
  });
  const body = await res.text();
  // Échec : on ne mémorise rien, le passage sera retenté au prochain déclenchement (10 min).
  if (!res.ok) throw new Error(`tick ${res.status}: ${body.slice(0, 200)}`); // visible dans les logs du Worker
  const report = JSON.parse(body);
  await env.STATE.put(NEXT_KEY, String(report.nextTickAt));
  console.log(`tick ok, prochain passage ${new Date(report.nextTickAt).toISOString()} : ${body}`);
  return { called: true, next: report.nextTickAt };
}

export async function handleRequest(request, env) {
  const url = new URL(request.url);
  if (request.method !== 'POST' || url.pathname !== '/wake') return new Response('Not found', { status: 404 });
  if (!sameSecret(request.headers.get('X-Cron-Secret'), env.CRON_SECRET)) return new Response('Unauthorized', { status: 401 });
  // Oublier l'heure prévue ⇒ passage au prochain déclenchement. (Une écriture KV par réveil : le plan
  // gratuit en autorise 1 000/jour, largement assez à cette échelle.)
  await env.STATE.delete(NEXT_KEY);
  return new Response(null, { status: 204 });
}

export default {
  async scheduled(event, env, ctx) {
    await runScheduled(env);
  },
  async fetch(request, env) {
    return handleRequest(request, env);
  },
};
