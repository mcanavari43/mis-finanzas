import { defineConfig, devices } from '@playwright/test';

// Target instance, e.g. https://staging.finanzas.omnigestion.app. Required: these checks only ever run
// against a deployed instance, never a local server.
const baseURL = process.env.E2E_BASE_URL;
if (!baseURL) {
  throw new Error('Set E2E_BASE_URL to the instance under test (e.g. https://staging.finanzas.omnigestion.app)');
}

// Traces, screenshots and videos capture page content, headers and cookies: record none of them, the run signs in
// with real credentials. The suite needs E2E_EMAIL / E2E_PASSWORD (admin) and E2E_USER_EMAIL / E2E_USER_PASSWORD (user).

export default defineConfig({
  testDir: './tests/staging',
  // The suite writes data; keep runs deterministic and polite to the VPS.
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
      use: { ...devices['Desktop Chrome'], locale: 'es-ES' },
    },
    {
      name: 'iphone-webkit',
      use: { ...devices['iPhone 17'], locale: 'es-ES' },
    },
  ],
});
