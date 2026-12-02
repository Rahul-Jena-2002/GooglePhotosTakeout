async function requireEnabledCheckout(db, res) {
  try {
    const settings = await db.collection("settings").doc("global").get();
    if (settings.data()?.enablePricingAndPayments === true) return true;
    res.status(403).json({ error: "Payments are currently disabled." });
  } catch {
    console.warn("Could not read checkout availability.");
    res.status(503).json({ error: "Checkout is temporarily unavailable." });
  }
  return false;
}

module.exports = { requireEnabledCheckout };
