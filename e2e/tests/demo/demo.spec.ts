import { test, expect } from '../console-guard';
import { test as plainTest } from '@playwright/test';

// The public demo (Spring profile `demo`) needs no login: the demo security chain
// signs every visitor in automatically as the seeded demo user (DemoAutoLoginFilter),
// so these checks stay login-free.
//
// Selectors use roles and labels from messages_es.properties (default locale es).

test.describe('demo', () => {
  test('dashboard loads with the demo banner and the category chart', async ({ page, consoleErrors }) => {
    await page.goto('/');
    await expect(page).toHaveURL(/\/dashboard$/);

    await expect(page.getByRole('note').filter({ hasText: 'Demo con datos ficticios' })).toBeVisible();

    const chart = page.getByRole('img', { name: 'Gastos por categoría' });
    await expect(chart).toBeVisible();
    // Chart.js (vendored, CSP script-src 'self') attached a chart to the canvas.
    await page.waitForFunction(() => {
      const w = window as unknown as { Chart?: { getChart(el: Element | null): unknown } };
      return !!w.Chart && !!w.Chart.getChart(document.getElementById('categoryChart'));
    });
    const box = await chart.boundingBox();
    expect(box?.width ?? 0).toBeGreaterThan(0);
    expect(box?.height ?? 0).toBeGreaterThan(0);
    expect(consoleErrors).toEqual([]);
  });

  test('a manual expense appears in the ledger', async ({ page, consoleErrors }) => {
    const runId = process.env.GITHUB_RUN_ID ?? `local-${Date.now()}`;
    const concept = `E2E ${runId} ${test.info().project.name}`;
    const today = new Date().toISOString().slice(0, 10);

    await page.goto('/transactions/new?type=EXPENSE');
    await page.getByLabel('Importe').fill('1.23');
    await page.getByLabel('Fecha').fill(today);
    await page.getByLabel('Descripción').fill(concept);
    // The demo account is shared by every visitor: use one of its seeded categories (index 0 is the
    // disabled "choose" placeholder) instead of creating one, and delete the expense afterwards.
    await page.getByLabel('Categoría', { exact: true }).selectOption({ index: 1 });
    await page.getByRole('button', { name: 'Guardar' }).click();

    await expect(page).toHaveURL(/\/transactions(\?|$)/);
    await expect(page.getByRole('heading', { name: 'Movimientos', level: 1 })).toBeVisible();
    const item = page.getByRole('listitem').filter({ hasText: concept });
    try {
      await expect(item).toBeVisible();
      await expect(item).toContainText(/1[.,]23/);
    } finally {
      // The delete form asks window.confirm() first; Playwright dismisses dialogs by default.
      page.once('dialog', (dialog) => dialog.accept());
      await item.getByRole('button', { name: 'Eliminar' }).click();
      await expect(page.getByRole('listitem').filter({ hasText: concept })).toHaveCount(0);
    }
    expect(consoleErrors).toEqual([]);
  });

  test('the + menu offers expense and income (no scanning in the demo)', async ({ page, consoleErrors }) => {
    await page.goto('/dashboard');
    const bar = page.getByRole('navigation', { name: 'Navegación principal' });
    const plus = bar.locator('summary');

    await expect(plus).toHaveAccessibleName('Añadir: un gasto o un ingreso');
    await plus.click();
    await expect(bar.getByRole('link', { name: 'Ingreso', exact: true })).toBeVisible();
    await expect(bar.getByRole('link', { name: 'Escanear ticket' })).toHaveCount(0);
    await bar.getByRole('link', { name: 'Gasto', exact: true }).click();
    await expect(page).toHaveURL(/\/transactions\/new\?type=EXPENSE$/);
    expect(consoleErrors).toEqual([]);
  });

  test('Customize shows the budgets without the category management', async ({ page, consoleErrors }) => {
    await page.goto('/dashboard');
    await page.getByRole('navigation', { name: 'Navegación principal' })
      .getByRole('link', { name: 'Personalizar' }).click();
    await expect(page.getByRole('heading', { name: 'Personalizar', level: 1 })).toBeVisible();
    await expect(page.getByRole('main').getByRole('listitem').filter({ hasText: 'Supermercado' })
      .getByLabel('Presupuesto mensual (EUR)')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Guardar presupuestos' })).toBeVisible();
    // Category management does not exist in the demo.
    await expect(page.getByRole('heading', { name: '+ Nueva categoría' })).toHaveCount(0);
    expect(consoleErrors).toEqual([]);
  });

  test('the tone selector switches to angry and back to normal', async ({ page, consoleErrors }) => {
    await page.goto('/insights');
    const tones = page.getByRole('group', { name: 'Tono de los comentarios' });
    const angry = tones.getByRole('button', { name: 'Tono enfadado' });
    const normal = tones.getByRole('button', { name: 'Tono normal' });

    await angry.click();
    await expect(page).toHaveURL(/\/insights/);
    await expect(angry).toHaveAttribute('aria-pressed', 'true');
    await expect(angry).toHaveText('\u{1F92C}');
    await expect(normal).toHaveAttribute('aria-pressed', 'false');

    await normal.click();
    await expect(normal).toHaveAttribute('aria-pressed', 'true');
    await expect(angry).toHaveAttribute('aria-pressed', 'false');
    expect(consoleErrors).toEqual([]);
  });
});

// Plain test: a 404 page legitimately logs "Failed to load resource" in the console.
plainTest.describe('demo headers and errors', () => {
  plainTest('the main document carries the security headers', async ({ page }) => {
    const response = await page.goto('/dashboard');
    expect(response?.status()).toBe(200);
    const headers = response!.headers();
    expect(headers['content-security-policy']).toContain("default-src 'self'");
    expect(headers['content-security-policy']).toContain("script-src 'self'");
    expect(headers['x-content-type-options']).toBe('nosniff');
  });

  plainTest('an unknown path returns the localized not-found page', async ({ page }) => {
    const response = await page.goto('/no-such-page');
    expect(response?.status()).toBe(404);
    await expect(page.getByRole('heading', { name: 'Página no encontrada', level: 1 })).toBeVisible();
    // The line follows the comment tone (#96); a fresh context has no tone cookie, so it is the normal one.
    await expect(page.getByText('Esta página no figura en tus movimientos. Ni en los de nadie.')).toBeVisible();
    await expect(page.getByRole('link', { name: 'Volver al panel' })).toBeVisible();
  });
});
