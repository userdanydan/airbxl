// Tests du Worker de cron : node --test (aucune dépendance). Lancés par la CI (job e2e).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { isDue, runScheduled, handleRequest, RETRY_AFTER_FAILURE_MS } from './worker.js';

/** KV en mémoire, même interface que Cloudflare (get/put/delete, valeurs texte). */
function fakeEnv(initial, extra = {}) {
  const kv = new Map(initial === undefined ? [] : [['nextTickAt', String(initial)]]);
  return {
    API_URL: 'https://api.test', CRON_SECRET: 's3cret',
    STATE: { get: async (k) => kv.get(k) ?? null, put: async (k, v) => { kv.set(k, v); }, delete: async (k) => { kv.delete(k); } },
    kv,
    ...extra,
  };
}

/** Remplace fetch : [responder] reçoit l'URL appelée (API ou sonde). Renvoie la liste des appels. */
function mockFetch(responder) {
  const calls = [];
  globalThis.fetch = async (url, init) => { calls.push({ url, init }); return responder(url, init); };
  return calls;
}
const wake = (env, now, secret = 's3cret') =>
  handleRequest(new Request('https://cron.test/wake', { method: 'POST', headers: { 'X-Cron-Secret': secret } }), env, now);
const tickOk = (nextTickAt) => () => new Response(JSON.stringify({ users: 0, nextTickAt }));

test("pas d'heure connue : on appelle l'API et on retient son prochain passage", async () => {
  const env = fakeEnv();
  const calls = mockFetch(tickOk(5_000));
  const r = await runScheduled(env, 1_000);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, 'https://api.test/jobs/tick');
  assert.equal(calls[0].init.headers['X-Cron-Secret'], 's3cret');
  assert.deepEqual(r, { called: true, next: 5_000 });
  assert.equal(env.kv.get('nextTickAt'), '5000');
});

test("avant l'heure prévue : l'API n'est pas réveillée", async () => {
  const env = fakeEnv(5_000);
  const calls = mockFetch(() => assert.fail('API appelée trop tôt'));
  const r = await runScheduled(env, 4_999);
  assert.equal(calls.length, 0);
  assert.equal(r.called, false);
});

test("API en erreur : nouvel essai dans 20 min, pas à chaque déclenchement (l'API ne reste pas éveillée)", async () => {
  const env = fakeEnv(1_000);
  mockFetch(() => new Response('down', { status: 503 }));
  await assert.rejects(runScheduled(env, 2_000), /tick 503/);
  assert.equal(Number(env.kv.get('nextTickAt')), 2_000 + RETRY_AFTER_FAILURE_MS);
  assert.ok(!isDue(2_000 + 10 * 60_000, Number(env.kv.get('nextTickAt'))));
});

test('POST /wake avec le bon secret avance le passage au prochain déclenchement', async () => {
  const env = fakeEnv(9_999_999);
  assert.equal((await wake(env, 1_000)).status, 204);
  const calls = mockFetch(tickOk(9_999_999));
  const r = await runScheduled(env, 2_000);
  assert.equal(calls.length, 1);
  assert.equal(r.called, true);
  assert.equal(env.kv.has('wakeRequestedAt'), false); // réveil honoré
});

test("un réveil demandé PENDANT un passage n'est pas écrasé par l'heure que ce passage enregistre", async () => {
  const env = fakeEnv(1_000);
  // L'utilisateur ouvre ses fenêtres pendant que l'API calcule (avec l'ancien état) : nextTickAt lointain.
  mockFetch(async () => { await wake(env, 2_500); return tickOk(9_999_999)(); });
  await runScheduled(env, 2_000);
  assert.equal(env.kv.get('nextTickAt'), '9999999');
  const calls = mockFetch(tickOk(9_999_999));
  assert.equal((await runScheduled(env, 2_000 + 10 * 60_000)).called, true); // passage suivant : honoré
  assert.equal(calls.length, 1);
});

test("un réveil demandé reste dû si le passage échoue", async () => {
  const env = fakeEnv(9_999_999);
  await wake(env, 1_000);
  mockFetch(() => new Response('down', { status: 503 }));
  await assert.rejects(runScheduled(env, 2_000));
  assert.equal(env.kv.get('wakeRequestedAt'), '1000');
});

test('POST /wake sans le bon secret est refusé ; autres chemins : 404', async () => {
  const env = fakeEnv(9_999_999);
  assert.equal((await wake(env, 1_000, 'faux')).status, 401);
  assert.equal(env.kv.has('wakeRequestedAt'), false);
  assert.equal((await handleRequest(new Request('https://cron.test/'), env)).status, 404);
});

test('sonde : ping à chaque déclenchement (même sans passage), /fail si l API est en erreur', async () => {
  const env = fakeEnv(5_000, { HEALTHCHECK_URL: 'https://hc.test/abc' });
  let calls = mockFetch(() => new Response('OK'));
  await runScheduled(env, 1_000); // trop tôt : pas d'appel à l'API, mais le cron est vivant
  assert.deepEqual(calls.map((c) => c.url), ['https://hc.test/abc']);
  calls = mockFetch((url) => (url.startsWith('https://hc.test') ? new Response('OK') : new Response('down', { status: 500 })));
  await assert.rejects(runScheduled(env, 6_000));
  assert.deepEqual(calls.map((c) => c.url), ['https://api.test/jobs/tick', 'https://hc.test/abc/fail']);
});

test('sonde injoignable : le passage réussit quand même', async () => {
  const env = fakeEnv(undefined, { HEALTHCHECK_URL: 'https://hc.test/abc' });
  mockFetch((url) => { if (url.startsWith('https://hc.test')) throw new Error('réseau'); return tickOk(5_000)(); });
  assert.equal((await runScheduled(env, 1_000)).called, true);
});
