import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createDecipheriv, createHmac, generateKeyPairSync, pbkdf2Sync, verify } from 'node:crypto';
import nodeCrypto from 'node:crypto';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import { DodoPayments } from 'dodopayments';
import { deriveKeyFromPassword, encrypt, decrypt, hexToBytes } from '../src/lib/crypto.ts';
import { readTextBody } from '../src/lib/api/apiResponse.ts';
import { getGoogleAuthToken } from '../src/lib/api/googleServiceAccount.ts';

test('Google’s token exchange receives a valid service-account assertion and rejects malformed responses', async t => {
  const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const email = 'fixture@test.invalid';
  const account = { client_email: email, private_key: privateKey.export({ type: 'pkcs8', format: 'pem' }).replaceAll('\n', '\\n') };
  const exchange = t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(url, 'https://oauth2.googleapis.com/token');
    assert.equal(options.method, 'POST');
    assert.equal(options.redirect, 'manual');
    assert.ok(options.signal instanceof AbortSignal);
    assert.equal(options.body.get('grant_type'), 'urn:ietf:params:oauth:grant-type:jwt-bearer');
    const [header, claims, signature] = options.body.get('assertion').split('.');
    assert.equal(JSON.parse(Buffer.from(header, 'base64url')).alg, 'RS256');
    assert.ok(verify('sha256', Buffer.from(`${header}.${claims}`), publicKey, Buffer.from(signature, 'base64url')));
    const payload = JSON.parse(Buffer.from(claims, 'base64url'));
    assert.equal(payload.iss, email);
    assert.equal(payload.aud, url);
    assert.equal(payload.scope, 'https://www.googleapis.com/auth/datastore');
    assert.equal(payload.exp - payload.iat, 3600);
    return Response.json({ access_token: 'fixture-access-token' });
  });
  await assert.rejects(getGoogleAuthToken({}), /service account is incomplete/);
  assert.equal(exchange.mock.callCount(), 0);
  assert.equal(await getGoogleAuthToken(account), 'fixture-access-token');
  exchange.mock.mockImplementation(async () => new Response(null, { status: 302, headers: { Location: 'https://other.example/token' } }));
  await assert.rejects(getGoogleAuthToken(account), /HTTP 302/);
  exchange.mock.mockImplementation(async () => Response.json({}));
  await assert.rejects(getGoogleAuthToken(account), /no access token/);
});

test('encrypted values can be decrypted with a key derived from the original salt bytes', async () => {
  const backing = new Uint8Array(20);
  for (let i = 0; i < backing.length; i++) backing[i] = i;
  const salt = backing.subarray(2, 18);
  const { key, salt: savedSalt } = await deriveKeyFromPassword('example password', salt);
  assert.deepEqual(savedSalt, new Uint8Array(salt));

  const material = await crypto.subtle.importKey('raw', new TextEncoder().encode('example password'), 'PBKDF2', false, ['deriveKey']);
  const originalKey = await crypto.subtle.deriveKey(
    { name: 'PBKDF2', salt: new Uint8Array(salt), iterations: 100000, hash: 'SHA-256' },
    material, { name: 'AES-GCM', length: 256 }, false, ['decrypt'],
  );
  const encrypted = await encrypt('example secret', key);
  assert.match(encrypted, /^enc:v1:/);
  assert.equal(await decrypt(encrypted, originalKey), 'example secret');
  assert.throws(() => hexToBytes('0g'), /Invalid hexadecimal/);
  assert.throws(() => hexToBytes('abc'), /Invalid hexadecimal/);
  await assert.rejects(decrypt('enc:v1:00', originalKey), /Invalid encrypted data/);
  await assert.rejects(decrypt('enc:v1:zz', originalKey), /Invalid hexadecimal/);
});

test('browser v1 encryption remains compatible with the server zero-salt format', async () => {
  const password = 'example master key';
  const { key } = await deriveKeyFromPassword(password, new Uint8Array(16));
  const encrypted = await encrypt('example secret', key);
  const combined = Buffer.from(encrypted.slice('enc:v1:'.length), 'hex');
  const serverKey = pbkdf2Sync(password, Buffer.alloc(16), 100000, 32, 'sha256');
  const decipher = createDecipheriv('aes-256-gcm', serverKey, combined.subarray(0, 12));
  decipher.setAuthTag(combined.subarray(-16));
  const plaintext = Buffer.concat([decipher.update(combined.subarray(12, -16)), decipher.final()]);
  assert.equal(plaintext.toString('utf8'), 'example secret');
});

function loadWebhook({ env = {}, fetchImpl = () => { throw new Error('Unexpected network request'); } } = {}) {
  const source = readFileSync(new URL('../src/pages/api/dodo-webhook.ts', import.meta.url), 'utf8');
  const code = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
  }).outputText;
  const exports = {};
  let getToken = () => { throw new Error('Unexpected token exchange'); };
  const dependencies = {
    'node:crypto': nodeCrypto,
    'cloudflare:workers': { env },
    dodopayments: { DodoPayments },
    '../../lib/api/apiResponse': { readTextBody },
    '../../lib/api/googleServiceAccount': { getGoogleAuthToken: (...args) => getToken(...args) },
  };
  runInNewContext(`${code.replaceAll('import.meta.env', '({})')}\nexports.decryptForTest = decryptFirestoreValue;`, {
    exports, AbortSignal, Buffer, console, RangeError, Response,
    fetch: fetchImpl,
    require: name => {
      assert.ok(Object.hasOwn(dependencies, name), `Unexpected webhook dependency: ${name}`);
      return dependencies[name];
    },
  });
  exports.setTokenForTest = fn => { getToken = fn; };
  return exports;
}

