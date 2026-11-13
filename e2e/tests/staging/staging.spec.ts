import type { Page } from '@playwright/test';
import {
  test,
  expect,
  adminCredentials,
  userCredentials,
  addExpense,
  deleteExpense,
  fillSecret,
  runTag,
  signIn,
  throwawayPassword,
  todayInMadrid,
} from './fixtures';

// Staging (https://staging.finanzas.omnigestion.app) runs the production profile
// on its own PostgreSQL with test data only. Every test cleans up what it creates
// where the app allows it, and names its data with runTag() so reruns never collide.
//
// Selectors use roles and labels from messages_es.properties (locale pinned to es-ES).

// An ADMIN account is admin-only, so the finance tests sign in as a normal user and the admin tests as the admin.
test.describe('staging: signed in as the E2E user', () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page, userCredentials(), '/dashboard');
  });

  test('the dashboard renders the category chart with real colours', async ({ page }) => {
    // The chart only exists for a period with expenses, so make sure there is one.
    const concept = `E2E chart ${runTag(test.info())}`;
    await addExpense(page, concept);
    try {
      await page.goto('/dashboard');
      // The dashboard's h1 is visually hidden (screen readers only).
      await expect(page.getByRole('heading', { name: 'Panel', level: 1 })).toBeAttached();
      const chart = page.getByRole('img', { name: 'Gastos por categoría' });
      await expect(chart).toBeVisible();

      // Chart.js (vendored, CSP script-src 'self') attached a chart whose slices
      // got colours from the CSS palette: an empty or missing CSS variable would
      // leave them blank and the doughnut would render black or not at all.
      await page.waitForFunction(() => {
        const w = window as unknown as { Chart?: { getChart(el: Element | null): unknown } };
        return !!w.Chart && !!w.Chart.getChart(document.getElementById('categoryChart'));
      });
      const colours = await page.evaluate(() => {
        type ChartLike = { data: { datasets: { backgroundColor: unknown }[] } };
        const w = window as unknown as { Chart: { getChart(el: Element | null): ChartLike } };
        const background = w.Chart.getChart(document.getElementById('categoryChart')).data.datasets[0].backgroundColor;
        return Array.isArray(background) ? background : [background];
      });
      expect(colours.length).toBeGreaterThan(0);
      for (const colour of colours) {
        expect(typeof colour, `colour ${String(colour)}`).toBe('string');
        const value = String(colour).trim().toLowerCase();
        expect(value).not.toBe('');
        expect(['#000', '#000000', 'black', 'rgb(0, 0, 0)', 'rgb(0,0,0)']).not.toContain(value);
      }

      const box = await chart.boundingBox();
      expect(box?.width ?? 0).toBeGreaterThan(0);
      expect(box?.height ?? 0).toBeGreaterThan(0);
    } finally {
      await deleteExpense(page, concept);
    }
  });

  test('an expense appears in the ledger and can be deleted', async ({ page }) => {
    const concept = `E2E ${runTag(test.info())}`;
    const item = await addExpense(page, concept);
    await expect(page.getByRole('heading', { name: 'Movimientos', level: 1 })).toBeVisible();
    await expect(item).toContainText(/1[.,]23/);

    await deleteExpense(page, concept);
  });

  test('a 7-digit ARS total stays inside its own box on the dashboard and the ledger', async ({ page }) => {
    // Issue #145: on a 375px phone a long ARS amount spilled out of its column and
    // was drawn on top of the expense total.
    const concept = `E2E ARS ${runTag(test.info())}`;
    const income = page.getByRole('listitem').filter({ hasText: concept });
    await page.goto('/transactions/new?type=INCOME');
    await page.getByLabel('Importe').fill('3000000');
    await page.getByLabel('Moneda').fill('ARS');
    await page.getByLabel('Fecha').fill(todayInMadrid());
    await page.getByLabel('Descripción').fill(concept);
    await page.getByLabel('Categoría', { exact: true }).selectOption({ label: '+ Nueva categoría…' });
    await page.getByLabel('O creá una categoría nueva').fill('E2E');
    await page.getByRole('button', { name: 'Guardar' }).click();
    await expect(income).toBeVisible();

    // Other ARS data in the period adds to the total: assert only that it is in the millions.
    const millions = /\d\.\d{3}\.\d{3},\d{2}/;
    try {
      for (const width of [375, page.viewportSize()?.width ?? 1280]) {
        await page.setViewportSize({ width, height: 812 });

        await page.goto('/dashboard?currency=ARS');
        await expect(page.locator('.stat-income .stat-value')).toContainText(millions);
        expect(await overflowingAmounts(page, '.summary .stat', '.stat-value'), `dashboard at ${width}px`).toEqual([]);

        await page.goto('/transactions');
        await expect(page.locator('.summary-row').filter({ hasText: 'ARS' })).toContainText(millions);
        expect(await overflowingAmounts(page, '.summary-row .summary-item', '.amount'), `ledger at ${width}px`).toEqual([]);
      }
    } finally {
      // Clean up only what exists, so a failed save keeps its own error.
      await page.goto('/transactions');
      if ((await income.count()) > 0) await deleteExpense(page, concept);
    }
  });

  test('the settings page loads (no key is saved)', async ({ page }) => {
    await page.goto('/settings');
    await expect(page.getByRole('heading', { name: 'Ajustes', level: 1 })).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Lectura de recibos con IA' })).toBeVisible();
    await expect(page.getByLabel('Proveedor')).toBeVisible();
    await expect(page.getByLabel('Clave de API')).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Contraseña', exact: true })).toBeVisible();
  });

  test('the + of the tab bar opens a menu that reaches a new expense', async ({ page }) => {
    await page.goto('/dashboard');
    const bar = page.getByRole('navigation', { name: 'Navegación principal' });
    const plus = bar.locator('summary');
    const expense = bar.getByRole('link', { name: 'Gasto', exact: true });

    await expect(plus).toHaveAccessibleName('Añadir: escanear un ticket, un gasto o un ingreso');
    await expect(expense).toBeHidden();
    await plus.click();
    await expect(bar.getByRole('link', { name: 'Escanear ticket' })).toBeVisible();
    await expect(bar.getByRole('link', { name: 'Ingreso', exact: true })).toBeVisible();
    await expect(expense).toBeVisible();
    const box = await expense.boundingBox();
    expect(box?.height ?? 0, 'menu items are at least 44px tall').toBeGreaterThanOrEqual(44);

    await expense.click();
    await expect(page).toHaveURL(/\/transactions\/new\?type=EXPENSE$/);
    await expect(page.getByRole('heading', { name: 'Nuevo movimiento', level: 1 })).toBeVisible();
    await expect(bar.getByRole('link', { name: 'Gasto', exact: true })).toBeHidden();
  });

  test('Customize lists the categories and saves a budget in one submit', async ({ page }) => {
    await page.goto('/dashboard');
    await page.getByRole('navigation', { name: 'Navegación principal' })
      .getByRole('link', { name: 'Personalizar' }).click();
    await expect(page).toHaveURL(/\/customize$/);
    await expect(page.getByRole('heading', { name: 'Personalizar', level: 1 })).toBeVisible();
    await expect(page.getByRole('heading', { name: '+ Nueva categoría' })).toBeVisible();

    // Without ?currency the page opens in the account's default currency, which can be changed in Settings.
    await page.goto('/customize?currency=EUR');

    // Accounts get the default categories at sign-in, so there is at least one row.
    const budget = page.getByRole('main').getByRole('listitem').first().getByLabel('Presupuesto mensual (EUR)');
    const original = await budget.inputValue();
    const save = page.getByRole('button', { name: 'Guardar presupuestos' });
    const saved = page.getByRole('status').filter({ hasText: 'Presupuestos en EUR guardados.' });
    try {
      await budget.fill('12.34');
      await save.click();
      await expect(saved).toBeVisible();
      await expect(page.getByRole('main').getByRole('listitem').first().getByLabel('Presupuesto mensual (EUR)')).toHaveValue('12.34');
    } finally {
      // Put back what was there; an empty value means no budget.
      await page.goto('/customize?currency=EUR');
      await page.getByRole('main').getByRole('listitem').first().getByLabel('Presupuesto mensual (EUR)').fill(original);
      await save.click();
      await expect(saved).toBeVisible();
    }

    // The old pages now lead here.
    for (const old of ['/budgets', '/categories']) {
      const response = await page.request.get(old, { maxRedirects: 0 });
      expect(response.status(), old).toBe(302);
      expect(new URL(response.headers()['location'], page.url()).pathname, old).toBe('/customize');
    }
  });
});

