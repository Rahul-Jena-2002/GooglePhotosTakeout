import { doc, runTransaction, type DocumentData, type Firestore } from "firebase/firestore"
import { REGIONS_CONFIG, REGION_DOC_IDS } from "./constants.ts"
import type { PlanCode, RegionCode } from "./types.ts"

const priceFields: Record<PlanCode, string> = {
  recovery_pass: "recovery_pass",
  pro: "pro_lifetime",
  super: "super_lifetime",
}

type ProviderPrice = { amount?: unknown; currency?: unknown }
type MappedPrices = Partial<Record<RegionCode, Partial<Record<PlanCode, ProviderPrice>>>>

export function importedPricePatch(region: RegionCode, prices: MappedPrices[RegionCode], savedCurrency: unknown) {
  const code = typeof savedCurrency === "string" && /^[A-Z]{3}$/i.test(savedCurrency)
    ? savedCurrency.toUpperCase()
    : REGIONS_CONFIG[region].currency
  const patch: Record<string, { current: number }> = {}
  for (const plan of Object.keys(priceFields) as PlanCode[]) {
    const price = prices?.[plan]
    if (typeof price?.amount !== "number" || !Number.isFinite(price.amount) || price.amount <= 0 ||
        typeof price.currency !== "string" || price.currency.toUpperCase() !== code) continue
    patch[priceFields[plan]] = { current: price.amount }
  }
  return Object.keys(patch).length > 0 ? { ...patch, currency_code: code } : null
}

export function saveImportedDodoCatalogue(db: Firestore, testMode: boolean, settings: DocumentData, prices?: MappedPrices) {
  const global = doc(db, "settings", "global")
  const regions = testMode ? [] : (Object.keys(REGIONS_CONFIG) as RegionCode[]).filter(region => prices?.[region])
  return runTransaction(db, async transaction => {
    const settingsSnapshot = await transaction.get(global)
    if ((settingsSnapshot.data()?.dodo_test_mode === true) !== testMode) {
      throw new Error("The Dodo environment changed. Refresh and import the catalogue again.")
    }
    const tiers = await Promise.all(regions.map(region => transaction.get(doc(db, "pricing_tiers", REGION_DOC_IDS[region]))))
    transaction.set(global, settings, { merge: true })
    for (const [index, region] of regions.entries()) {
      const tier = tiers[index]
      const patch = importedPricePatch(region, prices?.[region], tier.data()?.currency_code)
      if (patch) transaction.set(tier.ref, patch, { merge: true })
    }
  })
}
