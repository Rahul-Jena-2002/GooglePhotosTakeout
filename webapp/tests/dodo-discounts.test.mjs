import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import * as client from '../src/lib/dodo/client.ts';
import * as constants from '../src/lib/dodo/constants.ts';
import { fetchUsdExchangeRates } from '../src/lib/api/exchangeRates.ts';
import gatewayExchangeRates from '../functions/lib/exchangeRates.js';
import gatewayDodo from '../functions/lib/dodoRequest.js';

const { fetchDodoDiscounts, fetchDodoProducts } = client;

test('both Node gateways validate the rate pair and retain their configured fallback', async t => {
  const deadline = t.mock.method(AbortSignal, 'timeout', ms => {
    assert.equal(ms, 5_000);
    return new AbortController().signal;
  });
  let reply;
  const request = t.mock.method(globalThis, 'fetch', async () => {
    if (reply instanceof Error) throw reply;
    return reply;
  });
  const valid = { JPY: 152, CNY: 7.3 };
  for (const [file, cny] of [['index.js', 7.2], ['local-server.js', 7.25]]) {
    const source = readFileSync(new URL(`../functions/${file}`, import.meta.url), 'utf8');
    assert.ok(source.includes('require("./lib/exchangeRates")'));
    assert.ok(source.includes(`await fetchUsdExchangeRates({ JPY: 150, CNY: ${cny} })`));
    const fallback = { JPY: 150, CNY: cny };
    for (const rates of [{ JPY: 0, CNY: 7.3 }, { JPY: 152, CNY: -1 }, { JPY: 152, CNY: '7.3' }, { JPY: 152 }]) {
      reply = Response.json({ result: 'success', rates });
      assert.equal(await gatewayExchangeRates.fetchUsdExchangeRates(fallback), fallback);
    }
    reply = new Response(null, { status: 302 });
    assert.equal(await gatewayExchangeRates.fetchUsdExchangeRates(fallback), fallback);
    reply = new DOMException('Fixture deadline', 'TimeoutError');
    assert.equal(await gatewayExchangeRates.fetchUsdExchangeRates(fallback), fallback);
    reply = Response.json({ result: 'success', rates: valid });
    assert.deepEqual(await gatewayExchangeRates.fetchUsdExchangeRates(fallback), valid);
  }
  assert.equal(deadline.mock.callCount(), 14);
  assert.equal(request.mock.callCount(), 14);
  for (const call of request.mock.calls) {
    assert.equal(call.arguments[0], 'https://open.er-api.com/v6/latest/USD');
    assert.equal(call.arguments[1].redirect, 'manual');
    assert.ok(call.arguments[1].signal instanceof AbortSignal);
  }
});

test('exchange rates cache only valid pairs and fall back after provider failure', async t => {
  let now = 1_000;
  t.mock.method(Date, 'now', () => now);
  const warning = t.mock.method(console, 'warn', () => {});
  const deadline = t.mock.method(AbortSignal, 'timeout', ms => {
    assert.equal(ms, 5_000);
    return new AbortController().signal;
  });
  const valid = { JPY: 152, CNY: 7.3 };
  const replies = [
    new Response(null, { status: 302 }),
    Response.json({ result: 'success', rates: { JPY: -1, CNY: 7.3 } }),
    Response.json({ result: 'success', rates: { JPY: 152, CNY: 'invalid' } }),
    Response.json({ result: 'success', rates: valid }),
  ];
  const request = t.mock.method(globalThis, 'fetch', async () => {
    const response = replies.shift();
    if (response) return response;
    throw new Error('Private provider details');
  });
  const defaults = { JPY: 150, CNY: 7.25 };
  for (let i = 0; i < 3; i++) assert.deepEqual(await fetchUsdExchangeRates(), defaults);
  assert.deepEqual(await fetchUsdExchangeRates(), valid);
  assert.deepEqual(await fetchUsdExchangeRates(), valid);
  assert.equal(request.mock.callCount(), 4);
  now += 3_600_000;
  assert.deepEqual(await fetchUsdExchangeRates(), valid);
  assert.equal(deadline.mock.callCount(), 5);
  for (const call of request.mock.calls) {
    assert.equal(call.arguments[0], 'https://open.er-api.com/v6/latest/USD');
    assert.equal(call.arguments[1].redirect, 'manual');
    assert.ok(call.arguments[1].signal instanceof AbortSignal);
  }
  assert.deepEqual(warning.mock.calls[0].arguments, ['Could not fetch exchange rates. Using saved or default rates.']);
});

