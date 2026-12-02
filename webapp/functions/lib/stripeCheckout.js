const PROFILE_URL = "https://takeoutfix.pages.dev/profile";

function stripeCheckoutOptions(account, priceId, allowedPrices) {
  if (typeof priceId !== "string" || !/^price_[A-Za-z0-9]+$/.test(priceId)
      || !allowedPrices?.split(",").some(value => value.trim() === priceId)) {
    return null;
  }
  return {
    payment_method_types: ["card"],
    line_items: [{ price: priceId, quantity: 1 }],
    mode: "payment",
    customer_email: account.email_verified === true ? account.email : undefined,
    client_reference_id: account.uid,
    success_url: PROFILE_URL,
    cancel_url: PROFILE_URL,
    metadata: { userId: account.uid, priceId }
  };
}

module.exports = { stripeCheckoutOptions };
