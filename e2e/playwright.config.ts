import { defineConfig, devices } from '@playwright/test';

// Target instance, e.g. https://demo.finanzas.omnigestion.app. Required: these
// checks only ever run against a deployed instance, never a local server.
const baseURL = process.env.E2E_BASE_URL;
if (!baseURL) {
  throw new Error('Set E2E_BASE_URL to the instance under test (e.g. https://demo.finanzas.omnigestion.app)');
}

// Traces, screenshots and videos capture page content, headers and cookies.
// Keep them (on failure only) for the public demo, which holds fictitious
// data; against any other host (a real instance) record nothing at all.
const DEMO_HOST = 'demo.finanzas.omnigestion.app';
const isDemo = new URL(baseURL).hostname === DEMO_HOST;
const failureArtifacts = isDemo
  ? ({ trace: 'retain-on-failure', screenshot: 'only-on-failure', video: 'retain-on-failure' } as const)
  : ({ trace: 'off', screenshot: 'off', video: 'off' } as const);

export default defineConfig({
  testDir: './tests',
  // The demo suite writes data; keep runs deterministic and polite to the VPS.
  fullyParallel: false,
  workers: 1,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  reporter: process.env.CI ? [['list'], ['html', { open: 'never' }]] : [['list']],
  use: {
    baseURL,
    // The app's default locale is es; pin it so selectors match messages_es.properties.
    locale: 'es-ES',
    trace: 'off',
    screenshot: 'off',
    video: 'off',
  },
  projects: [
    {
      name: 'desktop-chromium',
      use: { ...devices['Desktop Chrome'], locale: 'es-ES', ...failureArtifacts },
    },
    {
      name: 'iphone-webkit',
      use: { ...devices['iPhone 17'], locale: 'es-ES', ...failureArtifacts },
    },
  ],
});
