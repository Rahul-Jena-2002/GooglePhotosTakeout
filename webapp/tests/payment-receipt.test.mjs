import { test } from 'node:test'
import assert from 'node:assert/strict'
import { paymentReceipt } from '../src/lib/billing/paymentReceipt.ts'

const payment = {
  id: 'fallback-id',
  txId: 'pay-example',
  amount: 1999,
  currency: 'USD',
  paymentMethod: 'Dodo Payments',
  status: 'succeeded',
  verifiedPaymentEnvironment: 'live',
  plan: 'recovery_pass',
}

test('builds a receipt with the customer currency, plan label, and a stable filename', () => {
  const receipt = paymentReceipt(payment)
  assert.equal(receipt.filename, 'Receipt-pay-example.txt')
  assert.match(receipt.text, /^Billing item: TakeoutFix Recovery Pass$/m)
  assert.match(receipt.text, /^Total charged: USD\s19\.99$/m)
  assert.doesNotMatch(receipt.text, /undefined|Invalid Date/)
  assert.equal(paymentReceipt({ ...payment, txId: undefined }).filename, 'Receipt-fallback-id.txt')
  assert.equal(paymentReceipt({ ...payment, txId: 100 }).filename, 'Receipt-fallback-id.txt')
})

test('does not build receipts without confirmed live payment details', () => {
  for (const fields of [
    { amount: 0, paymentMethod: 'Admin Grant' },
    { status: 'failed' },
    { status: 'refunded' },
    { verifiedPaymentEnvironment: 'test' },
    { verifiedPaymentEnvironment: undefined, envMode: 'live' },
    { verifiedPaymentEnvironment: 'unknown' },
    { currency: undefined },
    { id: undefined, txId: undefined },
  ]) assert.equal(paymentReceipt({ ...payment, ...fields }), null)
})
