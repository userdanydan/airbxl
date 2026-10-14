import { expect, test, type Locator, type Page } from '@playwright/test';
import { readFileSync } from 'node:fs';

// Mêmes réponses enregistrées que les tests d'intégration Kotlin.
const FIXTURES = new URL('../../testdata/api/', import.meta.url);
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
  // Notre API (comptages Sciensano) : jamais la vraie prod depuis un test. 503 = « pas encore de récolte » :
  // l'appli doit fonctionner sans. (Une route enregistrée plus tard par un test, comme celle du compte, ne
  // s'applique pas ici : Playwright essaie d'abord la dernière route déclarée.)
  await page.route('https://airbxl-api.onrender.com/pollen', (route) =>
    route.fulfill({ status: 503, body: '', headers: { 'access-control-allow-origin': '*' } }));
  await page.goto('/');
  await expect(page.locator('#loading')).toHaveCount(0);
  await expect(page.locator('#composeApp canvas')).toBeVisible();
  // L'introduction couvre les onglets tant qu'elle n'est pas passée. Les autres tests
  // vérifient le conseil, pas les questions : on fait comme quelqu'un qui passe.
  // Bloc idempotent réessayé jusqu'à ce que les onglets soient là, car trois courses existent juste après
  // le premier dessin : introduction pas encore composée (ni « Passer » ni onglets), clic absorbé par le
  // canvas (« Passer » toujours là), et « Passer » qui disparaît entre sa détection et le clic (clic
  // précédent réussi). Une boucle « cliquer N fois » échouait ~1 fois sur 6 (revue du 2026-10-14).
  const skip = page.getByRole('button', { name: /^(Passer|Overslaan|Skip)$/ });
  const tabs = page.getByRole('button', { name: /^(Maintenant|Nu|Now)$/ });
  await expect(async () => {
    if (await tabs.count() > 0) return;
    const box = await skip.boundingBox({ timeout: 1_000 }).catch(() => null);
    if (box) await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2, { delay: 80 });
    await expect(tabs).toBeVisible({ timeout: 1_000 });
  }).toPass({ timeout: 20_000 });
  return { calledHosts, errors };
}

/**
 * Compose dessine dans un <canvas> et expose en plus un arbre d'accessibilité (DOM caché dessous).
 * On attend le nœud du bouton (= bouton réellement composé), puis on clique à sa position sur le canvas.
 * Clic « humain » (bouton maintenu 80 ms) : un clic instantané juste après la saisie dans un champ est
 * absorbé par Compose Web (perte de focus du champ) ; un vrai utilisateur ne rencontre pas ce cas.
 */
async function tap(target: Locator) {
  await expect(target).toBeVisible();
  const box = (await target.boundingBox())!;
  await target.page().mouse.click(box.x + box.width / 2, box.y + box.height / 2, { delay: 80 });
}

/**
 * Valide le formulaire de connexion. Mesuré : sous charge, un clic sur le bouton juste après la saisie
 * est parfois absorbé par la perte de focus du champ (≈ 1 fois sur 4 avec 4 navigateurs en parallèle).
 * On fait comme un utilisateur qui clique d'abord à côté : 100 % fiable.
 */
async function submitLogin(page: Page) {
  await tap(page.getByText('Compte', { exact: true }));
  await tap(page.getByRole('button', { name: 'Se connecter' }));
}

const alertState = (page: Page) =>
  page.evaluate(() => JSON.parse(localStorage.getItem('airbxl.alert_state') ?? 'null'));

test('charge les 4 sources et calcule le conseil du moment', async ({ page }) => {
  const { calledHosts, errors } = await openApp(page);

  // Le conseil est persisté après le premier rafraîchissement : chaîne complète Wasm → Ktor → logique → stockage.
  await expect.poll(() => alertState(page)).toMatchObject({ lastZone: 'RED' });
  await expect(page.getByText('À éviter : gardez fermé')).toBeVisible();
  expect([...calledHosts].sort()).toEqual(['air-quality-api.open-meteo.com', 'api.open-meteo.com', 'geo.irceline.be']);
  expect(errors).toEqual([]);
});