test('Dodo webhook decrypts browser values, including multibyte text', async () => {
  const exports = loadWebhook();
  const password = 'test master key';
  const { key } = await deriveKeyFromPassword(password, new Uint8Array(16));
  const encrypted = await encrypt('secret 🔑', key);
  assert.equal(exports.decryptForTest(encrypted, password), 'secret 🔑');
  assert.equal(exports.decryptForTest(encrypted, 'wrong key'), '');
});

test('Dodo webhook uses SDK signature verification for valid, forged and expired events', async () => {
  const rawSecret = Buffer.from('test-only-webhook-secret');
  const secret = `whsec_${rawSecret.toString('base64')}`;
  let tokenRequests = 0;
  let configRequests = 0;
  const webhook = loadWebhook({
    env: { DODO_WEBHOOK_KEY: secret, FIREBASE_SERVICE_ACCOUNT: '{}' },
    fetchImpl: async () => { configRequests++; return Response.json({ fields: {} }); },
  });
  webhook.setTokenForTest(async () => { tokenRequests++; return 'test-only-token'; });
  const body = JSON.stringify({ type: 'test.event', data: {} });
  const sign = (id, date) => `v1,${createHmac('sha256', rawSecret).update(`${id}.${Math.floor(date.getTime() / 1000)}.${body}`).digest('base64')}`;
  const request = (date, signature, requestBody = body) => new Request('https://example.invalid/', {
    method: 'POST', body: requestBody,
    headers: { 'webhook-id': 'test-id', 'webhook-timestamp': String(Math.floor(date.getTime() / 1000)), 'webhook-signature': signature },
  });
  const now = new Date();
  const valid = sign('test-id', now);
  assert.equal((await webhook.POST({ request: request(now, sign('other-id', now)) })).status, 401);
  assert.equal((await webhook.POST({ request: request(now, valid, '{') })).status, 401);
  const old = new Date(Date.now() - 10 * 60 * 1000);
  assert.equal((await webhook.POST({ request: request(old, sign('test-id', old)) })).status, 401);
  assert.equal(tokenRequests, 0);
  assert.equal(configRequests, 0);
  assert.equal((await webhook.POST({ request: request(now, valid) })).status, 200);
  assert.equal(tokenRequests, 1);
  assert.equal(configRequests, 1);
});

test('Dodo webhook verifies with an encrypted fallback key when no environment key is set', async () => {
  const rawSecret = Buffer.from('test-only-webhook-secret');
  const secret = `whsec_${rawSecret.toString('base64')}`;
  const password = 'test master key';
  const { key } = await deriveKeyFromPassword(password, new Uint8Array(16));
  const encrypted = await encrypt(secret, key);
  const reads = [];
  let tokenRequests = 0;
  const webhook = loadWebhook({
    env: { DODO_WEBHOOK_KEY: 'dodo-webhook-secret-placeholder', FIREBASE_SERVICE_ACCOUNT: '{}', ENCRYPTION_KEY: password },
    fetchImpl: async url => {
      const isSecure = String(url).endsWith('/settings/secure');
      reads.push(isSecure ? 'secure' : 'global');
      return Response.json({ fields: isSecure ? { dodo_webhook_key: { stringValue: encrypted } } : {} });
    },
  });
  webhook.setTokenForTest(async () => { tokenRequests++; return 'test-only-token'; });
  const body = JSON.stringify({ type: 'test.event', data: {} });
  const timestamp = String(Math.floor(Date.now() / 1000));
  const signature = `v1,${createHmac('sha256', rawSecret).update(`test-id.${timestamp}.${body}`).digest('base64')}`;
  const request = new Request('https://example.invalid/', { method: 'POST', body,
    headers: { 'webhook-id': 'test-id', 'webhook-timestamp': timestamp, 'webhook-signature': signature } });
  assert.equal((await webhook.POST({ request })).status, 200);
  assert.deepEqual(reads, ['secure', 'global']);
  reads.length = 0;
  const forged = new Request('https://example.invalid/', { method: 'POST', body,
    headers: { 'webhook-id': 'different-id', 'webhook-timestamp': timestamp, 'webhook-signature': signature } });
  assert.equal((await webhook.POST({ request: forged })).status, 401);
  assert.deepEqual(reads, ['secure']);
  reads.length = 0;
  const stale = new Request('https://example.invalid/', { method: 'POST', body,
    headers: { 'webhook-id': 'test-id', 'webhook-timestamp': String(Number(timestamp) - 600), 'webhook-signature': signature } });
  assert.equal((await webhook.POST({ request: stale })).status, 401);
  assert.deepEqual(reads, []);
  assert.equal(tokenRequests, 2);
});

