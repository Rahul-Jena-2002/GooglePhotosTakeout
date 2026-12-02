async function fetchUsdExchangeRates(fallback) {
  try {
    const response = await fetch("https://open.er-api.com/v6/latest/USD", {
      redirect: "manual",
      signal: AbortSignal.timeout(5_000),
    });
    if (!response.ok) return fallback;
    const data = await response.json();
    const { JPY, CNY } = data?.rates ?? {};
    if (data?.result === "success" && Number.isFinite(JPY) && JPY > 0 && Number.isFinite(CNY) && CNY > 0) {
      return { JPY, CNY };
    }
  } catch {
    return fallback;
  }
  return fallback;
}

module.exports = { fetchUsdExchangeRates };
