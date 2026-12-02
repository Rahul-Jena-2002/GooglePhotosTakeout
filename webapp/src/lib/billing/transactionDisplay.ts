const currencies = new Set(Intl.supportedValuesOf("currency"))

type Transaction = {
  amount?: unknown
  currency?: unknown
  paymentMethod?: unknown
  approvedByAdmin?: unknown
  type?: unknown
  status?: unknown
  verifiedPaymentEnvironment?: unknown
}

export function isFreeGrant({ amount, paymentMethod, approvedByAdmin, type }: Transaction) {
  return amount === 0 && Boolean(paymentMethod === "Admin Grant" || approvedByAdmin || type === "ADMIN_GRANT")
}

export function readDodoCharge(transaction: Transaction) {
  const { amount, paymentMethod } = transaction
  const currency = typeof transaction.currency === "string" ? transaction.currency.trim().toUpperCase() : ""
  if (paymentMethod !== "Dodo Payments" || typeof amount !== "number" || !Number.isSafeInteger(amount)
      || amount < 0 || !currencies.has(currency)) {
    return null
  }
  return { currency, minorUnits: BigInt(amount) }
}

export function formatCharge(currency: string, minorUnits: bigint) {
  const formatter = new Intl.NumberFormat("en", { style: "currency", currency, currencyDisplay: "code" })
  const decimals = formatter.resolvedOptions().maximumFractionDigits ?? 0
  const digits = String(minorUnits).padStart(decimals + 1, "0")
  const decimal = decimals ? `${digits.slice(0, -decimals)}.${digits.slice(-decimals)}` : digits
  return { decimal, label: formatter.format(decimal as `${number}`) }
}

export function transactionDisplay(transaction: Transaction) {
  if (isFreeGrant(transaction)) return { amountLabel: "Free grant", canDownloadReceipt: false }
  const charge = readDodoCharge(transaction)
  if (!charge) return { amountLabel: "Amount unavailable", canDownloadReceipt: false }
  return {
    amountLabel: formatCharge(charge.currency, charge.minorUnits).label,
    canDownloadReceipt: transaction.status === "succeeded" && transaction.verifiedPaymentEnvironment === "live",
  }
}

export function transactionEnvironmentLabel(transaction: Transaction) {
  if (isFreeGrant(transaction) || transaction.verifiedPaymentEnvironment === "live") return ""
  return transaction.verifiedPaymentEnvironment === "test" ? "Test payment" : "Payment environment unverified"
}

export function transactionStatusLabel(status: unknown) {
  if (status === "refunded") return "Refund recorded locally"
  return typeof status === "string" && status ? status : "Status unavailable"
}

export function summarizeLiveCharges(transactions: Transaction[]) {
  const totals = new Map<string, bigint>()
  let paidCount = 0
  let unverifiedCount = 0
  for (const transaction of transactions) {
    if (transaction.status !== "succeeded" || transaction.verifiedPaymentEnvironment === "test" || isFreeGrant(transaction)) continue
    const charge = readDodoCharge(transaction)
    if (transaction.verifiedPaymentEnvironment !== "live" || !charge) {
      unverifiedCount += 1
      continue
    }
    if (charge.minorUnits === 0n) continue
    paidCount += 1
    totals.set(charge.currency, (totals.get(charge.currency) ?? 0n) + charge.minorUnits)
  }
  return { totals, paidCount, unverifiedCount }
}

export function summarizeRecentPayments(transactions: (Transaction & { timestamp?: unknown })[], now: number) {
  const day = 24 * 60 * 60 * 1000
  const buckets = Array.from({ length: 6 }, () => [] as Transaction[])
  for (const transaction of transactions) {
    const { timestamp } = transaction
    if (typeof timestamp !== "number" || !Number.isFinite(timestamp) || timestamp >= now) continue
    const index = Math.ceil((now - timestamp) / day) - 1
    buckets[index]?.push(transaction)
  }
  return buckets.map(bucket => {
    const { paidCount, unverifiedCount } = summarizeLiveCharges(bucket)
    return { paidCount, unverifiedCount }
  })
}