test('Dodo webhook rejects oversized bodies before attempting verification or fetching a key', async () => {
  const webhook = loadWebhook();
  const response = await webhook.POST({ request: new Request('https://example.invalid/', {
    method: 'POST', body: ' '.repeat(1024 * 1024 + 1),
    headers: { 'webhook-id': 'test', 'webhook-timestamp': String(Math.floor(Date.now() / 1000)), 'webhook-signature': 'test' },
  }) });
  assert.equal(response.status, 413);
});

test('Dodo webhook rejects missing signature headers before external calls', async () => {
  const webhook = loadWebhook();
  for (const headers of [{}, { 'webhook-id': 'test', 'webhook-signature': 'test' }]) {
    const response = await webhook.POST({ request: new Request('https://example.invalid/', {
      method: 'POST', headers, body: '{}',
    }) });
    assert.equal(response.status, 401);
  }
});

test('Dodo Worker commits the purchase and pass together and recognizes retries', async () => {
  const rawSecret = Buffer.from('test-only-webhook-secret');
  const secret = `whsec_${rawSecret.toString('base64')}`;
  const previousExpiry = Date.now() + 600_000;
  let storedPayment;
  const commits = [];
  const requests = [];
  const webhook = loadWebhook({
    env: { DODO_WEBHOOK_KEY: secret, DODO_WEBHOOK_ENVIRONMENT: 'live', FIREBASE_SERVICE_ACCOUNT: '{}' },
    fetchImpl: async (url, options) => {
      requests.push({ url, options });
      if (url.endsWith('/settings/global')) {
        return Response.json({ fields: {
          dodo_test_mode: { booleanValue: true },
          recoveryPassHours: { integerValue: '12' },
          dodo_products_live: { mapValue: { fields: {
            t3: { mapValue: { fields: { recovery_pass: { stringValue: 'product_fixture' } } } },
          } } },
        } });
      }
      if (url.endsWith('/transactions/pay_fixture')) {
        return storedPayment ? Response.json(storedPayment) : new Response(null, { status: 404 });
      }
      if (url.endsWith('/users/owner')) {
        return Response.json({ updateTime: '2026-11-26T00:00:00Z', fields: {
          expiresAt: { integerValue: String(previousExpiry) },
        } });
      }
      if (url.endsWith('documents:commit')) {
        const { writes } = JSON.parse(options.body);
        commits.push(writes);
        if (commits.length === 1) return new Response(null, { status: 409 });
        storedPayment = writes[0].update;
        return Response.json({});
      }
      if (url.endsWith('documents:runQuery')) return Response.json([]);
      if (url.endsWith('/purchase_logs')) throw new DOMException('Fixture timeout', 'TimeoutError');
      if (url.endsWith('/admin_activity')) return Response.json({});
      throw new Error('Unexpected Firestore fixture request');
    },
  });
  webhook.setTokenForTest(async () => 'test-only-token');
  const deliver = (userId = 'owner', type = 'payment.succeeded') => {
    const body = JSON.stringify({ type, data: {
      payment_id: 'pay_fixture',
      metadata: { userId, plan: 'recovery_pass' },
      product_cart: [{ product_id: 'product_fixture', quantity: 1 }],
    } });
    const timestamp = String(Math.floor(Date.now() / 1000));
    const signature = `v1,${createHmac('sha256', rawSecret).update(`test-id.${timestamp}.${body}`).digest('base64')}`;
    return webhook.POST({ request: new Request('https://example.invalid/', { method: 'POST', body,
      headers: { 'webhook-id': 'test-id', 'webhook-timestamp': timestamp, 'webhook-signature': signature },
    }) });
  };

  assert.equal((await deliver()).status, 503);
  assert.equal((await deliver()).status, 200);
  assert.equal((await deliver()).status, 200);
  assert.equal((await deliver('owner', 'payment.processing')).status, 200);
  assert.equal((await deliver('another')).status, 409);
  assert.equal(commits.length, 2);
  assert.equal(requests.filter(({ url }) => url.endsWith('/purchase_logs')).length, 1);
  assert.equal(requests.filter(({ url }) => url.endsWith('/admin_activity')).length, 1);
  for (const { options } of requests) {
    assert.equal(options.redirect, 'manual');
    assert.ok(options.signal instanceof AbortSignal);
  }
  const [payment, account] = commits[1];
  assert.equal(payment.update.fields.entitlementApplied.booleanValue, true);
  assert.deepEqual(payment.update.fields.verifiedPaymentEnvironment, { stringValue: 'live' });
  assert.deepEqual(payment.update.fields.amount, { nullValue: null });
  assert.deepEqual(payment.update.fields.currency, { nullValue: null });
  assert.deepEqual(payment.currentDocument, { exists: false });
  assert.deepEqual(account.currentDocument, { updateTime: '2026-11-26T00:00:00Z' });
  assert.equal(Number(account.update.fields.expiresAt.integerValue), previousExpiry + 12 * 3_600_000);
  assert.ok(!account.updateMask.fieldPaths.includes('usedFiles'));
});
