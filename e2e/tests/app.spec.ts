import { expect, test, type Page } from '@playwright/test';
import { readFileSync } from 'node:fs';

// Mêmes réponses enregistrées que les tests d'intégration Kotlin.
const FIXTURES = new URL('../../shared/src/androidHostTest/resources/fixtures/', import.meta.url);
const FIXTURE_NOW = new Date(1_791_194_400_000); // heure de l'enregistrement

function fixtureFor(url: URL): string {
  if (url.pathname.startsWith('/sos/')) return `irceline_${url.searchParams.get('phenomenon')}.json`;
  if (url.pathname.startsWith('/rioifdm/')) return `rio_${url.searchParams.get('LAYERS')}.json`;
  return url.host.startsWith('air-quality') ? 'openmeteo_air.json' : 'openmeteo_weather.json';
}

/** Ouvre l'appli avec horloge figée et API simulées ; renvoie les hôtes appelés et les erreurs JS. */
async function openApp(page: Page, { failHost }: { failHost?: string } = {}) {
  const calledHosts = new Set<string>();
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.clock.setFixedTime(FIXTURE_NOW);
  await page.route(/geo\.irceline\.be|open-meteo\.com/, (route) => {
    const url = new URL(route.request().url());
    calledHosts.add(url.host);
    if (url.host === failHost) return route.fulfill({ status: 503, body: 'down' });
    return route.fulfill({
      body: readFileSync(new URL(fixtureFor(url), FIXTURES)),
      contentType: 'application/json',
      headers: { 'access-control-allow-origin': '*' },
    });
  });
  await page.goto('/');
  await expect(page.locator('#loading')).toHaveCount(0);
  await expect(page.locator('#composeApp canvas')).toBeVisible();
  return { calledHosts, errors };
}

const alertState = (page: Page) =>
  page.evaluate(() => JSON.parse(localStorage.getItem('airbxl.alert_state') ?? 'null'));

test('charge les 4 sources et calcule le conseil du moment', async ({ page }) => {
  const { calledHosts, errors } = await openApp(page);

  // Le conseil est persisté après le premier rafraîchissement : chaîne complète Wasm → Ktor → logique → stockage.
  await expect.poll(() => alertState(page)).toMatchObject({ lastZone: 'RED' });
  expect([...calledHosts].sort()).toEqual(['air-quality-api.open-meteo.com', 'api.open-meteo.com', 'geo.irceline.be']);
  expect(errors).toEqual([]);
});

test('« J\'ouvre les fenêtres » enregistre l\'aération', async ({ page }) => {
  await openApp(page);
  await expect.poll(() => alertState(page)).toMatchObject({ lastZone: 'RED' });

  await page.mouse.click(405, 416); // bouton de la carte « Maintenant » (layout déterministe avec les fixtures)

  await expect.poll(() => alertState(page)).toMatchObject({ windowsOpenSinceMs: FIXTURE_NOW.getTime() });
});

test('une panne météo ne fait pas planter l\'appli', async ({ page }) => {
  const { errors } = await openApp(page, { failHost: 'api.open-meteo.com' });

  await page.waitForTimeout(1_000);
  expect(await alertState(page)).toBeNull(); // rien calculé, mais l'UI tourne (message d'erreur affiché)
  expect(errors).toEqual([]);
});
