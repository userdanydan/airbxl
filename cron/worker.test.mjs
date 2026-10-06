// Tests du Worker de cron : node --test (aucune dépendance). Lancés par la CI (job e2e).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { isDue, runScheduled, handleRequest } from './worker.js';

/** KV en mémoire, même interface que Cloudflare (get/put/delete, valeurs texte). */
function fakeEnv(initial) {
  const kv = new Map(initial === undefined ? [] : [['nextTickAt', String(initial)]]);
  return {
    API_URL: 'https://api.test', CRON_SECRET: 's3cret',
    STATE: { get: async (k) => kv.get(k) ?? null, put: async (k, v) => { kv.set(k, v); }, delete: async (k) => { kv.delete(k); } },
    kv,
  };
}

function mockApi(responder) {
  const calls = [];
  globalThis.fetch = async (url, init) => { calls.push({ url, init }); return responder(); };
  return calls;
}

test("pas d'heure connue : on appelle l'API et on retient son prochain passage", async () => {
  const env = fakeEnv();
  const calls = mockApi(() => new Response(JSON.stringify({ users: 0, nextTickAt: 5_000 })));
  const r = await runScheduled(env, 1_000);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, 'https://api.test/jobs/tick');
  assert.equal(calls[0].init.headers['X-Cron-Secret'], 's3cret');
  assert.deepEqual(r, { called: true, next: 5_000 });
  assert.equal(env.kv.get('nextTickAt'), '5000');
});

test("avant l'heure prévue : l'API n'est pas réveillée", async () => {
  const env = fakeEnv(5_000);
  const calls = mockApi(() => assert.fail('API appelée trop tôt'));
  const r = await runScheduled(env, 4_999);
  assert.equal(calls.length, 0);
  assert.equal(r.called, false);
});

test("API en erreur : rien n'est retenu, nouvel essai au prochain déclenchement", async () => {
  const env = fakeEnv(1_000);
  mockApi(() => new Response('down', { status: 503 }));
  await assert.rejects(runScheduled(env, 2_000), /tick 503/);
  assert.equal(env.kv.get('nextTickAt'), '1000'); // inchangé ⇒ toujours « dû »
  assert.ok(isDue(2_600_000, Number(env.kv.get('nextTickAt'))));
});

test('POST /wake avec le bon secret avance le passage au prochain déclenchement', async () => {
  const env = fakeEnv(9_999_999);
  const res = await handleRequest(new Request('https://cron.test/wake', { method: 'POST', headers: { 'X-Cron-Secret': 's3cret' } }), env);
  assert.equal(res.status, 204);
  assert.equal(env.kv.has('nextTickAt'), false);
});

test('POST /wake sans le bon secret est refusé ; autres chemins : 404', async () => {
  const env = fakeEnv(9_999_999);
  const bad = await handleRequest(new Request('https://cron.test/wake', { method: 'POST', headers: { 'X-Cron-Secret': 'faux' } }), env);
  assert.equal(bad.status, 401);
  assert.equal(env.kv.get('nextTickAt'), '9999999');
  assert.equal((await handleRequest(new Request('https://cron.test/'), env)).status, 404);
});