test.describe('staging: signed in as the E2E admin', () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page, adminCredentials(), '/admin');
  });

  test('an admin account is admin-only: it lands on /admin and the finance app sends it back', async ({ page }) => {
    await expect(page.getByRole('heading', { name: 'Administración', level: 1 })).toBeVisible();

    await page.goto('/dashboard');
    await expect(page).toHaveURL(/\/admin$/);
    await expect(page.getByRole('navigation', { name: 'Navegación principal' })).toHaveCount(0);

    // Settings stay open for the password, but the receipt-reading key is a finance setting.
    await page.goto('/settings');
    await expect(page.getByRole('heading', { name: 'Ajustes', level: 1 })).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Contraseña', exact: true })).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Lectura de recibos con IA' })).toHaveCount(0);
  });

  test('an invited person registers, signs in and out, and the admin disables them', async ({
    page,
    isolatedContext,
  }) => {
    const tag = runTag(test.info());
    const invitee = { email: `e2e+${tag}@example.test`, password: throwawayPassword() };

    // 1. The admin creates an invitation; the link is shown once.
    await page.goto('/admin/invitations');
    await page.getByLabel('Nota privada (opcional)').fill(`E2E ${tag}`);
    await page.getByRole('button', { name: 'Crear invitación' }).click();
    const link = await page.getByLabel('Enlace', { exact: true }).inputValue();
    expect(link).toMatch(/\/register\?token=/);
    // Open it relative to the instance under test, whatever host the link was built with.
    const invitation = new URL(link);

    // 2. A fresh browser context (no admin session) registers with the link.
    const guest = await isolatedContext.newPage();
    await guest.goto(invitation.pathname + invitation.search);
    await expect(guest.getByRole('heading', { name: 'Crear cuenta', level: 1 })).toBeVisible();
    await guest.getByLabel('Correo electrónico').fill(invitee.email);
    await fillSecret(guest.getByLabel('Contraseña', { exact: true }), invitee.password);
    await fillSecret(guest.getByLabel('Repetí la contraseña'), invitee.password);
    await guest.getByRole('button', { name: 'Crear cuenta' }).click();
    await expect(guest).toHaveURL(/\/login\?registered/);
    await expect(guest.getByRole('status').filter({ hasText: 'Cuenta creada' })).toBeVisible();

    // 3. The new person signs in (no admin entry for them) and signs out.
    await signIn(guest, invitee, '/dashboard');
    await expect(guest.getByRole('link', { name: 'Administración' })).toHaveCount(0);
    await guest.getByRole('button', { name: 'Salir' }).click();
    await expect(guest).toHaveURL(/\/login\?logout/);
    await expect(guest.getByRole('status').filter({ hasText: 'Cerraste la sesión' })).toBeVisible();

    // 4. The admin disables the account (there is no delete), so staging stays tidy.
    // The table row links to the account's detail panel, a region named after the email.
    await page.goto('/admin/users');
    await page.getByRole('link', { name: invitee.email }).click();
    const account = page.getByRole('region', { name: invitee.email });
    await expect(account).toContainText('Activa');
    page.once('dialog', (dialog) => dialog.accept());
    await account.getByRole('button', { name: 'Desactivar' }).click();
    await expect(page.getByRole('status').filter({ hasText: 'Cuenta desactivada' })).toBeVisible();
    await expect(page.getByRole('region', { name: invitee.email })).toContainText('Desactivada');
    // Back on the list (a phone shows the detail alone), the row carries the new state too.
    await page.goto('/admin/users?filter=disabled');
    await expect(page.getByRole('main').locator('tr').filter({ hasText: invitee.email })).toContainText('Desactivada');
  });

  test('a visitor sends the "Quiero usarla" form and the admin sees and deletes it', async ({
    page,
    isolatedContext,
  }) => {
    // The app keeps 5 requests per hour per address: one browser project is enough.
    test.skip(test.info().project.name !== 'desktop-chromium', 'runs in one project to stay under the hourly limit');
    const name = `E2E ${runTag(test.info())}`;
    // A row of the requests table (its link opens ?selected=<id>) and, once chosen, the request's detail panel.
    const row = page.getByRole('main').getByRole('row').filter({ hasText: name });
    const detail = page.getByRole('region', { name });

    try {
      // 1. An anonymous visitor reaches the form from the landing page.
      const visitor = await isolatedContext.newPage();
      await visitor.goto('/');
      await visitor.getByRole('link', { name: 'Quiero usarla' }).click();
      await expect(visitor).toHaveURL(/\/contacto$/);
      await expect(visitor.getByRole('heading', { name: '¡Gracias por el interés!', level: 1 })).toBeVisible();

      await visitor.getByLabel('¿Cómo te llamás?').fill(name);
      await visitor.getByRole('radio', { name: 'Email' }).check();
      await visitor.getByLabel('Tu email').fill('e2e@example.test');
      await visitor.getByRole('checkbox', { name: 'Otra app' }).check();
      await visitor.getByLabel('¿Cuál?').fill('E2E app');
      await visitor.getByLabel('¿Qué te gustaría que esta app haga por vos?').fill('Que el E2E pase.');
      // Submissions faster than the minimum fill time (3 s) are treated as bots and silently dropped.
      await visitor.waitForTimeout(3_500);
      await visitor.getByRole('button', { name: 'Enviar' }).click();

      await expect(visitor).toHaveURL(/\/contacto\?sent$/);
      await expect(visitor.getByRole('status')).toHaveText('¡Gracias! Te escribo pronto, de persona a persona.');

      // 2. The admin finds it under Solicitudes (Sin responder), unanswered, opens it and marks it as answered.
      await page.goto('/admin/requests');
      await expect(page.getByRole('heading', { name: 'Administración', level: 1 })).toBeVisible();
      await expect(row).toContainText('Sin responder');
      await expect(row).toContainText('Que el E2E pase.');
      await row.getByRole('link').click();
      await expect(page).toHaveURL(/\/admin\/requests\?selected=\d+$/);
      await expect(detail).toContainText('E2E app');
      await expect(detail).toContainText('Que el E2E pase.');
      await detail.getByRole('button', { name: 'Marcar como respondida' }).click();
      await expect(page.getByRole('status').filter({ hasText: 'Solicitud marcada como respondida.' })).toBeVisible();
      await expect(detail).toContainText('Respondida');
      // Answered requests leave Sin responder and stay under Todas.
      await expect(row).toHaveCount(0);
      await page.goto('/admin/requests?filter=all');
      await expect(row).toHaveCount(1);
    } finally {
      // 3. Leave nothing behind: delete it (the form asks window.confirm() first).
      await page.goto('/admin/requests?filter=all');
      if ((await row.count()) > 0) {
        await row.getByRole('link').click();
        page.once('dialog', (dialog) => dialog.accept());
        await detail.getByRole('button', { name: 'Borrar' }).click();
        await expect(page.getByRole('status').filter({ hasText: 'Solicitud borrada.' })).toBeVisible();
      }
      await expect(row).toHaveCount(0);
    }
  });
});

