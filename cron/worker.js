// Cron Cloudflare (gratuit) : déclenche le passage des alertes sur l'API… seulement quand c'est utile.
//
// Le déclencheur tourne toutes les 10 min, mais n'appelle l'API que si l'heure du « prochain passage
// utile » est atteinte. Cette heure est renvoyée par l'API à chaque passage (TickReport.nextTickAt :
// prochaine aération planifiée, rappel de fermeture, surveillance des fenêtres ouvertes, sinon 2 h s'il y a
// des abonnés et 6 h s'il n'y en a pas) et
// gardée dans le stockage KV gratuit de Cloudflare. Entre deux, l'API Render (et la base Neon) dorment :
// les 750 h/mois gratuites de Render sont partagées entre tous les services du compte.
//
// L'API peut aussi demander un passage anticipé (POST /wake) quand un utilisateur change quelque chose.
//
// Sonde (facultative) : si HEALTHCHECK_URL est défini (check gratuit healthchecks.io, période 10 min), chaque
// déclenchement le « pingue » : succès (passage fait ou inutile) ou /fail (API en erreur). Si le cron s'arrête
// (Worker supprimé, déclencheur cassé, secret changé d'un seul côté…), healthchecks.io ne reçoit plus rien ou
// reçoit /fail, et envoie un e-mail. Sans cette sonde, une panne du cron passe inaperçue : rien ne se plaint.
//
// Secrets (wrangler secret put, envoyés par la CI) : API_URL, CRON_SECRET, HEALTHCHECK_URL (facultatif).
// Stockage KV lié : STATE.

const NEXT_KEY = 'nextTickAt';
/**
 * Réveil demandé par l'API, gardé dans une clé À PART (et non en effaçant NEXT_KEY) : un /wake reçu PENDANT
 * un passage serait sinon écrasé par l'heure que ce passage enregistre en fin de course, calculée avant le
 * changement de l'utilisateur. La clé n'est effacée que si la demande est antérieure au début du passage.
 */
const WAKE_KEY = 'wakeRequestedAt';
/**
 * Après un échec (API ou sources de données en panne) : nouvel essai dans 20 min, pas à chaque déclenchement.
 * Réessayer toutes les 10 min garderait l'API Render éveillée en continu pendant toute la panne (quota de
 * 750 h) ; 20 min reste assez court pour une alerte d'aération (fenêtre d'1 h, voir AlertEngine).
 */
export const RETRY_AFTER_FAILURE_MS = 20 * 60_000;

/** Faut-il appeler l'API maintenant ? Pas d'heure connue (premier passage) ou réveil demandé ⇒ oui. */
export function isDue(now, nextTickAt, wakeRequested = false) {
  return wakeRequested || !Number.isFinite(nextTickAt) || now >= nextTickAt;
}

/** Comparaison en temps constant (le secret ne doit pas se deviner caractère par caractère). */
function sameSecret(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

/** Ping de la sonde ; ne fait jamais échouer le passage (la sonde est un témoin, pas une dépendance). */
async function ping(env, ok) {
  if (!env.HEALTHCHECK_URL) return;
  try {
    await fetch(ok ? env.HEALTHCHECK_URL : `${env.HEALTHCHECK_URL}/fail`, { method: 'POST', signal: AbortSignal.timeout(10_000) });
  } catch (e) {
    console.warn(`sonde injoignable : ${e.message}`);
  }
}

/** Un passage du cron (toutes les 10 min). Échec ⇒ exception (visible dans les logs du Worker). */
export async function runScheduled(env, now = Date.now()) {
  try {
    const result = await tickIfDue(env, now);
    await ping(env, true);
    return result;
  } catch (e) {
    await ping(env, false);
    throw e;
  }
}

async function tickIfDue(env, now) {
  const stored = await env.STATE.get(NEXT_KEY);
  const next = stored === null ? NaN : Number(stored);
  const wake = await env.STATE.get(WAKE_KEY);
  if (!isDue(now, next, wake !== null)) return { called: false, next };

  let report;
  try {
    // Render Free peut dormir : le premier appel le réveille (30-60 s), on attend la réponse.
    const res = await fetch(`${env.API_URL}/jobs/tick`, {
      method: 'POST',
      headers: { 'X-Cron-Secret': env.CRON_SECRET },
      signal: AbortSignal.timeout(120_000),
    });
    const body = await res.text();
    if (!res.ok) throw new Error(`tick ${res.status}: ${body.slice(0, 200)}`);
    report = JSON.parse(body);
    console.log(`tick ok, prochain passage ${new Date(report.nextTickAt).toISOString()} : ${body}`);
  } catch (e) {
    // Nouvel essai dans RETRY_AFTER_FAILURE_MS. Le réveil demandé est gardé : il reste à honorer.
    await env.STATE.put(NEXT_KEY, String(now + RETRY_AFTER_FAILURE_MS));
    throw e;
  }
  await env.STATE.put(NEXT_KEY, String(report.nextTickAt));
  // Réveil honoré par ce passage s'il a été demandé AVANT son début ; sinon (demande arrivée pendant le
  // passage), on le garde pour le déclenchement suivant.
  const wakeNow = await env.STATE.get(WAKE_KEY);
  if (wakeNow !== null && Number(wakeNow) <= now) await env.STATE.delete(WAKE_KEY);
  return { called: true, next: report.nextTickAt };
}

export async function handleRequest(request, env, now = Date.now()) {
  const url = new URL(request.url);
  if (request.method !== 'POST' || url.pathname !== '/wake') return new Response('Not found', { status: 404 });
  if (!sameSecret(request.headers.get('X-Cron-Secret'), env.CRON_SECRET)) return new Response('Unauthorized', { status: 401 });
  // Passage au prochain déclenchement (≤ 10 min). Une écriture KV par réveil : le plan gratuit en autorise
  // 1 000/jour, largement assez à cette échelle.
  await env.STATE.put(WAKE_KEY, String(now));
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
