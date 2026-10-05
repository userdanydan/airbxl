// Cron Cloudflare (gratuit) : déclenche le passage des alertes sur l'API toutes les 15 min.
// Secrets (wrangler secret put) : API_URL (ex. https://airbxl-api.onrender.com), CRON_SECRET.
export default {
  async scheduled(event, env, ctx) {
    // Render Free peut dormir : le premier appel le réveille (30-60 s), on attend la réponse.
    const res = await fetch(`${env.API_URL}/jobs/tick`, {
      method: 'POST',
      headers: { 'X-Cron-Secret': env.CRON_SECRET },
      signal: AbortSignal.timeout(120_000),
    });
    const body = await res.text();
    if (!res.ok) throw new Error(`tick ${res.status}: ${body.slice(0, 200)}`); // visible dans les logs du Worker
    console.log(`tick ok: ${body}`);
  },
};