test.describe('staging: anonymous', () => {
  test('repeated wrong passwords end in the lockout message', async ({ page }) => {
    // A throwaway address that has no account: the E2E account itself must never
    // be locked out. The app answers unknown and known emails the same way.
    const email = `e2e-lockout+${runTag(test.info())}@example.test`;
    const locked = page.getByRole('alert').filter({ hasText: 'Demasiados intentos' });

    // 5 failures per email and address within 15 minutes (LoginThrottleFilter).
    for (let attempt = 1; attempt <= 6 && !(await locked.isVisible()); attempt++) {
      await page.goto('/login');
      await page.getByLabel('Correo electrónico').fill(email);
      await fillSecret(page.getByLabel('Contraseña', { exact: true }), throwawayPassword());
      await page.getByRole('button', { name: 'Entrar' }).click();
      await expect(page).toHaveURL(/\/login\?(error|locked)/);
    }
    await expect(page).toHaveURL(/\/login\?locked/);
    await expect(locked).toBeVisible();
  });

  test('each security header is sent exactly once', async ({ request }) => {
    // The API client sees the raw response headers, duplicates included, the same
    // way in every project (a browser engine may merge repeated headers).
    const response = await request.get('/login', { maxRedirects: 0 });
    expect(response.status()).toBe(200);
    const headers = response.headersArray().map((h) => ({ name: h.name.toLowerCase(), value: h.value }));
    const values = (name: string) => headers.filter((h) => h.name === name).map((h) => h.value);

    for (const name of [
      'strict-transport-security',
      'content-security-policy',
      'x-content-type-options',
      'x-frame-options',
      'referrer-policy',
      'permissions-policy',
      'x-robots-tag',
    ]) {
      expect(values(name), `${name} sent exactly once`).toHaveLength(1);
    }
    expect(values('strict-transport-security')[0]).not.toMatch(/includeSubDomains|preload/i);
    expect(values('content-security-policy')[0]).toContain("default-src 'self'");
    expect(values('x-content-type-options')[0]).toBe('nosniff');
    expect(values('x-robots-tag')[0]).toContain('noindex');
  });
});

