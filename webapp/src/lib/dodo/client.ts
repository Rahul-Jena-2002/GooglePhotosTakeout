import type { DodoPriceConfig, DodoRawProduct } from './types';

export function resolveDodoHost(apiKey: string, testMode: boolean = false): { host: string; envMode: string } {
  const isTestKey = apiKey.startsWith('test_') || apiKey.startsWith('sk_test_');
  const isTest = isTestKey || testMode;
  return {
    host: isTest ? 'test.dodopayments.com' : 'live.dodopayments.com',
    envMode: isTest ? 'test' : 'live'
  };
}

export function requestDodo(host: string, path: `/${string}`, apiKey: string, init: RequestInit = {}): Promise<Response> {
  if (host !== 'test.dodopayments.com' && host !== 'live.dodopayments.com') throw new Error('Invalid payment host');
  const headers = new Headers(init.headers);
  headers.set('Authorization', `Bearer ${apiKey.trim()}`);
  const timeout = AbortSignal.timeout(10_000);
  const signal = init.signal ? AbortSignal.any([init.signal, timeout]) : timeout;
  return fetch(`https://${host}${path}`, { ...init, headers, redirect: 'manual', signal });
}

export async function fetchDodoDiscounts(dodoHost: string, dodoApiKey: string): Promise<any[]> {
  const discounts: any[] = [];
  const pageSize = 100;
  for (let page = 0; page < 20; page++) {
    const response = await requestDodo(dodoHost, `/discounts?page_size=${pageSize}&page_number=${page}`, dodoApiKey);
    if (!response.ok) throw new Error('Discount lookup failed');
    const data: any = await response.json();
    const items = Array.isArray(data) ? data : data?.items;
    if (!Array.isArray(items)) throw new Error('Invalid discount list');
    discounts.push(...items);
    if (items.length < pageSize) return discounts;
  }
  throw new Error('Discount lookup exceeded the page limit');
}

/**
 * Lists all products from Dodo Payments account.
 */
export async function fetchDodoProducts(dodoHost: string, dodoApiKey: string): Promise<DodoRawProduct[]> {
  const options = { headers: { Accept: 'application/json' }, signal: AbortSignal.timeout(15_000) };
  const products: DodoRawProduct[] = [];
  const pageSize = 100;
  let endpoint: '/products' | '/v1/products' = '/products';
  for (let page = 0; page < 20; page++) {
    const query = `?page_size=${pageSize}&page_number=${page}`;
    let response = await requestDodo(dodoHost, `${endpoint}${query}`, dodoApiKey, options);
    if (page === 0 && response.status === 404) {
      endpoint = '/v1/products';
      response = await requestDodo(dodoHost, `${endpoint}${query}`, dodoApiKey, options);
    }
    if (!response.ok) throw new Error('Product catalogue lookup failed');
    const body = await response.json();
    const items = Array.isArray(body) ? body : [body?.items, body?.data, body?.products].find(Array.isArray);
    if (!items || items.length > pageSize) throw new Error('Invalid product catalogue page');
    products.push(...items);
    if (items.length < pageSize) return products;
  }
  throw new Error('Product catalogue lookup exceeded the page limit');
}

/**
 * Creates a new product on Dodo Payments.
 */
export async function createDodoProduct(
  dodoHost: string,
  dodoApiKey: string,
  name: string,
  amountMinor: number,
  currencyCode: string,
  dodoCfg: DodoPriceConfig = {}
): Promise<{ statusCode: number; productId?: string; body: string }> {
  let finalCurrency = currencyCode.toUpperCase();
  if (finalCurrency === 'JPY' || finalCurrency === 'CNY') {
    finalCurrency = 'USD';
  }

  const priceObj: Record<string, any> = {
    type: 'one_time_price',
    currency: finalCurrency,
    price: amountMinor,
    discount: Number(dodoCfg.discount || 0),
    purchasing_power_parity: Boolean(dodoCfg.purchasing_power_parity || dodoCfg.ppp || false),
    tax_inclusive: dodoCfg.tax_inclusive ?? true
  };

  if (dodoCfg.pay_what_you_want) {
    priceObj.pay_what_you_want = true;
    if (dodoCfg.suggested_price && Number(dodoCfg.suggested_price) > 0) {
      priceObj.suggested_price = Math.round(Number(dodoCfg.suggested_price) * 100);
    }
  }

  const payload = {
    name,
    tax_category: 'digital_products',
    price: priceObj
  };

  const response = await requestDodo(dodoHost, '/products', dodoApiKey, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload)
  });

  const text = await response.text();
  let productId = '';
  try {
    const data = JSON.parse(text);
    productId = data.product_id || data.id || '';
  } catch (_) {}

  return { statusCode: response.status, productId, body: text };
}

/**
 * Updates an existing product's price on Dodo Payments.
 */
export async function patchDodoProductPrice(
  dodoHost: string,
  dodoApiKey: string,
  productId: string,
  amountMinor: number,
  currencyCode: string,
  dodoCfg: DodoPriceConfig = {}
): Promise<{ statusCode: number; body: string }> {
  if (typeof productId !== 'string' || !/^[A-Za-z0-9_-]+$/.test(productId)) throw new Error('Invalid product ID');
  let finalCurrency = currencyCode.toUpperCase();
  if (finalCurrency === 'JPY' || finalCurrency === 'CNY') {
    finalCurrency = 'USD';
  }

  const priceObj: Record<string, any> = {
    type: 'one_time_price',
    currency: finalCurrency,
    price: amountMinor,
    tax_inclusive: dodoCfg.tax_inclusive ?? true
  };

  if (dodoCfg.discount && Number(dodoCfg.discount) > 0) {
    priceObj.discount = Number(dodoCfg.discount);
  }

  if (dodoCfg.pay_what_you_want) {
    priceObj.pay_what_you_want = true;
    if (dodoCfg.suggested_price && Number(dodoCfg.suggested_price) > 0) {
      priceObj.suggested_price = Math.round(Number(dodoCfg.suggested_price) * 100);
    }
  }

  const payload = JSON.stringify({ price: priceObj });
  const response = await requestDodo(dodoHost, `/products/${encodeURIComponent(productId)}`, dodoApiKey, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: payload
  });

  const body = await response.text();
  return { statusCode: response.status, body };
}
