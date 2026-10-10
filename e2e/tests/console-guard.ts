import { test as base, expect, type Page } from '@playwright/test';

/**
 * Collects every console error and uncaught page error of `page` into `errors`.
 * Content-Security-Policy violations are reported as console errors, so this
 * also catches a script or style the CSP blocks. Use it for any extra page a
 * test opens itself (a second browser context, for example).
 */
export function watchConsole(page: Page, errors: string[]): void {
  page.on('console', (msg) => {
    if (msg.type() === 'error') errors.push(`console: ${msg.text()}`);
  });
  page.on('pageerror', (err) => errors.push(`pageerror: ${err.message}`));
}

/**
 * A `page` that fails the test on any console error or uncaught page error.
 * The fixture is automatic, so every test written with this `test` is guarded
 * even when it does not ask for `consoleErrors`; tests that open more pages
 * pass them to `watchConsole` with the same array.
 */
export const test = base.extend<{ consoleErrors: string[] }>({
  consoleErrors: [
    async ({ page }, use) => {
      const errors: string[] = [];
      watchConsole(page, errors);
      await use(errors);
      expect(errors, 'console errors on the page').toEqual([]);
    },
    { auto: true },
  ],
});

export { expect };