test('« J\'ouvre les fenêtres » enregistre l\'aération', async ({ page }) => {
  await openApp(page);
  await expect.poll(() => alertState(page)).toMatchObject({ lastZone: 'RED' });

  await tap(page.getByRole('button', { name: /J'ouvre les fenêtres/ }));

  await expect.poll(() => alertState(page)).toMatchObject({ windowsOpenSinceMs: FIXTURE_NOW.getTime() });
});

test('une panne météo ne fait pas planter l\'appli', async ({ page }) => {
  const { errors } = await openApp(page, { failHost: 'api.open-meteo.com' });

  await expect(page.getByText(/Impossible de récupérer les données/)).toBeVisible();
  expect(await alertState(page)).toBeNull(); // rien calculé ni persisté
  expect(errors).toEqual([]);
});

test('connexion au compte depuis les réglages', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  // API AirBXL simulée : un compte, des réglages à 18 °C côté serveur.
  await page.route('https://airbxl-api.onrender.com/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    const cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': 'Authorization, Content-Type', 'access-control-allow-methods': 'GET, PUT, POST, DELETE' };
    // Requête préalable CORS (le front et l'API ont des origines différentes), comme le fait Spring en prod.
    if (route.request().method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors });
    const json = (body: unknown, status = 200) =>
      route.fulfill({ status, body: JSON.stringify(body), contentType: 'application/json', headers: cors });
    if (path === '/auth/login') {
      const { password } = route.request().postDataJSON();
      return password === 'bon-mot-de-passe'
        ? json({ accessToken: 'a', refreshToken: 'r', expiresIn: 900 })
        : json({ status: 401, detail: 'Identifiants invalides' }, 401);
    }
    if (path === '/api/me/settings') return json({ targetTemperature: 18.0, onboardingCompleted: true });
    return json({}, 404);
  });
  await openApp(page);

  await tap(page.getByRole('button', { name: 'Réglages' }));
  // Compose Web expose les champs comme « textbox » sans nom (libellé non relié) : on les prend dans l'ordre.
  const [emailField, passwordField] = [page.getByRole('textbox').nth(0), page.getByRole('textbox').nth(1)];
  await tap(emailField);
  await page.keyboard.type('dan@example.be');
  await tap(passwordField);
  await page.keyboard.type('mauvais-mot-de-passe');
  await submitLogin(page);
  await expect(page.getByText('Identifiants invalides')).toBeVisible();

  await tap(passwordField);
  for (let i = 0; i < 'mauvais-mot-de-passe'.length; i++) await page.keyboard.press('Backspace');
  await page.keyboard.type('bon-mot-de-passe');
  await submitLogin(page);

  await expect(page.getByText('Connecté : dan@example.be')).toBeVisible();
  // Réglages du compte appliqués et persistés localement.
  await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('airbxl.settings') ?? '{}').targetTemperature)).toBe(18);
  expect(errors).toEqual([]);
});

test.describe('langues', () => {
  test.use({ locale: 'nl-BE' });

  test('démarre dans la langue du navigateur et se change dans les réglages', async ({ page }) => {
    const { errors } = await openApp(page);
    await expect(page.getByRole('button', { name: 'Instellingen' })).toBeVisible();
    await expect(page.getByText('Te vermijden: hou de ramen dicht')).toBeVisible();
    expect(await page.title()).toBe('Brusselse Lucht');

    // Conventions de nombres et d'heures via l'API Intl du navigateur (virgule décimale en néerlandais).
    await expect(page.getByText(/Vandaag 16:00/)).toBeVisible();
    await tap(page.getByRole('button', { name: 'Instellingen' }));
    // Valeurs plus bas dans la page (hors écran) : on vérifie leur présence, et l'absence du format anglais.
    await expect(page.getByText('21,0°', { exact: true }).first()).toBeAttached();
    await expect(page.getByText('55%', { exact: true }).first()).toBeAttached();
    await expect(page.getByText('21.0°', { exact: true })).toHaveCount(0);
    await tap(page.getByRole('button', { name: 'English' }));
    await expect(page.getByText('21.0°', { exact: true }).first()).toBeAttached();
    await expect(page.getByText('21,0°', { exact: true })).toHaveCount(0);

    await expect(page.getByRole('button', { name: 'Settings' })).toBeVisible();
    await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('airbxl.settings') ?? '{}').language)).toBe('en');
    await expect.poll(() => page.title()).toBe('Brussels Air');
    await tap(page.getByRole('button', { name: 'Now' }));
    await expect(page.getByText('Avoid: keep the windows closed')).toBeVisible();
    expect(errors).toEqual([]);
  });
});
