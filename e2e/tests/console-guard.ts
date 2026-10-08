import { test as base, expect } from '@playwright/test';

/**
 * A `page` that fails the test on any console error or uncaught page error.
 * Content-Security-Policy violations are reported as console errors, so this
 * also catches a script or style the CSP blocks.
 */
export const test = base.extend<{ consoleErrors: string[] }>({
  consoleErrors: async ({ page }, use) => {
    const errors: string[] = [];
    page.on('console', (msg) => {
      if (msg.type() === 'error') errors.push(`console: ${msg.text()}`);
    });
    page.on('pageerror', (err) => errors.push(`pageerror: ${err.message}`));
    await use(errors);
    expect(errors, 'console errors on the page').toEqual([]);
  },
});

export { expect };
