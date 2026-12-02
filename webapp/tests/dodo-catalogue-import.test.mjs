import { test } from 'node:test';
import assert from 'node:assert/strict';
import { importedPricePatch } from '../src/lib/dodo/importCatalogue.ts';
import { readDodoCataloguePrice } from '../functions/lib/dodoCataloguePrice.mjs';

test('catalogue prices decode using the currency denomination and documented response shapes', () => {
  const yen = readDodoCataloguePrice({ price: 1500, currency: 'JPY' });
  assert.deepEqual(yen, { amount: 1500, currency: 'JPY' });
  assert.deepEqual(importedPricePatch('jp', { pro: yen }, 'JPY'), {
    currency_code: 'JPY', pro_lifetime: { current: 1500 },
  });
  assert.deepEqual(readDodoCataloguePrice({ price: 123456, currency: 'INR' }), { amount: 1234.56, currency: 'INR' });
  assert.deepEqual(readDodoCataloguePrice({ price: 1234, currency: 'USD' }), { amount: 12.34, currency: 'USD' });
  assert.deepEqual(readDodoCataloguePrice({ price_detail: { price: 1234, currency: 'KWD' } }), { amount: 1.234, currency: 'KWD' });
  assert.deepEqual(readDodoCataloguePrice({ price: { amount: 0, currency: 'usd' } }), { amount: 0, currency: 'USD' });
  assert.equal(readDodoCataloguePrice({ price: 100 }), null);
  assert.equal(readDodoCataloguePrice({ price: 100, currency: 'ABC' }), null);
  assert.equal(readDodoCataloguePrice({ price: -100, currency: 'USD' }), null);
  assert.equal(readDodoCataloguePrice({ price: 1.5, currency: 'JPY' }), null);
});

test('catalogue import targets nested prices in the saved region currency', () => {
  const patch = importedPricePatch('in', {
    recovery_pass: { amount: 149, currency: 'INR' },
    pro: { amount: 999, currency: 'inr' },
    super: { amount: 20, currency: 'USD' },
  }, 'INR');
  assert.deepEqual(patch, {
    currency_code: 'INR',
    recovery_pass: { current: 149 },
    pro_lifetime: { current: 999 },
  });
});

test('a converted provider price cannot overwrite the original regional amount', () => {
  assert.equal(importedPricePatch('jp', { recovery_pass: { amount: 4.99, currency: 'USD' } }, 'JPY'), null);
  assert.equal(importedPricePatch('cn', { pro: { amount: 29, currency: 'USD' } }, undefined), null);
  assert.equal(importedPricePatch('in', { super: { amount: -1, currency: 'INR' } }, 'INR'), null);
});
