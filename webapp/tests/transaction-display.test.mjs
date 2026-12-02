import { test } from 'node:test'
import assert from 'node:assert/strict'
import { formatCharge, summarizeLiveCharges, summarizeRecentPayments, transactionDisplay, transactionEnvironmentLabel, transactionStatusLabel } from '../src/lib/billing/transactionDisplay.ts'

const payment = { paymentMethod: 'Dodo Payments', status: 'succeeded', verifiedPaymentEnvironment: 'live' }

test('counts live payments in nonoverlapping 24-hour dashboard windows', () => {
  const now = Date.UTC(2026, 10, 26)
  const day = 86_400_000
  const charge = { ...payment, amount: 1999, currency: 'USD' }
  const recent = summarizeRecentPayments([
    { ...charge, timestamp: now - day },
    { ...charge, timestamp: now - day - 1 },
    { ...charge, timestamp: now - 6 * day },
    { ...charge, timestamp: now - 6 * day - 1 },
    { ...charge, timestamp: now + 1 },
    { ...charge, timestamp: String(now - 1) },
    { ...charge, timestamp: now - 1, verifiedPaymentEnvironment: 'test' },
    { ...charge, timestamp: now - 1, verifiedPaymentEnvironment: undefined, envMode: 'live' },
    { ...charge, timestamp: now - 1, status: 'refunded' },
    { ...charge, timestamp: now - 1, amount: 0, paymentMethod: 'Admin Grant' },
  ], now)
  assert.deepEqual(recent.map(window => window.paidCount), [1, 1, 0, 0, 0, 1])
  assert.deepEqual(recent.map(window => window.unverifiedCount), [1, 0, 0, 0, 0, 0])
})

test('identifies locally recorded refunds and unknown statuses', () => {
  assert.equal(transactionStatusLabel('refunded'), 'Refund recorded locally')
  assert.equal(transactionStatusLabel('succeeded'), 'succeeded')
  assert.equal(transactionStatusLabel(undefined), 'Status unavailable')
})

test('adds only verified live charges within each currency', () => {
  const live = { ...payment, verifiedPaymentEnvironment: 'live' }
  const { totals, paidCount, unverifiedCount } = summarizeLiveCharges([
    { ...live, amount: 1999, currency: 'USD' },
    { ...live, amount: 1, currency: 'usd' },
    { ...live, amount: 250, currency: 'JPY' },
    { ...live, amount: 0, currency: 'USD' },
    { ...live, amount: 1500, currency: 'USD', verifiedPaymentEnvironment: 'test' },
    { ...payment, amount: 1500, currency: 'USD', verifiedPaymentEnvironment: undefined },
    { ...live, amount: 1500, currency: 'USD', status: 'failed' },
    { ...live, amount: 1500, currency: 'USD', status: 'refunded' },
    { ...live, amount: 1500 },
    { amount: 0, status: 'succeeded', paymentMethod: 'Admin Grant' },
  ])
  assert.deepEqual([...totals], [['USD', 2000n], ['JPY', 250n]])
  assert.equal(paidCount, 3)
  assert.equal(unverifiedCount, 2)
  assert.equal(formatCharge('USD', totals.get('USD')).decimal, '20.00')
  assert.equal(formatCharge('JPY', totals.get('JPY')).decimal, '250')
})

test('formats Dodo amounts in the currency used for the charge', () => {
  for (const [currency, amount, expected] of [
    ['usd', 1999, 'USD 19.99'],
    ['INR', 1050, 'INR 10.50'],
    ['JPY', 1200, 'JPY 1,200'],
    ['KWD', 1200, 'KWD 1.200'],
    ['USD', Number.MAX_SAFE_INTEGER, 'USD 90,071,992,547,409.91'],
  ]) {
    const result = transactionDisplay({ ...payment, currency, amount })
    assert.equal(result.amountLabel.replace(/\s/g, ' '), expected)
    assert.equal(result.canDownloadReceipt, true)
  }
})

test('offers a receipt only for a confirmed payment with a known amount', () => {
  for (const fields of [
    { amount: -1 }, { amount: 10.5 }, { amount: '1999' }, { amount: Infinity },
    { currency: undefined }, { currency: 'ZZZ' }, { paymentMethod: undefined },
  ]) {
    assert.deepEqual(transactionDisplay({ ...payment, currency: 'USD', amount: 1999, ...fields }), {
      amountLabel: 'Amount unavailable', canDownloadReceipt: false,
    })
  }
  for (const status of ['processing', 'failed', 'refunded', undefined]) {
    assert.equal(transactionDisplay({ ...payment, currency: 'USD', amount: 1999, status }).canDownloadReceipt, false)
  }
  for (const [verifiedPaymentEnvironment, label] of [['test', 'Test payment'], [undefined, 'Payment environment unverified'], ['unknown', 'Payment environment unverified']]) {
    const record = { ...payment, currency: 'USD', amount: 1999, verifiedPaymentEnvironment }
    assert.equal(transactionDisplay(record).canDownloadReceipt, false)
    assert.equal(transactionDisplay(record).amountLabel.replace(/\s/g, ' '), 'USD 19.99')
    assert.equal(transactionEnvironmentLabel(record), label)
  }
  assert.equal(transactionEnvironmentLabel(payment), '')
  assert.equal(transactionEnvironmentLabel({ type: 'ADMIN_GRANT', amount: 0 }), '')
  assert.deepEqual(transactionDisplay({ type: 'ADMIN_GRANT', amount: 0, status: 'SUCCESS' }), {
    amountLabel: 'Free grant', canDownloadReceipt: false,
  })
  assert.equal(transactionDisplay({ ...payment, currency: 'USD', amount: 0 }).amountLabel.replace(/\s/g, ' '), 'USD 0.00')
})
