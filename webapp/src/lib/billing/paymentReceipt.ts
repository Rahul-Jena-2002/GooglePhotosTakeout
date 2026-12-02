import { transactionDisplay } from "./transactionDisplay.ts"

type ReceiptTransaction = Parameters<typeof transactionDisplay>[0] & {
  id?: string
  txId?: string
  timestamp?: number
  displayName?: string
  email?: string
  plan?: string
}

const planLabels = new Map([
  ["free", "Free"],
  ["recovery_pass", "Recovery Pass"],
  ["pro", "Pro"],
  ["super", "Super"],
])

export function billingPlanLabel(plan: string) {
  return planLabels.get(plan) ?? plan
}

export function paymentReceipt(tx: ReceiptTransaction) {
  const { amountLabel, canDownloadReceipt } = transactionDisplay(tx)
  const receiptId = typeof tx.txId === "string" && tx.txId ? tx.txId : tx.id
  if (!canDownloadReceipt || typeof receiptId !== "string" || !receiptId) return null

  const date = new Date(tx.timestamp ?? NaN)
  const plan = tx.plan ? billingPlanLabel(tx.plan) : ""
  const lines = [
    "TAKEOUTFIX PAYMENT RECEIPT",
    `Receipt ID: ${receiptId}`,
    Number.isFinite(date.getTime()) ? `Date: ${date.toLocaleString("en-IN")}` : "",
    tx.displayName ? `Name: ${tx.displayName}` : "",
    tx.email ? `Email: ${tx.email}` : "",
    `Billing item: TakeoutFix${plan ? " " + plan : ""}`,
    `Payment method: ${tx.paymentMethod}`,
    "Status: Succeeded",
    `Total charged: ${amountLabel}`,
  ]
  return {
    filename: `Receipt-${receiptId.replace(/[^a-zA-Z0-9_-]/g, "_")}.txt`,
    text: lines.filter(Boolean).join("\n") + "\n",
  }
}

export function downloadPaymentReceipt(tx: ReceiptTransaction) {
  const receipt = paymentReceipt(tx)
  if (!receipt) return

  const url = URL.createObjectURL(new Blob([receipt.text], { type: "text/plain;charset=utf-8" }))
  const link = document.createElement("a")
  link.href = url
  link.download = receipt.filename
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 0)
}
