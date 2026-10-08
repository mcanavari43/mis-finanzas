import { test, expect } from '@playwright/test';

// Prod is READ-ONLY: never create, edit or delete anything here. The real
// instance requires a login, so for now only health and the login page are
// checked.

test.describe('prod (read-only)', () => {
  test('the health endpoint reports UP', async ({ request }) => {
    const response = await request.get('/actuator/health');
    expect(response.status()).toBe(200);
    expect(await response.json()).toMatchObject({ status: 'UP' });
  });

  test('the login page loads', async ({ page }) => {
    const response = await page.goto('/login');
    expect(response?.status()).toBe(200);
    await expect(page.locator('input[type="password"]')).toBeVisible();
  });
});
