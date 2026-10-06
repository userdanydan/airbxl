import { defineConfig } from '@playwright/test';

// E2E du bundle Wasm de prod. Prérequis : ./gradlew :shared:wasmJsBrowserDistribution
export default defineConfig({
  testDir: 'tests',
  timeout: 30_000,
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['github'], ['html', { open: 'never' }]] : 'list',
  use: {
    baseURL: 'http://localhost:8080',
    viewport: { width: 1280, height: 720 },
    // Navigateur en français de Belgique : l'appli démarre en français (langue du navigateur).
    // Le test des langues change ce réglage localement.
    locale: 'fr-BE',
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { browserName: 'chromium' } }],
  webServer: {
    command: 'node serve.mjs',
    url: 'http://localhost:8080',
    reuseExistingServer: !process.env.CI,
  },
});
