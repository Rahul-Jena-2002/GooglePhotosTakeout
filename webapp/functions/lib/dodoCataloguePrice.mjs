const currencies = new Set(Intl.supportedValuesOf("currency"));

export function readDodoCataloguePrice(product) {
  const price = product?.price;
  const details = price && typeof price === "object" ? price : product?.price_detail;
  const rawCurrency = product?.currency ?? details?.currency;
  const currency = typeof rawCurrency === "string" ? rawCurrency.trim().toUpperCase() : "";
  const minorUnits = typeof price === "number" ? price : details?.price ?? details?.amount;
  if (!currencies.has(currency) || !Number.isSafeInteger(minorUnits) || minorUnits < 0) {
    return null;
  }
  const decimals = new Intl.NumberFormat("en", { style: "currency", currency })
    .resolvedOptions().maximumFractionDigits;
  return { amount: minorUnits / 10 ** decimals, currency };
}