test('checks subsequent pages for existing discounts', async () => {
  const originalFetch = globalThis.fetch;
  const pages = [];
  globalThis.fetch = async (url, options) => {
    assert.equal(options.redirect, 'manual');
    assert.ok(options.signal instanceof AbortSignal);
    const page = Number(new URL(url).searchParams.get('page_number'));
    pages.push(page);
    return Response.json({ items: page === 0 ? Array.from({ length: 100 }, (_, id) => ({ id })) : [{ id: 100 }] });
  };
  try {
    const discounts = await fetchDodoDiscounts('test.dodopayments.com', 'test-key');
    assert.deepEqual(pages, [0, 1]);
    assert.equal(discounts.length, 101);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('catalogue failure cannot look like an empty catalogue', async t => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => new Response(null, { status: 503 }));
  await assert.rejects(fetchDodoProducts('test.dodopayments.com', 'test-key'), /lookup failed/);
  assert.equal(fetch.mock.callCount(), 1);
  fetch.mock.mockImplementationOnce(async () => new Response(null, { status: 404 }));
  fetch.mock.mockImplementationOnce(async () => Response.json({ items: [] }), 2);
  assert.deepEqual(await fetchDodoProducts('test.dodopayments.com', 'test-key'), []);
  assert.equal(new URL(fetch.mock.calls.at(-1).arguments[0]).pathname, '/v1/products');
});

test('both catalogue clients read later pages and reject partial results', async t => {
  const pageOfProducts = Array.from({ length: 100 }, (_, index) => ({ product_id: `product-${index}` }));
  const lastProduct = { product_id: 'product-100' };
  const pages = [];
  let secondResponse = () => Response.json({ items: [lastProduct] });
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    const request = new URL(url);
    const page = Number(request.searchParams.get('page_number'));
    assert.equal(request.pathname, '/products');
    assert.equal(request.searchParams.get('page_size'), '100');
    assert.equal(options.redirect, 'manual');
    assert.ok(options.signal instanceof AbortSignal);
    pages.push(page);
    return page === 0 ? Response.json({ items: pageOfProducts }) : secondResponse();
  });
  for (const fetchCatalogue of [fetchDodoProducts, gatewayDodo.fetchDodoCatalogue]) {
    pages.length = 0;
    secondResponse = () => Response.json({ items: [lastProduct] });
    assert.deepEqual(await fetchCatalogue('test.dodopayments.com', 'test-key'), [...pageOfProducts, lastProduct]);
    assert.deepEqual(pages, [0, 1]);

    pages.length = 0;
    secondResponse = () => new Response(null, { status: 503 });
    await assert.rejects(fetchCatalogue('test.dodopayments.com', 'test-key'), /lookup failed/);
    assert.deepEqual(pages, [0, 1]);

    pages.length = 0;
    secondResponse = () => Response.json({ items: pageOfProducts });
    await assert.rejects(fetchCatalogue('test.dodopayments.com', 'test-key'), /page limit/);
    assert.equal(pages.length, 20);
  }
});

test('both price sync paths create replacements only for missing products', async t => {
  const source = readFileSync(new URL('../src/lib/dodo/syncService.ts', import.meta.url), 'utf8');
  const modules = {
    './client': client,
    './constants': constants,
    './mapper': {},
    '../api/exchangeRates': { fetchUsdExchangeRates: async () => ({ JPY: 150, CNY: 7.25 }) },
  };
  const exports = {};
  runInNewContext(ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }).outputText, {
    exports, require: name => modules[name],
  });
  let patchStatus = 503;
  const methods = [];
  t.mock.method(globalThis, 'fetch', async (_url, options) => {
    methods.push(options.method);
    assert.equal(options.redirect, 'manual');
    assert.ok(options.signal instanceof AbortSignal);
    return options.method === 'PATCH'
      ? new Response('Synthetic provider details', { status: patchStatus })
      : Response.json({ product_id: 'new-product' }, { status: 201 });
  });
  const { syncSingleRegionPrices, provisionAllRegions } = exports;
  const base = ['test.dodopayments.com', 'test-key', 'test'];
  const single = () => syncSingleRegionPrices(...base, { regionCode: 'in', prices: { pro: 20 }, productIds: { pro: 'old-product' } });
  const regionalPrices = Object.fromEntries(Object.keys(constants.REGIONS_CONFIG).map(code => [code, code === 'in' ? { pro: 20 } : {}]));
  const all = () => provisionAllRegions(...base, { regionalPrices, productIds: { in: { pro: 'old-product' } } });
  for (const sync of [single, all]) {
    for (const status of [503, 429, 302, 404]) {
      patchStatus = status;
      methods.length = 0;
      const { results: [result] } = await sync();
      assert.deepEqual(methods, status === 404 ? ['PATCH', 'POST'] : ['PATCH']);
      assert.equal(result.status, status === 404 ? 'SUCCESS' : 'FAILED');
      assert.equal(result.productId, status === 404 ? 'new-product' : 'old-product');
      assert.equal(result.response, status === 404 ? null : `Dodo returned HTTP ${status}.`);
    }
  }
});

test('rejects failed or malformed discount lookups', async () => {
  const originalFetch = globalThis.fetch;
  try {
    globalThis.fetch = async () => new Response(null, { status: 503 });
    await assert.rejects(fetchDodoDiscounts('test.dodopayments.com', 'test-key'));
    globalThis.fetch = async () => Response.json({ unexpected: [] });
    await assert.rejects(fetchDodoDiscounts('test.dodopayments.com', 'test-key'));
  } finally {
    globalThis.fetch = originalFetch;
  }
});
