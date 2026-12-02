import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHmac } from 'node:crypto';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import webhook from '../functions/lib/verifyDodoWebhook.js';
import gatewayAuth from '../functions/lib/gatewayAuth.js';
import dodoRequest from '../functions/lib/dodoRequest.js';
import { hasCrossOriginHeader, isAuthorizedRequest, jsonResponse, parseJsonObject, readJsonObject, readTextBody } from '../src/lib/api/apiResponse.ts';
import { checkoutRateLimitResponse, inviteRateLimitResponse, paymentSyncRateLimitResponse } from '../src/lib/api/clientRateLimit.ts';

test('both Node gateways use the shared Dodo client with a deadline and no redirects', async t => {
  for (const file of ['index.js', 'local-server.js']) {
    const source = readFileSync(new URL(`../functions/${file}`, import.meta.url), 'utf8');
    assert.doesNotMatch(source, /https\.request\s*\(/);
    assert.match(source, /await fetchDodoCatalogue\(dodoHost, dodoApiKey\)/);
    assert.match(source, /res\.status\(502\)\.json\(\{ error: "Could not load the Dodo product catalogue\."/);
  }

  const controller = new AbortController();
  const catalogueController = new AbortController();
  const deadline = t.mock.method(AbortSignal, 'timeout', ms => {
    assert.ok(ms === 10_000 || ms === 15_000);
    return ms === 15_000 ? catalogueController.signal : controller.signal;
  });
  let reply = new Response(null, { status: 307, headers: { Location: 'https://example.test/other' } });
  const fetch = t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.ok(url.startsWith('https://test.dodopayments.com/'));
    assert.equal(options.headers.Authorization, 'Bearer fixture-key');
    assert.equal(options.redirect, 'manual');
    if (options.method === 'PATCH') assert.equal(options.signal, controller.signal);
    else assert.ok(options.signal instanceof AbortSignal);
    return reply;
  });
  const args = ['test.dodopayments.com', 'fixture-key'];
  await assert.rejects(dodoRequest.fetchDodoCatalogue(...args), /lookup failed/);
  assert.equal(fetch.mock.callCount(), 1);
  reply = Response.json({ items: [] });
  assert.deepEqual(await dodoRequest.fetchDodoCatalogue(...args), []);
  reply = Response.json({ unexpected: [] });
  await assert.rejects(dodoRequest.fetchDodoCatalogue(...args), /Invalid Dodo product catalogue/);
  const body = JSON.stringify({ price: 100 });
  reply = new Response(null, { status: 204 });
  assert.deepEqual(await dodoRequest.requestDodo(...args, 'PATCH', '/products/fixture', body), { statusCode: 204, body: '' });
  assert.equal(fetch.mock.calls.at(-1).arguments[1].body, body);
  assert.equal(fetch.mock.calls.at(-1).arguments[1].headers['Content-Type'], 'application/json');
  assert.deepEqual(deadline.mock.calls.map(call => call.arguments[0]), [15_000, 10_000, 15_000, 10_000, 15_000, 10_000, 10_000]);
  await assert.rejects(dodoRequest.requestDodo('example.test', 'fixture-key', 'GET', '/products'), /Invalid payment host/);
  assert.equal(fetch.mock.callCount(), 4);
  fetch.mock.mockImplementationOnce(async (_url, { signal }) => ({
    status: 200,
    text: () => new Promise((_, reject) => signal.addEventListener('abort', () => reject(signal.reason), { once: true })),
  }));
  const reading = dodoRequest.fetchDodoCatalogue(...args);
  await Promise.resolve();
  catalogueController.abort(new DOMException('Fixture deadline', 'TimeoutError'));
  await assert.rejects(reading, { name: 'TimeoutError' });
});

test('shared gateway authentication requires the configured key in either supported header', () => {
  const key = 'test-only-gateway-key';
  const { isGatewayAuthorized } = gatewayAuth;
  assert.equal(isGatewayAuthorized({ 'x-api-key': key }, key), true);
  assert.equal(isGatewayAuthorized({ authorization: `Bearer ${key}` }, key), true);
  assert.equal(isGatewayAuthorized({ 'x-api-key': 'wrong', authorization: `Bearer ${key}` }, key), false);
  assert.equal(isGatewayAuthorized({ 'x-api-key': [key] }, key), false);
  assert.equal(isGatewayAuthorized({ 'x-api-key': key }, undefined), false);
  assert.equal(isGatewayAuthorized({}, key), false);
  for (const file of ['index.js', 'local-server.js']) {
    const source = readFileSync(new URL(`../functions/${file}`, import.meta.url), 'utf8');
    assert.match(source, /isGatewayAuthorized\(req\.headers,/);
    assert.match(source, /findGatewayUser\(db, identifier\)/);
    assert.match(source, /app.post\("\/execute", limitGatewayActions\(db\)/);
    for (const route of ['sync-coupon', 'sync-dodo-prices', 'get-dodo-product']) {
      const authorization = file === 'index.js' ? 'authenticateApiKey, ' : '';
      assert.ok(source.includes(`app.post("/${route}", ${authorization}authorizePaymentAdmin, limitGatewayActions(db),`));
    }
  }
});

test('the Node payment gateway checks token revocation and obeys Firestore staff authorization', async t => {
  const bearer = 'fixture-firebase-token';
  let verifiedEmail = true;
  let authError;
  let firestoreStatus = 200;
  const verifyIdToken = t.mock.fn(async (token, checkRevoked) => {
    assert.equal(token, bearer);
    assert.equal(checkRevoked, true);
    if (authError) throw authError;
    return { aud: 'demo-takeoutfix', email_verified: verifiedEmail };
  });
  const accessCheck = t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(url, 'http://127.0.0.1:8080/v1/projects/demo-takeoutfix/databases/(default)/documents/adminApiAccess?pageSize=1');
    assert.equal(options.headers.Authorization, `Bearer ${bearer}`);
    assert.equal(options.redirect, 'manual');
    assert.ok(options.signal instanceof AbortSignal);
    return new Response(null, { status: firestoreStatus });
  });
  const middleware = gatewayAuth.requirePaymentAdmin({ verifyIdToken }, '127.0.0.1:8080');
  async function run(authorization, handler = middleware) {
    let outcome;
    const response = { status: code => { outcome = code; return response; }, json: () => {} };
    await handler({ headers: { authorization } }, response, () => { outcome = 'allowed'; });
    return outcome;
  }
  assert.equal(await run(undefined), 401);
  assert.equal(verifyIdToken.mock.callCount(), 0);
  authError = { code: 'auth/id-token-revoked' };
  assert.equal(await run(`Bearer ${bearer}`), 401);
  authError = { code: 'auth/internal-error' };
  assert.equal(await run(`Bearer ${bearer}`), 503);
  authError = undefined;
  verifiedEmail = false;
  assert.equal(await run(`Bearer ${bearer}`), 403);
  verifiedEmail = true;
  const invalidOrigin = gatewayAuth.requirePaymentAdmin({ verifyIdToken }, 'example.test:8080');
  assert.equal(await run(`Bearer ${bearer}`, invalidOrigin), 503);
  assert.equal(accessCheck.mock.callCount(), 0);
  for (const [status, outcome] of [[403, 403], [302, 503], [200, 'allowed']]) {
    firestoreStatus = status;
    assert.equal(await run(`Bearer ${bearer}`), outcome);
  }
  assert.equal(accessCheck.mock.callCount(), 3);
});

test('payment sync routes share a budget after authentication and before provider work', async () => {
  let available = true;
  let remaining = 1;
  const keys = [];
  const calls = [];
  const staffChecks = [];
  const env = {
    GATEWAY_API_KEY: 'synthetic-gateway-key',
    DODO_TEST_API_KEY: 'synthetic-provider-key',
    PAYMENT_SYNC_RATE_LIMIT: { limit: async ({ key }) => {
      if (!available) throw new Error('Unavailable fixture');
      keys.push(key);
      return { success: remaining-- > 0 };
    } },
  };
  const modules = {
    'cloudflare:workers': { env },
    '../../lib/api/apiResponse': { hasCrossOriginHeader, isAuthorizedRequest, jsonResponse, readJsonObject },
    '../../lib/api/clientRateLimit': { paymentSyncRateLimitResponse },
    '../../lib/api/adminAuthorization': { authorizeAdminRequest: async request => {
      const token = request.headers.get('Authorization');
      staffChecks.push(token);
      if (!token) return 401;
      if (token === 'Bearer denied-staff-session') return 403;
      if (token === 'Bearer unavailable-auth') return 503;
      assert.equal(token, 'Bearer verified-staff-session');
      return 200;
    } },
    '../../lib/dodo/client': {
      resolveDodoHost: () => ({ host: 'test.example', envMode: 'test' }),
      fetchDodoDiscounts: async () => { calls.push('coupon'); return []; },
    },
    '../../lib/dodo/syncService': { fetchProductsCatalog: async () => { calls.push('prices'); return { products: [] }; } },
  };
  const handlers = {};
  for (const route of ['sync-coupon', 'sync-dodo-prices']) {
    const source = readFileSync(new URL(`../src/pages/api/${route}.ts`, import.meta.url), 'utf8');
    const exports = {};
    runInNewContext(ts.transpileModule(source.replaceAll('import.meta', 'fixtureMeta'), {
      compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
    }).outputText, { exports, require: name => modules[name], fixtureMeta: { env: { PROD: true } }, RangeError });
    handlers[route] = exports.POST;
  }
  const gatewayHeaders = { 'x-api-key': env.GATEWAY_API_KEY };
  const staffHeaders = { Authorization: 'Bearer verified-staff-session' };
  const requestFor = (route, headers = { ...gatewayHeaders, ...staffHeaders }) => new Request(`https://example.test/api/${route}`, {
    method: 'POST', headers,
    body: JSON.stringify({ testMode: true, action: 'fetch_products', coupon: { discountType: 'PERCENTAGE' }, targets: [] }),
  });
  for (const route of Object.keys(handlers)) {
    const checksBefore = staffChecks.length;
    const firebaseOnly = requestFor(route, staffHeaders);
    assert.equal((await handlers[route]({ request: firebaseOnly })).status, 401);
    assert.equal(firebaseOnly.bodyUsed, false);
    assert.equal(staffChecks.length, checksBefore);
    for (const [headers, status] of [
      [gatewayHeaders, 401],
      [{ ...gatewayHeaders, Authorization: 'Bearer denied-staff-session' }, 403],
      [{ ...gatewayHeaders, Authorization: 'Bearer unavailable-auth' }, 503],
    ]) {
      const request = requestFor(route, headers);
      assert.equal((await handlers[route]({ request })).status, status);
      assert.equal(request.bodyUsed, false);
    }
  }
  assert.deepEqual(keys, []);
  assert.deepEqual(calls, []);
  assert.equal((await handlers['sync-coupon']({ request: requestFor('sync-coupon') })).status, 200);
  const exhausted = requestFor('sync-dodo-prices');
  const limited = await handlers['sync-dodo-prices']({ request: exhausted });
  assert.equal(limited.status, 429);
  assert.equal(limited.headers.get('Retry-After'), '60');
  assert.equal(exhausted.bodyUsed, false);
  assert.deepEqual(keys, ['payment-admin', 'payment-admin']);
  assert.deepEqual(calls, ['coupon']);
  remaining = 1;
  assert.equal((await handlers['sync-dodo-prices']({ request: requestFor('sync-dodo-prices') })).status, 200);
  assert.deepEqual(calls, ['coupon', 'prices']);
  available = false;
  const unavailable = requestFor('sync-coupon');
  assert.equal((await handlers['sync-coupon']({ request: unavailable })).status, 503);
  assert.equal(unavailable.bodyUsed, false);
  delete env.PAYMENT_SYNC_RATE_LIMIT;
  assert.equal((await handlers['sync-dodo-prices']({ request: requestFor('sync-dodo-prices') })).status, 503);
  assert.deepEqual(calls, ['coupon', 'prices']);
});

test('gateway limiter stops privileged actions when its shared counter is unavailable', async () => {
  const response = { status: (code) => { assert.equal(code, 503); return response; }, json: () => {} };
  const db = {
    collection: () => ({ doc: () => ({}) }),
    runTransaction: async () => { throw new Error('Fixture unavailable'); },
  };
  const next = () => assert.fail('Gateway action ran without an available limiter');
  await gatewayAuth.limitGatewayActions(db)({}, response, next);
});

test('gateway user lookup uses top-level IDs or an exact email query', async () => {
  const record = { id: 'fixture-user', exists: true, data: () => ({ plan: 'free' }) };
  const lookups = [];
  const db = { collection: name => ({
    doc: id => ({ get: async () => {
      lookups.push(['document', name, id]);
      return id === record.id ? record : { exists: false };
    } }),
    where: (field, comparison, value) => ({ limit: count => ({ get: async () => {
      lookups.push(['query', name, field, comparison, value, count]);
      return { empty: false, docs: [record] };
    } }) }),
  }) };
  for (const invalid of [null, [], 'folder/entry', '..', '__reserved__', 'a'.repeat(321)]) {
    assert.equal(await gatewayAuth.findGatewayUser(db, invalid), null);
  }
  assert.deepEqual(lookups, []);
  assert.equal((await gatewayAuth.findGatewayUser(db, 'fixture-user')).id, 'fixture-user');
  assert.equal((await gatewayAuth.findGatewayUser(db, 'valid/local@example.test')).id, 'fixture-user');
  assert.deepEqual(lookups, [
    ['document', 'users', 'fixture-user'],
    ['query', 'users', 'email', '==', 'valid/local@example.test', 1],
  ]);
});

test('invitation routes stop when Firestore redirects an authenticated lookup', async () => {
  for (const action of ['accept', 'decline']) {
    const source = readFileSync(new URL(`../src/pages/api/${action}-invite.ts`, import.meta.url), 'utf8');
    const modules = {
      'cloudflare:workers': { env: { FIREBASE_SERVICE_ACCOUNT: '{"project_id":"fixture"}' } },
      '../../lib/api/apiResponse': { hasCrossOriginHeader, jsonResponse, readJsonObject },
      '../../lib/api/inviteIdentity': { isValidInviteId: () => true },
    };
    const exports = {};
    let lookups = 0;
    runInNewContext(ts.transpileModule(source.replaceAll('import.meta', 'fixtureMeta'), {
      compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
    }).outputText, { exports, require: name => modules[name], fixtureMeta: { env: {} }, AbortSignal, fetch: async (_url, options) => {
      lookups++;
      assert.equal(options.redirect, 'manual');
      assert.ok(options.signal instanceof AbortSignal);
      return new Response(null, { status: 307, headers: { Location: 'https://other.example/' } });
    } });
    const response = await exports.POST({ request: new Request(`https://example.test/api/${action}-invite`, {
      method: 'POST', headers: { Authorization: 'Bearer fixture' }, body: JSON.stringify({ inviteId: 'fixture' }),
    }) });
    assert.equal(response.status, 502);
    assert.equal(response.headers.has('Location'), false);
    assert.equal(lookups, 1);
  }
});

test('Functions verify the original webhook bytes and require a valid configured key', () => {
  const { hasDodoWebhookEnvelope, verifyDodoWebhook } = webhook;
  const key = Buffer.from('synthetic-payment-key');
  const secret = `whsec_${key.toString('base64')}`;
  const id = 'fixture-message';
  const timestamp = String(Math.floor(Date.now() / 1000));
  const rawBody = Buffer.from('{ "type": "fixture", "data": {"note": "café"} }');
  const signed = createHmac('sha256', key).update(`${id}.${timestamp}.`).update(rawBody).digest('base64');
  const headers = { 'webhook-id': id, 'webhook-timestamp': timestamp, 'webhook-signature': `v1,${signed}` };
  const request = { headers, rawBody };
  assert.equal(verifyDodoWebhook(request, secret), true);
  assert.equal(verifyDodoWebhook({ ...request, rawBody: Buffer.from(JSON.stringify(JSON.parse(rawBody.toString()))) }, secret), false);
  assert.equal(verifyDodoWebhook({ headers, body: JSON.parse(rawBody.toString()) }, secret), false);
  assert.equal(verifyDodoWebhook(request, 'whsec_***'), false);
  assert.equal(hasDodoWebhookEnvelope({ ...request, headers: { ...headers, 'webhook-timestamp': '1' } }), false);
});

test('Firebase gateway entry points have no Express CORS middleware', () => {
  const production = readFileSync(new URL('../functions/index.js', import.meta.url), 'utf8');
  const local = readFileSync(new URL('../functions/local-server.js', import.meta.url), 'utf8');
  assert.match(production, /onRequest\(\{\s*cors:\s*false,\s*secrets:\s*\["GATEWAY_API_KEY"\]\s*\},\s*app\)/);
  for (const source of [production, local]) {
    assert.doesNotMatch(source, /require\(['"]cors['"]\)|Access-Control-Allow-Origin/i);
  }
});

test('payment administration errors do not retain provider bodies or exception messages', () => {
  for (const path of ['../functions/index.js', '../functions/local-server.js', '../src/pages/api/sync-coupon.ts']) {
    const source = readFileSync(new URL(path, import.meta.url), 'utf8');
    assert.match(source, /Dodo returned HTTP/);
    assert.doesNotMatch(source, /(?:response|errorMessage|details|message|error)\s*:\s*(?:apiResp\.body|dodoResponse\.body|(?:err|apiErr|error)\.message)/);
    assert.doesNotMatch(source, /console\.(?:log|warn|error)\([^\n]*(?:dodoResponse\.body|apiResp\.body|\$\{userId\}|, args\))/);
  }
});

test('browser checkout accepts its own origin and rejects other origins', () => {
  const url = 'https://example.invalid/api/create-stripe-session';
  assert.equal(hasCrossOriginHeader(new Request(url)), false);
  assert.equal(hasCrossOriginHeader(new Request(url, { headers: { Origin: 'https://example.invalid' } })), false);
  for (const origin of ['null', 'https://other.invalid', 'http://example.invalid', 'https://example.invalid:8443']) {
    assert.equal(hasCrossOriginHeader(new Request(url, { headers: { Origin: origin } })), true, origin);
  }
  assert.equal(jsonResponse(403, { error: 'Forbidden' }).headers.has('Access-Control-Allow-Origin'), false);
});

test('checkout handles available, exhausted, and missing rate limits', async () => {
  const request = new Request('https://example.invalid/api/create-stripe-session', {
    headers: { 'CF-Connecting-IP': '192.0.2.1' }
  });
  assert.equal(await checkoutRateLimitResponse(request, {
    limit: async ({ key }) => ({ success: key === '192.0.2.1' })
  }), null);
  const limited = await checkoutRateLimitResponse(request, { limit: async () => ({ success: false }) });
  assert.equal(limited.status, 429);
  assert.equal(limited.headers.get('Retry-After'), '60');
  assert.equal((await checkoutRateLimitResponse(request)).status, 503);
});

test('invitation acceptance and decline share a limit before reading the request body', async () => {
  for (const action of ['accept', 'decline']) {
    const source = readFileSync(new URL(`../src/pages/api/${action}-invite.ts`, import.meta.url), 'utf8');
    const guard = source.indexOf('await inviteRateLimitResponse(request, env.INVITE_RATE_LIMIT)');
    assert.ok(guard > 0 && guard < source.indexOf('await readJsonObject(request'));
  }
  const request = new Request('https://example.invalid/api/accept-invite', {
    headers: { 'CF-Connecting-IP': '192.0.2.1' }
  });
  assert.equal(await inviteRateLimitResponse(request, { limit: async ({ key }) => ({ success: key === '192.0.2.1' }) }), null);
  const denied = await inviteRateLimitResponse(request, { limit: async () => ({ success: false }) });
  assert.equal(denied.status, 429);
  assert.equal(denied.headers.get('Retry-After'), '60');
  assert.equal(denied.headers.get('Cache-Control'), 'no-store');
  assert.equal((await inviteRateLimitResponse(request)).status, 503);
});

test('browser admin POST handlers reject foreign origins before credentials or bodies', () => {
  for (const route of ['accept-invite', 'decline-invite', 'sync-coupon', 'sync-dodo-prices']) {
    const source = readFileSync(new URL(`../src/pages/api/${route}.ts`, import.meta.url), 'utf8');
    assert.match(source, /export const POST:[^\n]+\n\s*if \(hasCrossOriginHeader\(request\)\) return \w+\(403,/);
  }
});

test('rejects missing or incorrect gateway keys', () => {
  const missing = new Request('https://example.invalid/');
  const wrong = new Request('https://example.invalid/', { headers: { 'x-api-key': 'wrong' } });
  assert.equal(isAuthorizedRequest(missing, {}, undefined), false);
  assert.equal(isAuthorizedRequest(missing, {}, 'expected'), false);
  assert.equal(isAuthorizedRequest(wrong, {}, 'expected'), false);
});

test('accepts a matching key in either supported header', () => {
  const apiKey = new Request('https://example.invalid/', { headers: { 'x-api-key': 'expected' } });
  const bearer = new Request('https://example.invalid/', { headers: { authorization: 'Bearer expected' } });
  assert.equal(isAuthorizedRequest(apiKey, {}, 'expected'), true);
  assert.equal(isAuthorizedRequest(bearer, {}, 'expected'), true);
});

test('gateway payloads must be JSON objects', () => {
  assert.deepEqual(parseJsonObject(''), {});
  assert.deepEqual(parseJsonObject('{"action":"fetch_products"}'), { action: 'fetch_products' });
  for (const raw of ['null', '[]', '42', '"text"', '{']) {
    assert.throws(() => parseJsonObject(raw));
  }
});

test('gateway body reader enforces the byte limit and handles split UTF-8', async () => {
  const bytes = new TextEncoder().encode('{"name":"é"}');
  const request = { body: new ReadableStream({
    start(controller) {
      controller.enqueue(bytes.slice(0, 10));
      controller.enqueue(bytes.slice(10));
      controller.close();
    }
  }) };
  assert.deepEqual(await readJsonObject(request, bytes.length), { name: 'é' });

  let cancelled = false;
  const oversized = { body: new ReadableStream({
    start(controller) { controller.enqueue(new Uint8Array(5)); },
    cancel() { cancelled = true; }
  }) };
  await assert.rejects(readJsonObject(oversized, 4), RangeError);
  assert.equal(cancelled, true);
});

test('webhook body reader preserves whitespace and Unicode before signature verification', async () => {
  const raw = '{\r\n  "name": "café", "count": 1\r\n}\n';
  const bytes = new TextEncoder().encode(raw);
  const request = () => new Request('https://example.invalid/webhook', { method: 'POST', body: bytes });
  assert.equal(await readTextBody(request(), bytes.length), raw);
  await assert.rejects(readTextBody(request(), bytes.length - 1), RangeError);
});
