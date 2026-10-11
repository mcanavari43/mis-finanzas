#!/usr/bin/env node
// Captures the landing-page tour screenshots from the PUBLIC DEMO (fictitious
// data only) and writes them as WebP under src/main/resources/static/landing/.
//
//   cd e2e && node scripts/capture-landing-screenshots.cjs
//
// Chromium only (the encoder is the browser's own canvas WebP encoder, so no
// image library is needed). The demo banner is hidden by a style injected here,
// so the images never say "demo". Never point this at a real instance: the host
// is fixed on purpose.
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('@playwright/test');

const DEMO = 'https://demo.finanzas.omnigestion.app';
const OUT = path.resolve(__dirname, '../../src/main/resources/static/landing');
const VIEWPORT = { width: 390, height: 844 };
const QUALITY = 0.8;
const MAX_BYTES = 150 * 1024;

// The previous month: fully seeded, and free of the rows the E2E suite adds today.
const now = new Date();
const previous = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() - 1, 1));
const PERIOD = previous.toISOString().slice(0, 7);

// The demo cannot read receipts (its /upload page says so), so the "scan" step shows
// the review form a scanned receipt opens, filled here with a fictitious receipt.
async function fillReceipt(page) {
  await page.fill('#amount', '23.45');
  await page.fill('#date', `${PERIOD}-14`);
  await page.fill('#concept', 'Mercado Central');
  await page.fill('#category', 'Supermercado');
  await page.evaluate(() => document.activeElement && document.activeElement.blur());
}

const PAGES = [
  { name: 'dashboard', path: `/dashboard?period=${PERIOD}`, ready: '#categoryChart', scroll: '#categoryChart' },
  { name: 'ledger', path: `/transactions?period=${PERIOD}` },
  { name: 'scan', path: '/transactions/new?type=EXPENSE', prepare: fillReceipt },
  { name: 'customize', path: '/customize' },
  { name: 'insights', path: `/insights?period=${PERIOD}` },
];
const SCHEMES = ['light', 'dark'];

const HIDE_DEMO = '.demo-banner { display: none !important; } *, *::before, *::after { animation: none !important; transition: none !important; }';

async function toWebp(page, png) {
  const dataUrl = await page.evaluate(async ({ base64, quality }) => {
    const image = new Image();
    image.src = `data:image/png;base64,${base64}`;
    await image.decode();
    const canvas = document.createElement('canvas');
    canvas.width = image.naturalWidth;
    canvas.height = image.naturalHeight;
    canvas.getContext('2d').drawImage(image, 0, 0);
    return canvas.toDataURL('image/webp', quality);
  }, { base64: png.toString('base64'), quality: QUALITY });
  if (!dataUrl.startsWith('data:image/webp;base64,')) {
    throw new Error('This Chromium cannot encode WebP');
  }
  return Buffer.from(dataUrl.slice('data:image/webp;base64,'.length), 'base64');
}

(async () => {
  fs.mkdirSync(OUT, { recursive: true });
  const browser = await chromium.launch();
  try {
    for (const scheme of SCHEMES) {
      const context = await browser.newContext({
        viewport: VIEWPORT,
        deviceScaleFactor: 2,
        isMobile: true,
        hasTouch: true,
        colorScheme: scheme,
        locale: 'es-ES',
        // The app's CSP forbids inline styles; the injected banner rule needs this, here only.
        bypassCSP: true,
      });
      const page = await context.newPage();
      for (const target of PAGES) {
        const url = new URL(target.path, DEMO);
        if (url.origin !== DEMO) throw new Error(`Refusing to capture ${url}`);
        await page.goto(url.href, { waitUntil: 'networkidle' });
        if (new URL(page.url()).origin !== DEMO) throw new Error(`Left the demo: ${page.url()}`);
        await page.addStyleTag({ content: HIDE_DEMO });
        if (target.ready) await page.waitForSelector(target.ready, { state: 'visible' });
        // Leftovers of the E2E suite (rows and categories named "E2E ...") stay out of the picture.
        await page.evaluate(() => {
          document.querySelectorAll('option').forEach((o) => { if (/^E2E/.test(o.textContent.trim())) o.remove(); });
        });
        if (target.prepare) await target.prepare(page);
        if (target.scroll) {
          await page.evaluate((selector) => document.querySelector(selector).scrollIntoView({ block: 'center' }), target.scroll);
        }
        await page.waitForTimeout(800); // chart and fonts settle
        const png = await page.screenshot({ type: 'png' });
        const webp = await toWebp(page, png);
        const file = path.join(OUT, `${target.name}-${scheme}.webp`);
        fs.writeFileSync(file, webp);
        const kb = (webp.length / 1024).toFixed(1);
        console.log(`${path.basename(file)}  ${kb} KB${webp.length > MAX_BYTES ? '  (over 150 KB!)' : ''}`);
      }
      await context.close();
    }
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
