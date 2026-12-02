import { useEffect, useRef, useState } from "react"
import { readDodoCataloguePrice } from "../../../../functions/lib/dodoCataloguePrice.mjs"
import { PLANS_CONFIG, REGIONS_CONFIG, REGION_DOC_IDS } from "../../../lib/dodo/constants"
import type { DodoRawProduct, PlanCode, RegionCode } from "../../../lib/dodo/types"
import { Button } from "../../ui/button"

type Prices = Record<string, Record<string, unknown>>
type Catalog = { products: DodoRawProduct[]; checkedAt: Date; mode: "test" | "live" }
const tierKeys: Record<PlanCode, string> = {
  recovery_pass: "recovery_pass",
  pro: "pro_lifetime",
  super: "super_lifetime",
}

function amount(value: unknown) {
  if (typeof value !== "number" && (typeof value !== "string" || !value.trim())) return null
  const number = Number(value)
  return Number.isFinite(number) && number >= 0 ? number : null
}

function currency(value: unknown) {
  return typeof value === "string" && /^[A-Z]{3}$/i.test(value) ? value.toUpperCase() : null
}

function formatPrice(value: number, code: string) {
  return new Intl.NumberFormat(undefined, { style: "currency", currency: code }).format(value)
}

export function PaymentPreview({ pricingTiers, productIds, testMode, ready, sourceError, retrySource, loadCatalog }: {
  pricingTiers: Prices
  productIds: Record<string, Record<string, string>>
  testMode: boolean
  ready: boolean
  sourceError: boolean
  retrySource: () => void
  loadCatalog: () => Promise<{ products: DodoRawProduct[]; mode: "test" | "live" }>
}) {
  const [region, setRegion] = useState<RegionCode>("in")
  const [checkout, setCheckout] = useState<PlanCode | null>(null)
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [checking, setChecking] = useState(false)
  const [error, setError] = useState("")
  const checkoutHeading = useRef<HTMLHeadingElement>(null)
  const regionSelect = useRef<HTMLSelectElement>(null)
  const requestVersion = useRef(0)
  const expectedMode = testMode ? "test" : "live"
  const currentCatalog = ready && catalog?.mode === expectedMode ? catalog : null
  const tier = pricingTiers[REGION_DOC_IDS[region]]
  const savedCurrency = currency(tier?.currency_code)

  const plans = PLANS_CONFIG.map(plan => {
    const key = tierKeys[plan.key]
    const savedPlan = tier?.[key] as { current?: unknown } | undefined
    const savedAmount = amount(savedPlan?.current)
    const earlierImport = amount(tier?.[`${key}.current`])
    const productId = productIds[region]?.[plan.key]
    const product = productId ? currentCatalog?.products.find(product => (product?.product_id || product?.id) === productId) : undefined
    const providerPrice = readDodoCataloguePrice(product)
    const display = ready && savedAmount !== null && savedCurrency ? formatPrice(savedAmount, savedCurrency) : null
    let comparison = "Check Dodo to compare"
    if (!ready) comparison = "Awaiting confirmed Firestore data"
    else if (!display) comparison = "Price or currency missing"
    else if (!productId) comparison = "No Dodo product mapped"
    else if (currentCatalog && !product) comparison = "Product absent from Dodo response"
    else if (currentCatalog && !providerPrice) comparison = "Dodo price unavailable"
    else if (providerPrice && providerPrice.currency !== savedCurrency) comparison = "Different currencies. Check conversion separately."
    else if (providerPrice) {
      comparison = savedAmount === providerPrice.amount ? "Matches Dodo" : "Price differs from Dodo"
    }
    return { ...plan, display, comparison, earlierImport: earlierImport !== null && earlierImport !== savedAmount,
      providerPrice: providerPrice ? formatPrice(providerPrice.amount, providerPrice.currency) : null }
  })
  const selected = plans.find(plan => plan.key === checkout)
  useEffect(() => {
    if (checkout) checkoutHeading.current?.focus()
  }, [checkout])

  const checkPrices = async () => {
    const version = ++requestVersion.current
    setChecking(true)
    setError("")
    setCatalog(null)
    try {
      const result = await loadCatalog()
      if (version !== requestVersion.current) return
      if (result.mode !== expectedMode) throw new Error("Dodo returned a different environment. Check the selected credentials.")
      setCatalog({ ...result, checkedAt: new Date() })
    } catch (failure) {
      if (version === requestVersion.current) {
        setError(failure instanceof Error ? failure.message : "Could not read Dodo prices.")
      }
    } finally {
      if (version === requestVersion.current) setChecking(false)
    }
  }

  const retryPrices = () => {
    requestVersion.current += 1
    setChecking(false)
    setCatalog(null)
    setError("")
    regionSelect.current?.focus()
    retrySource()
  }

  return (
    <section aria-labelledby="payment-preview-title" className="mx-auto max-w-5xl space-y-6">
      <header className="border-b border-border pb-5">
        <h2 id="payment-preview-title" className="text-2xl font-semibold tracking-tight">Pricing and checkout preview</h2>
        <p className="mt-2 text-sm text-muted-foreground">Admin preview using saved regional prices. The checkout is a mock and cannot take payment.</p>
      </header>

      <div className="flex flex-wrap items-end gap-4">
        <label className="grid gap-1.5 text-sm font-medium">
          Pricing region
          <select ref={regionSelect} value={region} onChange={event => setRegion(event.target.value as RegionCode)}
            className="min-h-10 rounded-md border border-input bg-background px-3 text-foreground">
            {Object.values(REGIONS_CONFIG).map(option => <option key={option.key} value={option.key}>{option.name}</option>)}
          </select>
        </label>
        <Button type="button" variant="outline" disabled={!ready || checking} onClick={() => void checkPrices()}>
          {checking ? "Checking Dodo…" : `Compare with Dodo (${expectedMode})`}
        </Button>
      </div>
      {ready && error && <p role="alert" className="text-sm text-red-400">{error}</p>}
      {sourceError ? (
        <div className="flex flex-wrap items-center gap-3">
          <p role="alert" className="text-sm text-muted-foreground">Could not load saved prices or product mappings.</p>
          <Button type="button" variant="outline" onClick={retryPrices}>Retry loading prices</Button>
        </div>
      ) : <p role="status" className="text-sm text-muted-foreground">
        {!ready ? "Waiting for saved pricing and product mappings from Firestore."
          : currentCatalog ? `Dodo ${currentCatalog.mode} catalogue checked at ${currentCatalog.checkedAt.toLocaleTimeString()}.`
            : "Compare checks saved prices against Dodo’s base catalogue prices without saving changes."}
      </p>}

      <div className="divide-y divide-border rounded-lg border border-border">
        {plans.map(plan => (
          <div key={plan.key} className="grid gap-3 p-4 sm:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_auto] sm:items-center">
            <div>
              <h3 className="font-semibold">{plan.name}</h3>
              <p className="mt-1 text-sm text-muted-foreground">{plan.desc}</p>
            </div>
            <div>
              <p className="text-lg font-semibold tabular-nums">{plan.display ?? (ready ? "Not configured" : "Price unavailable")}</p>
              <p className="text-sm text-muted-foreground">{plan.providerPrice && `Dodo ${plan.providerPrice} · `}{plan.comparison}</p>
              {ready && plan.earlierImport && <p className="mt-1 text-sm text-muted-foreground">An earlier import saved a different value outside the plan’s price field.</p>}
            </div>
            <Button type="button" variant="outline" onClick={() => setCheckout(plan.key)} aria-pressed={checkout === plan.key}
              aria-label={`Preview checkout for ${plan.name}`}>
              Preview checkout
            </Button>
          </div>
        ))}
      </div>

      {selected && (
        <section aria-labelledby="mock-checkout-title" className="grid gap-5 rounded-lg border border-border bg-background p-5 md:grid-cols-2">
          <div>
            <h3 id="mock-checkout-title" ref={checkoutHeading} tabIndex={-1} className="text-xl font-semibold">Mock checkout</h3>
            <p className="mt-2 text-sm text-muted-foreground">Example payment screen. No billing information is collected.</p>
            <div className="mt-4 space-y-3 text-sm">
              <p><span className="block text-muted-foreground">Billing email</span> customer@example.test</p>
              <p><span className="block text-muted-foreground">Payment method</span> Card ending in 4242</p>
            </div>
          </div>
          <div className="space-y-4 border-t border-border pt-4 md:border-l md:border-t-0 md:pl-5 md:pt-0">
            <h4 className="font-semibold">Order summary</h4>
            <p className="flex flex-wrap justify-between gap-2 text-sm"><span>{selected.name}</span><strong>{selected.display ?? "Price unavailable"}</strong></p>
            <p className="text-sm text-muted-foreground">Taxes, coupons, and final totals aren’t calculated in the preview.</p>
            <Button type="button" disabled className="w-full">Payment disabled in preview</Button>
          </div>
        </section>
      )}
    </section>
  )
}
