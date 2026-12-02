function calculateUpgradeBasisPoints(paidMinor, paidCurrency, targetMajor, targetCurrency) {
  if (!['USD', 'EUR', 'INR'].includes(paidCurrency) || paidCurrency !== targetCurrency ||
      !Number.isSafeInteger(paidMinor) || paidMinor <= 0 ||
      !Number.isFinite(targetMajor) || targetMajor <= 0) return null;
  return Math.min(9990, Math.max(10, Math.round((paidMinor / 100 / targetMajor) * 10000)));
}

async function reserveUpgradeAttempt(db, userId, clock = Date.now) {
  const attempt = db.collection('checkoutUpgradeLimits').doc(userId);
  return db.runTransaction(async (transaction) => {
    const previous = await transaction.get(attempt);
    const now = clock();
    const nextAllowedAt = previous.data()?.nextAllowedAt ?? 0;
    if (nextAllowedAt > now) {
      return Math.ceil((nextAllowedAt - now) / 1000);
    }
    transaction.set(attempt, { nextAllowedAt: now + 10_000 });
    return 0;
  });
}

module.exports = { calculateUpgradeBasisPoints, reserveUpgradeAttempt };
