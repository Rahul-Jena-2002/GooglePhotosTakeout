import { REGIONS_CONFIG, PLANS_CONFIG } from './constants';
import { fetchDodoProducts, createDodoProduct, patchDodoProductPrice } from './client';
import { mapDodoProductsToTiers } from './mapper';
import { fetchUsdExchangeRates } from '../api/exchangeRates';
import type { DodoPriceConfig, SyncResultItem, RegionCode } from './types';

export interface SyncServiceResponse {
  success: boolean;
  [key: string]: any;
}

async function syncProductPrice(host: string, key: string, existingId: string | undefined, name: string, amount: number, currency: string, config: DodoPriceConfig) {
  try {
    if (existingId) {
      const { statusCode } = await patchDodoProductPrice(host, key, existingId, amount, currency, config);
      if (statusCode >= 200 && statusCode < 300) return { productId: existingId, action: 'PATCH', response: null };
      if (statusCode !== 404) return { productId: existingId, action: 'NONE', response: `Dodo returned HTTP ${statusCode}.` };
    }
    const { statusCode, productId } = await createDodoProduct(host, key, name, amount, currency, config);
    if (statusCode >= 200 && statusCode < 300 && productId) return { productId, action: 'CREATE', response: null };
    const response = statusCode >= 200 && statusCode < 300 ? 'Dodo did not return a product ID.' : `Dodo returned HTTP ${statusCode}.`;
    return { productId: existingId, action: 'NONE', response };
  } catch {
    return { productId: existingId, action: 'NONE', response: 'Could not sync the price with Dodo.' };
  }
}

/**
 * Action 1: Fetch and heuristically map all products currently defined in Dodo account.
 */
export async function fetchProductsCatalog(
  dodoHost: string,
  dodoApiKey: string,
  envMode: string
): Promise<SyncServiceResponse> {
  const rawProducts = await fetchDodoProducts(dodoHost, dodoApiKey);
  if (!rawProducts.length) {
    return {
      success: true,
      count: 0,
      envMode,
      dodoHost,
      mappedProducts: {},
      mappedProductsFull: {},
      mappedPrices: {}
    };
  }

  const mapping = mapDodoProductsToTiers(rawProducts);
  return {
    success: true,
    count: rawProducts.length,
    envMode,
    dodoHost,
    products: rawProducts,
    ...mapping
  };
}

/**
 * Action 2: Provision all 8 regional tiers on Dodo (patch existing or create if missing).
 */
export async function provisionAllRegions(
  dodoHost: string,
  dodoApiKey: string,
  envMode: string,
  payload: {
    productIds?: Record<string, Record<string, string>>;
    regionalPrices?: Record<string, any>;
  }
): Promise<SyncServiceResponse> {
  const existingProductIds = payload.productIds || {};
  const regionalPrices = payload.regionalPrices || {};
  const results: SyncResultItem[] = [];
  const updatedProductIds: Record<string, Record<string, string>> = JSON.parse(JSON.stringify(existingProductIds));
  const rates = await fetchUsdExchangeRates();

  for (const [rCode, rDef] of Object.entries(REGIONS_CONFIG)) {
    if (!updatedProductIds[rCode]) updatedProductIds[rCode] = {};
    const regionPrices = regionalPrices[rCode] || { recovery_pass: 4.99, pro: 29.00, super: 49.00 };

    for (const [planCode, rawVal] of Object.entries(regionPrices)) {
      const isObj = rawVal !== null && typeof rawVal === 'object';
      let amount = Number(isObj ? (rawVal as any).amount : rawVal);
      if (!isFinite(amount) || amount <= 0) continue;

      let targetCurrency = rDef.currency;
      if (rCode === 'jp') {
        targetCurrency = 'USD';
        amount = Number((amount / rates.JPY).toFixed(2));
      } else if (rCode === 'cn') {
        targetCurrency = 'USD';
        amount = Number((amount / rates.CNY).toFixed(2));
      }

      const amountMinor = Math.round(amount * 100);
      const dodoCfg = isObj ? rawVal : {};
      const existingId = updatedProductIds[rCode]?.[planCode];

      const planName = PLANS_CONFIG.find(plan => plan.key === planCode)?.name ?? planCode;
      const name = `TakeoutFix ${planName} — ${rDef.name}`;
      const { productId, action, response } = await syncProductPrice(dodoHost, dodoApiKey, existingId, name, amountMinor, targetCurrency, dodoCfg);
      if (action === 'CREATE' && productId) updatedProductIds[rCode][planCode] = productId;

      results.push({
        regionCode: rCode,
        planCode,
        productId,
        status: action === 'NONE' ? 'FAILED' : 'SUCCESS',
        method: action,
        response
      });
    }
  }

  return {
    success: true,
    envMode,
    results,
    updatedProductIds
  };
}

/**
 * Action 3: Sync prices for a single region (patch or create if missing).
 */
export async function syncSingleRegionPrices(
  dodoHost: string,
  dodoApiKey: string,
  envMode: string,
  payload: {
    regionCode: string;
    prices: Record<string, any>;
    currency?: string;
    productIds?: Record<string, string>;
  }
): Promise<SyncServiceResponse> {
  const { regionCode, prices, currency, productIds } = payload;
  let currencyCode = String(currency || 'INR').toUpperCase();

  const effectiveProductIds = (productIds && typeof productIds === 'object') ? { ...productIds } : {};
  const updatedProductIds: Record<string, string> = { ...effectiveProductIds };

  let finalPrices = { ...(prices as Record<string, any>) };
  if (regionCode === 'jp' || regionCode === 'cn') {
    currencyCode = 'USD';
    const rates = await fetchUsdExchangeRates();
    const rate = regionCode === 'jp' ? rates.JPY : rates.CNY;
    for (const plan of Object.keys(finalPrices)) {
      const val = finalPrices[plan];
      const amt = val !== null && typeof val === 'object' ? Number(val.amount) : Number(val);
      const conv = Number((amt / rate).toFixed(2));
      finalPrices[plan] = (val !== null && typeof val === 'object') ? { ...val, amount: conv } : conv;
    }
  }

  const results: SyncResultItem[] = [];
  for (const [planCode, priceVal] of Object.entries(finalPrices)) {
    try {
      const isObj = priceVal !== null && typeof priceVal === 'object';
      const rupees = Number(isObj ? priceVal.amount : priceVal);
      if (!isFinite(rupees) || rupees <= 0) continue;

      const amountMinor = Math.round(rupees * 100);
      const dodoCfg = isObj ? priceVal : {};
      const existingId = effectiveProductIds[planCode];

      const regionName = REGIONS_CONFIG[regionCode as RegionCode]?.name ?? regionCode.toUpperCase();
      const planName = PLANS_CONFIG.find(plan => plan.key === planCode)?.name ?? planCode;
      const name = `TakeoutFix ${planName} — ${regionName}`;
      const { productId, action, response } = await syncProductPrice(dodoHost, dodoApiKey, existingId, name, amountMinor, currencyCode, dodoCfg);
      if (action === 'CREATE' && productId) updatedProductIds[planCode] = productId;

      results.push({
        planCode,
        productId,
        currency: currencyCode,
        amountMinor,
        envMode,
        actionTaken: action,
        status: action === 'NONE' ? 'FAILED' : 'SUCCESS',
        response
      });
    } catch {
      results.push({ planCode, status: 'FAILED', error: 'Could not sync the price with Dodo.' });
    }
  }

  return {
    success: true,
    regionCode,
    currency: currencyCode,
    envMode,
    results,
    updatedProductIds
  };
}