/**
 * Describes every amount whose rendered text reaches outside its box, plus a page that
 * scrolls sideways. The text itself is measured (a Range), not the element: a nowrap
 * amount keeps its element's width while the glyphs paint past it.
 */
async function overflowingAmounts(page: Page, boxSelector: string, amountSelector: string): Promise<string[]> {
  return page.evaluate(
    ({ boxSelector, amountSelector }) => {
      const problems: string[] = [];
      const root = document.documentElement;
      if (root.scrollWidth > root.clientWidth) {
        problems.push(`page scrolls sideways: ${root.scrollWidth}px > ${root.clientWidth}px`);
      }
      for (const box of document.querySelectorAll(boxSelector)) {
        const amount = box.querySelector(amountSelector);
        if (!amount) continue;
        const range = document.createRange();
        range.selectNodeContents(amount);
        const text = range.getBoundingClientRect();
        const bounds = box.getBoundingClientRect();
        // Half a pixel of tolerance for sub-pixel rounding.
        if (text.left < bounds.left - 0.5 || text.right > bounds.right + 0.5) {
          problems.push(
            `"${amount.textContent?.replace(/\s+/g, ' ').trim()}" spans ${text.left.toFixed(1)}-${text.right.toFixed(1)}, ` +
              `its box ${bounds.left.toFixed(1)}-${bounds.right.toFixed(1)}`,
          );
        }
      }
      return problems;
    },
    { boxSelector, amountSelector },
  );
}
