import { test } from 'node:test';
import assert from 'node:assert/strict';
import { calculateUpgradeBasisPoints, reserveUpgradeAttempt } from '../functions/lib/upgradeDiscount.js';
import { requireEnabledCheckout } from '../functions/lib/checkoutAvailability.js';
import { stripeCheckoutOptions } from '../functions/lib/stripeCheckout.js';

test('Stripe options use the verified account, an approved price, and a fixed return page', () => {
  const account = { uid: 'buyer', email: 'buyer@example.test', email_verified: true };
  const prices = 'price_Other, price_Chosen';
  const options = stripeCheckoutOptions(account, 'price_Chosen', prices);
  assert.equal(options.client_reference_id, 'buyer');
  assert.equal(options.customer_email, 'buyer@example.test');
  assert.deepEqual(options.metadata, { userId: 'buyer', priceId: 'price_Chosen' });
  assert.deepEqual(options.line_items, [{ price: 'price_Chosen', quantity: 1 }]);
  assert.equal(options.success_url, 'https://takeoutfix.pages.dev/profile');
  assert.equal(options.cancel_url, options.success_url);
  assert.equal(stripeCheckoutOptions({ ...account, email_verified: false }, 'price_Chosen', prices).customer_email, undefined);
  assert.equal(stripeCheckoutOptions(account, 'price_Unexpected', prices), null);
  assert.equal(stripeCheckoutOptions(account, 'price_Chosen', undefined), null);
  assert.equal(stripeCheckoutOptions(account, ['price_Chosen'], prices), null);
});

test('checkout requires an explicit enabled setting and closes on a settings read failure', async () => {
  const response = {
    statusCode: 200,
    status(code) { this.statusCode = code; return this; },
    json(body) { this.body = body; return this; },
  };
  const db = {
    collection(name) {
      assert.equal(name, 'settings');
      return {
        doc(id) {
          assert.equal(id, 'global');
          return { get: async () => ({ data: () => current }) };
        },
      };
    },
  };
  let current = { enablePricingAndPayments: true };
  assert.equal(await requireEnabledCheckout(db, response), true);
  assert.equal(response.statusCode, 200);
  for (current of [undefined, {}, { enablePricingAndPayments: false }, { enablePricingAndPayments: 'true' }]) {
    assert.equal(await requireEnabledCheckout(db, response), false);
    assert.equal(response.statusCode, 403);
  }
  db.collection = () => ({ doc: () => ({ get: async () => { throw new Error('internal failure'); } }) });
  assert.equal(await requireEnabledCheckout(db, response), false);
  assert.equal(response.statusCode, 503);
  assert.deepEqual(response.body, { error: 'Checkout is temporarily unavailable.' });
});

test('calculates upgrade credit using matching two-decimal currencies', () => {
  assert.equal(calculateUpgradeBasisPoints(2900, 'USD', 49, 'USD'), 5918);
  assert.equal(calculateUpgradeBasisPoints(79900, 'INR', 1499, 'INR'), 5330);
  assert.equal(calculateUpgradeBasisPoints(5000, 'USD', 49, 'USD'), 9990);
  assert.equal(calculateUpgradeBasisPoints(2900, 'USD', 49, 'EUR'), null);
  assert.equal(calculateUpgradeBasisPoints(2900, 'JPY', 49, 'JPY'), null);
  assert.equal(calculateUpgradeBasisPoints(Infinity, 'USD', 49, 'USD'), null);
  assert.equal(calculateUpgradeBasisPoints(2900, 'USD', 0, 'USD'), null);
});

test('upgrade requests share a cooldown per account and can retry after it expires', async () => {
  const records = new Map();
  const db = {
    collection(name) {
      assert.equal(name, 'checkoutUpgradeLimits');
      return { doc: (uid) => uid };
    },
    runTransaction: (run) => run({
      get: async (uid) => ({ data: () => records.get(uid) }),
      set: (uid, record) => records.set(uid, record)
    })
  };

  assert.equal(await reserveUpgradeAttempt(db, 'first', () => 100_000), 0);
  assert.equal(await reserveUpgradeAttempt(db, 'first', () => 100_000), 10);
  assert.equal(await reserveUpgradeAttempt(db, 'second', () => 100_000), 0);
  assert.equal(await reserveUpgradeAttempt(db, 'first', () => 109_999), 1);
  assert.equal(await reserveUpgradeAttempt(db, 'first', () => 110_000), 0);
  assert.deepEqual(records.get('first'), { nextAllowedAt: 120_000 });
});
