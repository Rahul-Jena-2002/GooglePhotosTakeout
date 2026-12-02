interface ExchangeRates {
  JPY: number;
  CNY: number;
}

const FALLBACK_RATES: ExchangeRates = { JPY: 150.0, CNY: 7.25 };
const CACHE_TTL_MS = 60 * 60 * 1000; // 1 hour cache

let cachedRates: ExchangeRates | null = null;
let lastFetchTime = 0;

/**
 * Fetches dynamic USD exchange rates for JPY and CNY with 1-hour in-memory caching.
 */
export async function fetchUsdExchangeRates(): Promise<ExchangeRates> {
  const now = Date.now();
  if (cachedRates && (now - lastFetchTime) < CACHE_TTL_MS) {
    return cachedRates;
  }

  try {
    const res = await fetch('https://open.er-api.com/v6/latest/USD', {
      redirect: 'manual',
      signal: AbortSignal.timeout(5_000),
    });
    if (res.ok) {
      const parsed = await res.json();
      const { JPY, CNY } = parsed?.rates ?? {};
      if (parsed?.result === 'success' && Number.isFinite(JPY) && JPY > 0 && Number.isFinite(CNY) && CNY > 0) {
        cachedRates = { JPY, CNY };
        lastFetchTime = Date.now();
        return cachedRates;
      }
    }
  } catch {
    console.warn('Could not fetch exchange rates. Using saved or default rates.');
  }

  return cachedRates || FALLBACK_RATES;
}
