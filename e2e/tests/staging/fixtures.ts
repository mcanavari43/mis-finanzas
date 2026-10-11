import { randomBytes } from 'node:crypto';
import { type BrowserContext, type Locator, type Page, type TestInfo } from '@playwright/test';
import { test as guarded, expect, watchConsole } from '../console-guard';

/*
 * Shared pieces of the staging suite. Staging runs the `prod` profile: every page
 * needs a session, so tests sign in through the app's own login form.
 *
 * Credentials: the E2E account (staging's first admin) comes from E2E_EMAIL and
 * E2E_PASSWORD, GitHub secrets that are never printed. Secrets are typed with
 * fillSecret(), not locator.fill(): fill() puts its value into the step title of
 * reports, and the staging run must not carry a password into any artifact.
 * playwright.config.ts also records no trace, screenshot or video off the demo.
 */

export type Credentials = { email: string; password: string };

export function adminCredentials(): Credentials {
  const email = process.env.E2E_EMAIL;
  const password = process.env.E2E_PASSWORD;
  if (!email || !password) {
    throw new Error('Set E2E_EMAIL and E2E_PASSWORD to the staging E2E account (never commit them)');
  }
  return { email, password };
}

/**
 * A tag unique to this run, attempt, project and retry, so reruns and the two
 * browser projects never collide on the same data (concepts, emails).
 */
export function runTag(info: TestInfo): string {
  const run = process.env.GITHUB_RUN_ID ?? `local${Date.now()}`;
  const attempt = process.env.GITHUB_RUN_ATTEMPT ?? '1';
  const project = info.project.name.replace(/[^a-z0-9]/gi, '').toLowerCase();
  return `${run}-${attempt}-${project}-r${info.retry}`;
}

/** A password the app's policy accepts (12-64 characters, not common, not the email). */
export function throwawayPassword(): string {
  return `E2e!${randomBytes(12).toString('hex')}`;
}

/** Today in the app's time zone, so a new expense lands in the period the pages show. */
export function todayInMadrid(): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Europe/Madrid' }).format(new Date());
}

/** Types a secret into an input without it appearing in any step title or log. */
export async function fillSecret(input: Locator, value: string): Promise<void> {
  await input.evaluate((el, v) => {
    (el as HTMLInputElement).value = v;
  }, value);
}

export async function signIn(page: Page, { email, password }: Credentials): Promise<void> {
  await page.goto('/login');
  await fillSecret(page.getByLabel('Correo electrónico'), email);
  await fillSecret(page.getByLabel('Contraseña', { exact: true }), password);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await expect(page).toHaveURL(/\/dashboard/);
}

/** Adds an expense of 1.23 with a new category typed on demand and waits for it in the ledger. */
export async function addExpense(page: Page, concept: string): Promise<Locator> {
  await page.goto('/transactions/new?type=EXPENSE');
  await page.getByLabel('Importe').fill('1.23');
  await page.getByLabel('Fecha').fill(todayInMadrid());
  await page.getByLabel('Concepto/comercio').fill(concept);
  await page.getByLabel('Categoría', { exact: true }).selectOption({ label: '+ Nueva categoría…' });
  await page.getByLabel('O crea una categoría nueva').fill('E2E');
  await page.getByRole('button', { name: 'Guardar' }).click();

  await expect(page).toHaveURL(/\/transactions(\?|$)/);
  const item = page.getByRole('listitem').filter({ hasText: concept });
  await expect(item).toBeVisible();
  return item;
}

/** Deletes the expense with this concept from the current month's ledger. */
export async function deleteExpense(page: Page, concept: string): Promise<void> {
  await page.goto('/transactions');
  const item = page.getByRole('listitem').filter({ hasText: concept });
  await expect(item).toBeVisible();
  // The delete form asks window.confirm() first; Playwright dismisses dialogs by default.
  page.once('dialog', (dialog) => dialog.accept());
  await item.getByRole('button', { name: 'Eliminar' }).click();
  await expect(page.getByRole('listitem').filter({ hasText: concept })).toHaveCount(0);
}

type StagingFixtures = {
  /** A second, empty browser context with the project's device settings. */
  isolatedContext: BrowserContext;
};

export const test = guarded.extend<StagingFixtures>({
  isolatedContext: async (
    { browser, baseURL, locale, viewport, userAgent, deviceScaleFactor, isMobile, hasTouch, consoleErrors },
    use,
  ) => {
    const context = await browser.newContext({
      baseURL,
      locale,
      viewport,
      userAgent,
      deviceScaleFactor,
      isMobile,
      hasTouch,
    });
    // Pages of this context report into the same guard as the main page.
    context.on('page', (page) => watchConsole(page, consoleErrors));
    await use(context);
    await context.close();
  },
});

export { expect };
