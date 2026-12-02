const firestoreEmulatorHost = process.env.FIRESTORE_EMULATOR_HOST;
const authEmulatorHost = process.env.FIREBASE_AUTH_EMULATOR_HOST;
const hasFirestoreEmulator = Boolean(firestoreEmulatorHost);
const hasAuthEmulator = Boolean(authEmulatorHost);
const emulatorMode = hasFirestoreEmulator && hasAuthEmulator;
if (hasFirestoreEmulator !== hasAuthEmulator
    || (!emulatorMode && process.env.TAKEOUTFIX_ALLOW_LIVE_FIREBASE !== "1")) {
  console.error("Local server requires FIRESTORE_EMULATOR_HOST and FIREBASE_AUTH_EMULATOR_HOST together. To use live Firebase, unset both and explicitly set TAKEOUTFIX_ALLOW_LIVE_FIREBASE=1.");
  process.exit(1);
}
function isLoopbackEmulatorHost(value) {
  const match = /^(?:localhost|127\.0\.0\.1|\[::1\]):([1-9][0-9]{0,4})$/.exec(value);
  return match !== null && Number(match[1]) <= 65535;
}
if (emulatorMode && (!isLoopbackEmulatorHost(firestoreEmulatorHost) || !isLoopbackEmulatorHost(authEmulatorHost))) {
  console.error("Firebase emulator addresses must use localhost, 127.0.0.1, or [::1] with a valid port.");
  process.exit(1);
}
if (emulatorMode && process.env.TAKEOUTFIX_ALLOW_LIVE_PAYMENTS === "1") {
  console.error("Live payments require live Firebase. Unset TAKEOUTFIX_ALLOW_LIVE_PAYMENTS for emulator mode.");
  process.exit(1);
}

const express = require("express");
const admin = require("firebase-admin");
const path = require("path");
const fs = require("fs");
const crypto = require("crypto");
const { requireEnabledCheckout } = require("./lib/checkoutAvailability");
const { isGatewayAuthorized, requirePaymentAdmin, findGatewayUser, limitGatewayActions } = require("./lib/gatewayAuth");
const { requestDodo, fetchDodoCatalogue } = require("./lib/dodoRequest");
const { readDodoCataloguePrice } = require("./lib/dodoCataloguePrice.mjs");
const { fetchUsdExchangeRates } = require("./lib/exchangeRates");
const { hasDodoWebhookEnvelope, verifyDodoWebhook } = require("./lib/verifyDodoWebhook");
const { stripeCheckoutOptions } = require("./lib/stripeCheckout");

// Initialize Firebase Admin SDK
// Priority: serviceAccountKey.json → Application Default Credentials (ADC)
// ADC works when:
//   - GOOGLE_APPLICATION_CREDENTIALS env points to a key file
//   - gcloud auth application-default login has been run
// Explicit projectId prevents "Unable to detect Project Id" error.
const PROJECT_ID = process.env.GCLOUD_PROJECT || process.env.FIREBASE_PROJECT_ID
  || (emulatorMode ? "demo-takeoutfix" : "takeout-fix");
const serviceAccountPath = path.join(__dirname, "serviceAccountKey.json");

if (emulatorMode) {
  admin.initializeApp({ projectId: PROJECT_ID });
  console.log("Firebase Admin SDK using Auth and Firestore emulators.");
} else if (fs.existsSync(serviceAccountPath)) {
  const serviceAccount = require(serviceAccountPath);
  admin.initializeApp({ credential: admin.credential.cert(serviceAccount), projectId: serviceAccount.project_id });
  console.log("✅ Firebase Admin SDK: serviceAccountKey.json");
} else {
  // Falls back to GOOGLE_APPLICATION_CREDENTIALS or gcloud ADC
  admin.initializeApp({ projectId: PROJECT_ID });
  console.log("✅ Firebase Admin SDK: Application Default Credentials (projectId: " + PROJECT_ID + ")");
  if (!process.env.GOOGLE_APPLICATION_CREDENTIALS) {
    console.warn("⚠️  No GOOGLE_APPLICATION_CREDENTIALS set. If Firestore fails, either:");
    console.warn("   1. Download serviceAccountKey.json from Firebase Console → Project Settings → Service Accounts");
    console.warn("   2. Run: gcloud auth application-default login");
  }
}


const { getFirestore } = require("firebase-admin/firestore");
const db = getFirestore();
const authorizePaymentAdmin = requirePaymentAdmin(admin.auth());

// Decrypt sensitive keys stored in Firestore using AES-256-GCM
const decryptFirestoreValue = (val) => {
  if (!val) return "";
  if (!val.startsWith("enc:v1:")) return val;
  
  const mek = process.env.ENCRYPTION_KEY;
  if (!mek) return "";
  
  try {
    const salt = Buffer.alloc(16); // 16 bytes of zeros
    const key = crypto.pbkdf2Sync(mek, salt, 100000, 32, "sha256");

    const hex = val.slice(7);
    const combined = Buffer.from(hex, "hex");

    const iv = combined.subarray(0, 12);
    const ciphertextAndTag = combined.subarray(12);
    const tag = ciphertextAndTag.subarray(ciphertextAndTag.length - 16);
    const ciphertext = ciphertextAndTag.subarray(0, ciphertextAndTag.length - 16);

    const decipher = crypto.createDecipheriv("aes-256-gcm", key, iv);
    decipher.setAuthTag(tag);
    let decrypted = decipher.update(ciphertext, "binary", "utf8");
    decrypted += decipher.final("utf8");
    return decrypted;
  } catch (err) {
    console.error("❌ Failed to decrypt Firestore value.");
    return "";
  }
};

const resolveDodoCredentials = async (db) => {
  let dodoApiKey = process.env.DODO_API_KEY;
  let isTestMode = false;

  if (!dodoApiKey) {
    try {
      const sysDoc = await db.collection("settings").doc("system").get();
      if (sysDoc.exists) {
        const liveKey = decryptFirestoreValue(sysDoc.data().dodo_api_key);
        const testKey = decryptFirestoreValue(sysDoc.data().dodo_test_api_key);

        const globalDoc = await db.collection("settings").doc("global").get();
        const testModeSetting = globalDoc.exists ? globalDoc.data().dodo_test_mode : false;

        if (testModeSetting && testKey) {
          dodoApiKey = testKey;
          isTestMode = true;
        } else if (liveKey) {
          dodoApiKey = liveKey;
          isTestMode = false;
        } else if (testKey) {
          dodoApiKey = testKey;
          isTestMode = true;
        }
      }
    } catch (e) {
      console.error("Failed to read Dodo API key from Firestore.");
    }
  } else {
    isTestMode = dodoApiKey.startsWith("sk_test_") || dodoApiKey.startsWith("test_");
  }

  if (dodoApiKey) {
    if (dodoApiKey.startsWith("sk_test_") || dodoApiKey.startsWith("test_")) {
      isTestMode = true;
    } else if (dodoApiKey.startsWith("sk_live_") || dodoApiKey.startsWith("live_")) {
      isTestMode = false;
    }

    if (dodoApiKey.startsWith("sk_test_")) dodoApiKey = dodoApiKey.substring(8);
    else if (dodoApiKey.startsWith("test_")) dodoApiKey = dodoApiKey.substring(5);
    else if (dodoApiKey.startsWith("sk_live_")) dodoApiKey = dodoApiKey.substring(8);
    else if (dodoApiKey.startsWith("live_")) dodoApiKey = dodoApiKey.substring(5);
  }

  const dodoHost = isTestMode ? "test.dodopayments.com" : "live.dodopayments.com";
  if (dodoApiKey && !isTestMode && process.env.TAKEOUTFIX_ALLOW_LIVE_PAYMENTS !== "1") {
    console.error("Live Dodo credentials are disabled for the local server.");
    return { dodoApiKey: null, dodoHost };
  }
  console.log(`[DodoCredentials] Resolved Host: ${dodoHost}`);
  return { dodoApiKey, dodoHost };
};

const getBackendPlanPriceValue = async (db, planKey, regionKey) => {
  const REGION_DOC_IDS = {
    in: "India",
    cn: "China",
    jp: "Japan",
    eu: "Europe",
    t1: "Tier 1",
    t2: "Tier 2",
    t3: "US (Tier 3)",
    t4: "Tier 4"
  };
  const docId = REGION_DOC_IDS[regionKey];
  if (!docId) throw new Error("Unknown pricing region.");
  let firestoreConfig = null;
  try {
    const tierDoc = await db.collection("pricing_tiers").doc(docId).get();
    if (!tierDoc.exists) throw new Error("Pricing tier is not configured.");
    firestoreConfig = tierDoc.data();
  } catch (err) {
    console.error("Failed to read pricing_tiers.");
    throw err;
  }

  if (!firestoreConfig?.currency_code) throw new Error("Pricing currency is not configured.");
  const recoveryPassPrice = firestoreConfig?.recovery_pass?.current;
  const finalPro = firestoreConfig?.pro_lifetime?.current;
  const finalSuper = firestoreConfig?.super_lifetime?.current;

  // Calculate active campaigns & campaign discounts
  let discountPct = 0;
  try {
    const campaignsSnap = await db.collection("campaigns")
      .where("status", "==", "ACTIVE")
      .where("isEnabled", "==", true)
      .limit(1)
      .get();

    if (!campaignsSnap.empty) {
      const campaignDoc = campaignsSnap.docs[0];
      const campaignData = campaignDoc.data();
      const expirationType = campaignData.expirationType || "NONE";
      const now = Date.now();

      let timeOk = true;
      if ((expirationType === "TIME_ONLY" || expirationType === "BOTH") && campaignData.expirationDateTime) {
        const expMs = campaignData.expirationDateTime.seconds 
          ? campaignData.expirationDateTime.seconds * 1000 
          : new Date(campaignData.expirationDateTime).getTime();
        timeOk = now < expMs;
      }

      let capOk = true;
      if ((expirationType === "PURCHASE_LIMIT_ONLY" || expirationType === "BOTH") && campaignData.maxPurchaseLimit != null) {
        capOk = (campaignData.currentPurchaseCount ?? 0) < campaignData.maxPurchaseLimit;
      }

      if (timeOk && capOk) {
        const targetsSnap = await db.collection("campaigns")
          .doc(campaignDoc.id)
          .collection("targets")
          .where("regionCode", "==", regionKey)
          .where("planCode", "==", planKey)
          .limit(1)
          .get();

        if (!targetsSnap.empty) {
          const targetData = targetsSnap.docs[0].data();
          if (targetData.discountType === "PERCENTAGE") {
            discountPct = Number(targetData.discountValue || 0);
          }
        }
      }
    }
  } catch (err) {
    console.error("Failed to lookup active campaign discount on backend.");
    throw err;
  }

  let basePrice = 0;
  if (planKey === 'recovery_pass') basePrice = recoveryPassPrice;
  else if (planKey === 'pro') basePrice = finalPro;
  else if (planKey === 'super') basePrice = finalSuper;

  return {
    amount: discountPct > 0 ? Number((basePrice * (1 - discountPct / 100)).toFixed(2)) : Number(basePrice),
    currency: firestoreConfig.currency_code
  };
};

const app = express();
const PORT = process.env.PORT || 3000;

app.use(express.json({
  verify: (req, res, buf) => {
    req.rawBody = buf;
  }
}));

// Gateway API key for authenticating local server requests
// Set GATEWAY_API_KEY env var — this is the key you configure in Admin → Keys & Secrets → Gateway API Key
const GATEWAY_API_KEY = process.env.GATEWAY_API_KEY;
if (!GATEWAY_API_KEY) {
  console.error("❌ GATEWAY_API_KEY env variable is required. Set it in your .env file or shell before starting.");
  process.exit(1);
}

app.use((req, res, next) => {
  // Allow specific paths to bypass API key check
  const bypassPaths = [
    "/dodo-webhook",
    "/create-dodo-upgrade-discount",
    "/create-stripe-session",
    "/accept-invite",
    "/decline-invite"
  ];
  
  // Robust path parsing: extract path part, remove query parameters, convert to lowercase, and ignore trailing slash
  const parsedPath = (req.path || "").split("?")[0].toLowerCase().replace(/\/$/, "");
  if (bypassPaths.includes(parsedPath)) {
    return next();
  }

  if (!isGatewayAuthorized(req.headers, GATEWAY_API_KEY)) {
    return res.status(401).json({
      error: "Unauthorized",
      message: "Invalid or missing API key. Please check headers."
    });
  }
  next();
});


// Helper functions
const findUser = (identifier) => findGatewayUser(db, identifier);

const logAdminActivity = async (action, targetUid, description) => {
  try {
    await db.collection("admin_activity").add({
      actorUid: "GEMINI_LOCAL_SERVER",
      actorName: "Gemini AI Studio Local Connector",
      actorRole: "SUPER_ADMIN",
      action: action,
      target: targetUid,
      description: description,
      timestamp: Date.now()
    });
  } catch (error) {
    console.error("Failed to log admin activity.");
  }
};

/**
 * Helper: Query Dodo Payments discounts list by code
 */
const fetchDiscountByCode = (dodoHost, dodoApiKey, code) => {
  return requestDodo(dodoHost, dodoApiKey, "GET", `/discounts?code=${encodeURIComponent(code)}`);
};

// ─────────────────────────────────────────────────────────────────────────────
// Dodo Payments Webhook handler
// ─────────────────────────────────────────────────────────────────────────────
app.post("/dodo-webhook", async (req, res) => {
  if (!hasDodoWebhookEnvelope(req)) {
    return res.status(401).json({ error: "Invalid signature" });
  }
  let webhookSecret = process.env.DODO_WEBHOOK_KEY;

  const endpointEnvironment = process.env.DODO_WEBHOOK_ENVIRONMENT;
  const verifiedPaymentEnvironment = webhookSecret && webhookSecret !== "dodo-webhook-secret-placeholder"
    && (endpointEnvironment === "live" || endpointEnvironment === "test") ? endpointEnvironment : null;

  if (!webhookSecret) {
    try {
      const secureSnap = await db.collection("settings").doc("secure").get();
      if (secureSnap.exists) {
        webhookSecret = decryptFirestoreValue(secureSnap.data().dodo_webhook_key);
      }
    } catch (err) {
      console.error("Failed to read secure settings from Firestore.");
    }
  }

  if (!webhookSecret || webhookSecret === "dodo-webhook-secret-placeholder") {
    console.error("Dodo webhook secret is not configured.");
    return res.status(500).json({ error: "Webhook secret not configured" });
  }
  if (!verifyDodoWebhook(req, webhookSecret)) {
    console.warn("Invalid Dodo webhook signature received.");
    return res.status(401).json({ error: "Invalid signature" });
  }

  const { type, data } = req.body;
  if (!type || !data) {
    return res.status(400).json({ error: "Missing type or data in payload." });
  }

  if (type === "payment.succeeded" || type === "payment.failed" || type === "payment.cancelled" || type === "payment.processing") {
    const userId = data.metadata?.userId || data.metadata?.userid || data.metadata?.metadata_userId;
    const plan = data.metadata?.plan || data.metadata?.plankey || data.metadata?.metadata_plan;
    const regionCode = data.metadata?.region || data.metadata?.metadata_region || "t3";

    if (typeof userId !== "string" || !/^[A-Za-z0-9_-]{1,128}$/.test(userId) ||
        !["recovery_pass", "pro", "super"].includes(plan)) {
      return res.status(400).json({ error: "Invalid payment metadata." });
    }

    try {
      if (type === "payment.succeeded") {
        const globalSnapshot = await db.collection("settings").doc("global").get();
        const globalData = globalSnapshot.exists ? globalSnapshot.data() : null;
        const isTestMode = verifiedPaymentEnvironment ? verifiedPaymentEnvironment === "test" : globalData?.dodo_test_mode === true;
        const productMap = isTestMode
          ? globalData?.dodo_products_test
          : (globalData?.dodo_products_live || globalData?.dodo_products);
        const expectedProduct = productMap?.[regionCode]?.[plan];
        if (typeof expectedProduct !== "string" || !expectedProduct) {
          return res.status(503).json({ error: "Payment product is not configured." });
        }
        if (!Array.isArray(data.product_cart) || data.product_cart.length !== 1 ||
            data.product_cart[0]?.product_id !== expectedProduct || data.product_cart[0]?.quantity !== 1) {
          return res.status(400).json({ error: "Payment product does not match the requested plan." });
        }
      }
      const timestamp = Date.now();
      const txId = data.payment_id;
      if (typeof txId !== "string" || !/^[A-Za-z0-9_-]{1,256}$/.test(txId)) {
        return res.status(400).json({ error: "Invalid payment identifier." });
      }
      const userEmail = data.customer?.email || "";
      const amount = Number.isSafeInteger(data.total_amount) && data.total_amount >= 0 ? data.total_amount : null;
      const currency = typeof data.currency === "string" && /^[A-Z]{3}$/.test(data.currency) ? data.currency : null;
      const discountCode = (data.discount_code || data.coupon_code || "").toUpperCase();

      // Map event type to transaction status
      let txStatus = "failed";
      if (type === "payment.succeeded") txStatus = "succeeded";
      else if (type === "payment.cancelled") txStatus = "cancelled";
      else if (type === "payment.processing") txStatus = "processing";

      if (type !== "payment.succeeded") {
        const transactionRef = db.collection("transactions").doc(txId);
        const existingTx = await transactionRef.get();
        if (!existingTx.exists) {
          await transactionRef.set({
            txId,
            uid: userId,
            email: userEmail,
            displayName: userEmail.split("@")[0] || "Dodo Customer",
            plan,
            amount,
            currency,
            status: txStatus,
            timestamp,
            paymentMethod: "Dodo Payments",
            cardLast4: null,
            verifiedPaymentEnvironment,
            entitlementApplied: false
          });
        }
        return res.status(200).json({ received: true });
      }

      const transactionRef = db.collection("transactions").doc(txId);
      const userRef = db.collection("users").doc(userId);
      const applied = await db.runTransaction(async (transaction) => {
        const payment = await transaction.get(transactionRef);
        if (payment.get("entitlementApplied") === true) {
          if (payment.get("uid") !== userId || payment.get("plan") !== plan) {
            throw new Error("Payment identifier already belongs to a different purchase.");
          }
          return false;
        }

        const profile = await transaction.get(userRef);
        const PLAN_RANK = { free: 0, recovery_pass: 1, pro: 2, super: 3 };
        const existingPlan = profile.get("plan") || "free";
        const canUpgradePlan = (PLAN_RANK[existingPlan] || 0) <= (PLAN_RANK[plan] || 0);

        let accountUpdate;
        if (plan === "recovery_pass") {
          const hours = globalData?.recoveryPassHours;
          const passHours = typeof hours === "number" && Number.isFinite(hours) && hours > 0 ? hours : 24;
          const previousExpiry = profile.get("expiresAt");
          const baseTime = Number.isFinite(previousExpiry) ? Math.max(timestamp, previousExpiry) : timestamp;
          const expiresAt = baseTime + passHours * 60 * 60 * 1000;
          accountUpdate = canUpgradePlan
            ? { plan, expiresAt, updatedAt: timestamp }
            : { updatedAt: timestamp };
        } else {
          accountUpdate = canUpgradePlan
            ? { plan, usedBytes: 0, usedFiles: 0, expiresAt: null, updatedAt: timestamp }
            : { updatedAt: timestamp };
        }

        transaction.set(transactionRef, {
          txId,
          uid: userId,
          email: userEmail,
          displayName: userEmail.split("@")[0] || "Dodo Customer",
          plan,
          amount,
          currency,
          status: "succeeded",
          timestamp,
          paymentMethod: "Dodo Payments",
          cardLast4: null,
          verifiedPaymentEnvironment,
          entitlementApplied: true
        }, { merge: true });
        transaction.set(userRef, accountUpdate, { merge: true });
        return true;
      });

      if (!applied) return res.status(200).json({ received: true });

      // ONLY fulfill campaign/coupon analytics if payment newly applied
      if (type === "payment.succeeded") {

      // 3. Find active campaign → increment currentPurchaseCount → auto-expire if cap hit
      let activeCampaignId = null;
      try {
        const campaignsSnap = await db.collection("campaigns")
          .where("isEnabled", "==", true)
          .where("status", "==", "ACTIVE")
          .limit(1)
          .get();

        if (!campaignsSnap.empty) {
          const campaignDoc = campaignsSnap.docs[0];
          activeCampaignId = campaignDoc.id;
          const campaignRef = db.collection("campaigns").doc(campaignDoc.id);

          await db.runTransaction(async (tx) => {
            const freshSnap = await tx.get(campaignRef);
            if (freshSnap.exists) {
              const newCount = (freshSnap.data().currentPurchaseCount || 0) + 1;
              const maxLimit = freshSnap.data().maxPurchaseLimit;
              const updates = { currentPurchaseCount: newCount };
              if (maxLimit != null && newCount >= maxLimit) {
                updates.status = "EXPIRED";
                updates.isEnabled = false;
                console.log(`Campaign ${campaignDoc.id} auto-expired at limit ${maxLimit}.`);
              }
              tx.update(campaignRef, updates);
            }
          });
          console.log(`Campaign ${campaignDoc.id} purchase count incremented.`);
        }
      } catch (err) {
        console.error("Failed to update campaign purchase count.");
      }

      // 4. Find matching coupon → increment usedCount
      let matchedCouponId = null;
      if (discountCode) {
        try {
          const couponSnap = await db.collection("coupons")
            .where("couponCode", "==", discountCode)
            .limit(1)
            .get();
          if (!couponSnap.empty) {
            const couponDoc = couponSnap.docs[0];
            matchedCouponId = couponDoc.id;
            await db.collection("coupons").doc(couponDoc.id).update({
              usedCount: (couponDoc.data().usedCount || 0) + 1,
              updatedAt: timestamp
            });
          }
        } catch (err) {
          console.error("Failed to update coupon usedCount.");
        }
      }

      // 5. Write to purchase_logs collection
      await db.collection("purchase_logs").add({
        campaignId: activeCampaignId,
        couponId: matchedCouponId,
        couponCode: discountCode || null,
        productId: data.product_id || null,
        customerEmail: userEmail,
        userId,
        plan,
        regionCode,
        amount,
        currency,
        purchasedAt: timestamp,
        dodoPaymentId: txId
      });

      // 6. Admin activity log
      await db.collection("admin_activity").add({
        actorUid: userId,
        actorName: userEmail || "Dodo Customer",
        actorRole: "USER",
        action: "PURCHASE",
        target: plan,
        description: `Purchased ${plan} via Dodo Payments for ${currency} ${amount}${discountCode ? ` using coupon ${discountCode}` : ""}`,
        timestamp
      });
      }
    } catch (err) {
      console.error("Failed to update user license in Firestore.");
      return res.status(500).json({ error: "Database update failure" });
    }
  }

  return res.status(200).json({ received: true });
});

// Route: POST /sync-coupon
app.post("/sync-coupon", authorizePaymentAdmin, limitGatewayActions(db), async (req, res) => {
  const { couponId } = req.body;
  if (!couponId) {
    return res.status(400).json({ error: "couponId is required." });
  }

  try {
    // 1. Get coupon doc via Admin SDK
    const couponSnap = await db.collection("coupons").doc(couponId).get();
    if (!couponSnap.exists) {
      return res.status(404).json({ error: "Coupon not found." });
    }
    const coupon = couponSnap.data();
    const couponCode = coupon.couponCode || "";
    const discountType = coupon.discountType || "PERCENTAGE";
    const discountValue = Number(coupon.discountValue || 0);
    const usageLimit = coupon.usageLimit || null;
    const validUntil = coupon.validUntil
      ? (coupon.validUntil.seconds ? new Date(coupon.validUntil.seconds * 1000).toISOString() : new Date(coupon.validUntil).toISOString())
      : null;

    // 2. Get targets
    const targetsSnap = await db.collection("coupons").doc(couponId).collection("targets").get();
    if (targetsSnap.empty) {
      return res.status(400).json({ error: "No targets defined for this coupon." });
    }

    // 3. Get Dodo product map from settings/global
    const globalSnap = await db.collection("settings").doc("global").get();
    const globalData = globalSnap.exists ? globalSnap.data() : {};
    const isTestMode = globalData.dodo_test_mode === true;
    const dodoProductsMap = isTestMode
      ? (globalData.dodo_products_test || {})
      : (globalData.dodo_products_live || globalData.dodo_products || {});

    // 4. Resolve Dodo API key and host
    const { dodoApiKey, dodoHost } = await resolveDodoCredentials(db);
    if (!dodoApiKey) {
      return res.status(500).json({ error: "Dodo API key not configured. Save it in Admin Settings → Dodo Live API Key or Dodo Test API Key." });
    }
    const results = [];

    for (const targetDoc of targetsSnap.docs) {
      const { regionCode, planCode } = targetDoc.data();
      const targetId = targetDoc.id;
      const productId = dodoProductsMap[regionCode]?.[planCode] || null;

      if (!productId) {
        await db.collection("coupons").doc(couponId).collection("sync_log").add({
          couponId, targetId, regionCode, planCode,
          dodoCouponId: null, syncStatus: "FAILED",
          errorMessage: `No dodo_product found for region=${regionCode} plan=${planCode} in settings/global.dodo_products`,
          syncedAt: Date.now()
        });
        results.push({ regionCode, planCode, status: "FAILED", error: "No product found" });
        continue;
      }

      if (discountType !== "PERCENTAGE") {
        const errorMsg = "Only percentage-based discounts are supported by Dodo Payments currently.";
        await db.collection("coupons").doc(couponId).collection("sync_log").add({
          couponId, targetId, regionCode, planCode,
          dodoCouponId: null, syncStatus: "FAILED",
          errorMessage: errorMsg,
          syncedAt: Date.now()
        });
        results.push({ regionCode, planCode, status: "FAILED", error: errorMsg });
        continue;
      }

      const dodoPayload = JSON.stringify({
        code: couponCode,
        type: "percentage",
        amount: Math.round(Number(discountValue || 0) * 100), // convert percentage to basis points (e.g. 15% -> 1500)
        restricted_to: [productId],
        usage_limit: usageLimit ? Number(usageLimit) : null,
        expires_at: validUntil,
        name: coupon.title || couponCode,
        metadata: { couponId }
      });

      try {
        const dodoResponse = await requestDodo(dodoHost, dodoApiKey, "POST", "/discounts", dodoPayload);

        let parsed = {};
        try { parsed = JSON.parse(dodoResponse.body); } catch (_) { }
        let dodoCouponId = parsed.id || parsed.discount_id || null;
        let isSuccess = dodoResponse.statusCode < 300;
        let errorMessage = isSuccess ? null : `Dodo returned HTTP ${dodoResponse.statusCode}.`;

        // Fallback: If coupon code already exists, fetch its existing ID
        if (!isSuccess && parsed.code === "DISCOUNT_CODE_ALREADY_EXISTS") {
          try {
            const lookupResp = await fetchDiscountByCode(dodoHost, dodoApiKey, couponCode);
            if (lookupResp.statusCode < 300) {
              let lookupData = {};
              try { lookupData = JSON.parse(lookupResp.body); } catch (_) {}
              const list = Array.isArray(lookupData) ? lookupData : (lookupData.items || lookupData.data || []);
              const match = list.find(item => String(item.code).toUpperCase() === String(couponCode).toUpperCase());
              if (match) {
                dodoCouponId = match.id || match.discount_id || null;
                if (dodoCouponId) {
                  isSuccess = true;
                  errorMessage = null;
                }
              }
            }
          } catch (lookupErr) {
            console.error("Failed to query existing discount ID.");
          }
        }

        await db.collection("coupons").doc(couponId).collection("sync_log").add({
          couponId, targetId, regionCode, planCode, productId, dodoCouponId,
          syncStatus: isSuccess ? "SUCCESS" : "FAILED",
          errorMessage,
          syncedAt: Date.now()
        });
        results.push({ regionCode, planCode, productId, dodoCouponId, status: isSuccess ? "SUCCESS" : "FAILED" });
      } catch {
        await db.collection("coupons").doc(couponId).collection("sync_log").add({
          couponId, targetId, regionCode, planCode, productId,
          dodoCouponId: null, syncStatus: "FAILED",
          errorMessage: "Could not sync the discount with Dodo.", syncedAt: Date.now()
        });
        results.push({ regionCode, planCode, productId, status: "FAILED", error: "Could not sync the discount with Dodo." });
      }
    }

    return res.json({ success: true, couponId, results });
  } catch (err) {
    console.error("sync-coupon error.");
    return res.status(500).json({ error: "The gateway request could not be completed." });
  }
});

// Route: POST /create-dodo-upgrade-discount
app.post("/create-dodo-upgrade-discount", async (req, res) => {
  const authHeader = req.headers.authorization || "";
  if (!authHeader.startsWith("Bearer ")) {
    return res.status(401).json({ error: "Missing or invalid authorization header." });
  }

  const idToken = authHeader.split("Bearer ")[1];
  let userId;
  try {
    const decodedToken = await admin.auth().verifyIdToken(idToken);
    userId = decodedToken.uid;
  } catch (err) {
    return res.status(401).json({ error: "Unauthorized ID token." });
  }

  const { targetPlan, region } = req.body || {};
  if (!targetPlan || !region) {
    return res.status(400).json({ error: "targetPlan and region are required." });
  }

  if (targetPlan !== "super") {
    return res.status(400).json({ error: "Invalid targetPlan. Upgrades are only supported to 'super'." });
  }
  if (!['in', 'eu', 't1', 't2', 't3', 't4'].includes(region)) {
    return res.status(409).json({ error: "This region requires manual upgrade review. Please contact support." });
  }

  try {
    if (!await requireEnabledCheckout(db, res)) return;
    // 1. Fetch user data to confirm active plan is pro
    const userDoc = await db.collection("users").doc(userId).get();
    if (!userDoc.exists) {
      return res.status(404).json({ error: "User profile not found." });
    }

    const userData = userDoc.data();
    if (userData.plan !== "pro") {
      return res.status(400).json({ error: "Only users with active 'pro' plan can upgrade to 'super'." });
    }

    const { calculateUpgradeBasisPoints, reserveUpgradeAttempt } = require("./lib/upgradeDiscount");
    const retryAfter = await reserveUpgradeAttempt(db, userId);
    if (retryAfter > 0) {
      return res.set("Retry-After", String(retryAfter)).status(429).json({ error: "Too many upgrade requests. Try again shortly." });
    }

    // 2. Fetch how much they paid for pro
    let amountPaidForPro = 0;
    let purchaseCurrency = "";
    try {
      const logsSnap = await db.collection("purchase_logs")
        .where("userId", "==", userId)
        .where("plan", "==", "pro")
        .orderBy("purchasedAt", "desc")
        .limit(1)
        .get();

      if (!logsSnap.empty && logsSnap.docs[0].data().regionCode === region) {
        amountPaidForPro = Number(logsSnap.docs[0].data().amount);
        purchaseCurrency = logsSnap.docs[0].data().currency;
      }
    } catch (logErr) {
      console.warn("Failed to query previous pro purchases.");
      return res.status(503).json({ error: "Unable to verify your previous purchase. Please try again later." });
    }

    if (!Number.isFinite(amountPaidForPro) || amountPaidForPro <= 0) {
      return res.status(409).json({ error: "No matching purchase record was found. Please contact support." });
    }

    // 3. Fetch current super price
    const pSuper = await getBackendPlanPriceValue(db, "super", region);
    if (!Number.isFinite(pSuper.amount) || pSuper.amount <= 0) {
      return res.status(500).json({ error: "Invalid plan prices retrieved." });
    }

    const basisPoints = calculateUpgradeBasisPoints(amountPaidForPro, purchaseCurrency, pSuper.amount, pSuper.currency);
    if (basisPoints === null) {
      return res.status(409).json({ error: "Purchase and upgrade prices cannot be compared. Please contact support." });
    }

    // 5. Look up Dodo Product ID from settings/global dodo_products mapping
    const globalDoc = await db.collection("settings").doc("global").get();
    const globalData = globalDoc.exists ? globalDoc.data() : {};
    const isTestMode = globalData.dodo_test_mode === true;
    const dodoProductsMap = isTestMode
      ? (globalData.dodo_products_test || {})
      : (globalData.dodo_products_live || globalData.dodo_products || {});
    const productId = dodoProductsMap[region]?.[targetPlan] || null;

    if (!productId) {
      return res.status(400).json({ error: `No product found for region=${region} targetPlan=${targetPlan}.` });
    }

    // 6. Resolve Dodo Credentials
    const { dodoApiKey, dodoHost } = await resolveDodoCredentials(db);
    if (!dodoApiKey) {
      return res.status(500).json({ error: "Dodo API key not configured." });
    }

    // Generate coupon code
    const timestamp = Date.now();
    const shortUid = userId.substring(0, 6).toUpperCase();
    const couponCode = `UPG_PRO_SUP_${shortUid}_${timestamp}`;

    // Calculate expiration: 1 hour from now
    const expiresAt = new Date(Date.now() + 60 * 60 * 1000).toISOString();

    const dodoPayload = JSON.stringify({
      code: couponCode,
      type: "percentage",
      amount: basisPoints,
      restricted_to: [productId],
      usage_limit: 1,
      expires_at: expiresAt,
      name: `Upgrade Pro -> Super (${userId})`,
      metadata: { userId, targetPlan, upgradeType: "pro_to_super" }
    });

    const dodoResponse = await requestDodo(dodoHost, dodoApiKey, "POST", "/discounts", dodoPayload);

    if (dodoResponse.statusCode >= 300) {
      console.error("Dodo discount creation failed:", dodoResponse.statusCode);
      return res.status(dodoResponse.statusCode).json({ error: "Failed to create Dodo discount coupon." });
    }

    return res.json({
      success: true,
      couponCode,
      discountPct: (basisPoints / 100).toFixed(2),
      targetPlan,
      region
    });

  } catch (err) {
    console.error("Dodo upgrade checkout failed.");
    return res.status(500).json({ error: "Unable to create the upgrade discount. Please try again later." });
  }
});

// Route: POST /accept-invite
app.post("/accept-invite", async (req, res) => {
  const authHeader = req.headers.authorization || "";
  if (!authHeader.startsWith("Bearer ")) {
    return res.status(401).json({ error: "Missing or invalid authorization header." });
  }

  const idToken = authHeader.split("Bearer ")[1];
  let userEmail;
  let userId;
  let userName;
  try {
    const decodedToken = await admin.auth().verifyIdToken(idToken, true);
    if (!decodedToken.email_verified || typeof decodedToken.email !== "string") {
      return res.status(403).json({ error: "A verified email address is required." });
    }
    userId = decodedToken.uid;
    userEmail = decodedToken.email;
    userName = decodedToken.name || "Admin User";
  } catch (err) {
    return res.status(401).json({ error: "Unauthorized ID token." });
  }

  const { inviteId } = req.body || {};
  if (typeof inviteId !== "string" || !/^[A-Za-z0-9_-]{1,128}$/.test(inviteId)) {
    return res.status(400).json({ error: "Invalid invitation ID." });
  }

  try {
    const inviteRef = db.collection("adminInvites").doc(inviteId);
    const result = await db.runTransaction(async (tx) => {
      const inviteDoc = await tx.get(inviteRef);
      if (!inviteDoc.exists) {
        return { status: 404, error: "Invitation not found." };
      }

      const invite = inviteDoc.data();
      if (invite.status !== "pending") {
        return { status: 400, error: `This invitation is already ${invite.status}.` };
      }

      if (typeof invite.email !== "string" || invite.email.toLowerCase() !== userEmail.toLowerCase()) {
        return { status: 403, error: "This invitation is for a different email address." };
      }

      const allowedRoles = ["SUPER_ADMIN", "ADMIN", "SUPPORT", "MODERATOR", "DEVELOPER"];
      const role = allowedRoles.includes(invite.role) ? invite.role : null;
      if (!role) {
        return { status: 400, error: "Invalid invitation role." };
      }

      const now = Date.now();
      const expiresAtMs = invite.expiresAt?.seconds ? invite.expiresAt.seconds * 1000 : new Date(invite.expiresAt).getTime();
      if (!Number.isFinite(expiresAtMs) || now >= expiresAtMs) {
        tx.update(inviteRef, { status: "expired" });
        return { status: 400, error: "This invitation has expired (valid for 72 hours)." };
      }

      tx.update(inviteRef, {
        status: "accepted",
        acceptedAt: now,
        acceptedUid: userId
      });
      tx.set(db.collection("admins").doc(userId), {
        uid: userId,
        email: userEmail,
        displayName: userName,
        role,
        status: "online",
        lastSeen: now,
        createdAt: now
      }, { merge: true });
      tx.set(db.collection("users").doc(userId), {
        isAdmin: true
      }, { merge: true });

      return { status: 200 };
    });

    if (result.status !== 200) {
      return res.status(result.status).json({ error: result.error });
    }
    return res.json({ success: true, message: "Invitation accepted successfully." });
  } catch (err) {
    console.error("accept-invite error.");
    return res.status(500).json({ error: "The gateway request could not be completed." });
  }
});

// Route: POST /decline-invite
app.post("/decline-invite", async (req, res) => {
  const authHeader = req.headers.authorization || "";
  if (!authHeader.startsWith("Bearer ")) {
    return res.status(401).json({ error: "Missing or invalid authorization header." });
  }

  const idToken = authHeader.split("Bearer ")[1];
  let userEmail;
  try {
    const decodedToken = await admin.auth().verifyIdToken(idToken, true);
    if (!decodedToken.email_verified || typeof decodedToken.email !== "string") {
      return res.status(403).json({ error: "A verified email address is required." });
    }
    userEmail = decodedToken.email;
  } catch (err) {
    return res.status(401).json({ error: "Unauthorized ID token." });
  }

  const { inviteId } = req.body || {};
  if (typeof inviteId !== "string" || !/^[A-Za-z0-9_-]{1,128}$/.test(inviteId)) {
    return res.status(400).json({ error: "Invalid invitation ID." });
  }

  try {
    const inviteDoc = await db.collection("adminInvites").doc(inviteId).get();
    if (!inviteDoc.exists) {
      return res.status(404).json({ error: "Invitation not found." });
    }

    const invite = inviteDoc.data();
    if (invite.status !== "pending") {
      return res.status(400).json({ error: `This invitation is already ${invite.status}.` });
    }

    if (typeof invite.email !== "string" || invite.email.toLowerCase() !== userEmail.toLowerCase()) {
      return res.status(403).json({ error: "This invitation belongs to a different email address." });
    }

    // Mark invite as declined
    await db.collection("adminInvites").doc(inviteId).update({
      status: "declined",
      declinedAt: Date.now()
    });

    return res.json({ success: true, message: "Invitation declined." });
  } catch (err) {
    console.error("decline-invite error.");
    return res.status(500).json({ error: "The gateway request could not be completed." });
  }
});

// Route: POST /get-dodo-product
app.post("/get-dodo-product", authorizePaymentAdmin, limitGatewayActions(db), async (req, res) => {
  const { productId } = req.body;
  if (!productId) {
    return res.status(400).json({ error: "productId is required." });
  }

  // Read Dodo API key and host
  const { dodoApiKey, dodoHost } = await resolveDodoCredentials(db);
  if (!dodoApiKey) {
    return res.status(500).json({ error: "Dodo API key not configured. Save it in Admin Settings → Dodo Live API Key or Dodo Test API Key." });
  }

  try {
    const dodoResponse = await requestDodo(dodoHost, dodoApiKey, "GET", `/products/${encodeURIComponent(productId)}`);

    if (dodoResponse.statusCode >= 300) {
      return res.status(dodoResponse.statusCode).json({ error: "Dodo API returned an error" });
    }

    const parsed = JSON.parse(dodoResponse.body);
    const currency = parsed.currency || "USD";
    const priceRaw = parsed.price || 0;

    // Convert from lowest denomination to standard unit
    const zeroDecimalCurrencies = ["jpy", "krw", "clp", "vnd"];
    const isZeroDecimal = zeroDecimalCurrencies.includes(currency.toLowerCase());
    const price = isZeroDecimal ? priceRaw : priceRaw / 100;

    return res.json({
      success: true,
      productId: parsed.product_id || parsed.id,
      name: parsed.name,
      price: price,
      currency: currency
    });
  } catch (err) {
    console.error("get-dodo-product error.");
    return res.status(500).json({ error: "The gateway request could not be completed." });
  }
});

// Route: POST /execute
app.post("/execute", limitGatewayActions(db), async (req, res) => {
  const { functionName, arguments: args } = req.body || {};
  if (!functionName) {
    return res.status(400).json({ error: "Missing functionName in request body." });
  }

  try {
    switch (functionName) {
      case "getUserStats": {
        const { emailOrUid } = args || {};
        if (!emailOrUid) return res.status(400).json({ error: "Argument 'emailOrUid' is required." });

        const user = await findUser(emailOrUid);
        if (!user) return res.status(404).json({ error: `User '${emailOrUid}' not found.` });

        const usedBytes = Math.max(user.data.usedBytes || 0, user.data.totalBytesProcessed || 0, user.data.lifetimeBytes || 0);
        const usedFiles = Math.max(user.data.totalFilesProcessed || 0, user.data.usedFiles || 0, user.data.lifetimeFiles || 0);

        return res.json({
          uid: user.id,
          email: user.data.email,
          displayName: user.data.displayName || "Unknown",
          plan: user.data.plan || "free",
          suspended: !!user.data.suspended,
          usedBytes: usedBytes,
          usedFiles: usedFiles,
          rawTelemetry: {
            usedBytes: user.data.usedBytes || 0,
            usedFiles: user.data.usedFiles || 0,
            totalBytesProcessed: user.data.totalBytesProcessed || 0,
            totalFilesProcessed: user.data.totalFilesProcessed || 0
          },
          sessionCount: (user.data.sessionIds || []).length
        });
      }

      case "updateUserPlan": {
        const { emailOrUid, newPlan } = args || {};
        if (!emailOrUid || !newPlan) return res.status(400).json({ error: "Arguments required." });

        const validPlans = ["free", "recovery_pass", "pro", "super"];
        if (!validPlans.includes(newPlan.toLowerCase())) {
          return res.status(400).json({ error: "Invalid plan." });
        }

        const user = await findUser(emailOrUid);
        if (!user) return res.status(404).json({ error: "User not found." });

        const planNormalized = newPlan.toLowerCase();
        await db.collection("users").doc(user.id).update({
          plan: planNormalized,
          usedBytes: 0,
          usedFiles: 0
        });

        const transactionId = `TXN-ADM-${Date.now()}`;
        await db.collection("transactions").doc(transactionId).set({
          uid: user.id,
          email: user.data.email,
          amount: 0,
          currency: "INR",
          status: "SUCCESS",
          plan: planNormalized,
          type: "ADMIN_GRANT",
          timestamp: Date.now()
        });

        await logAdminActivity("UPDATE_PLAN", user.id, `Plan updated to ${planNormalized} via Gemini local connector.`);

        return res.json({ success: true, plan: planNormalized, transactionId });
      }

      case "toggleUserSuspension": {
        const { emailOrUid, suspend } = args || {};
        if (!emailOrUid || suspend === undefined) return res.status(400).json({ error: "Arguments required." });

        const user = await findUser(emailOrUid);
        if (!user) return res.status(404).json({ error: "User not found." });

        const isSuspended = !!suspend;
        await db.collection("users").doc(user.id).update({ suspended: isSuspended });
        await logAdminActivity(isSuspended ? "SUSPEND_USER" : "UNSUSPEND_USER", user.id, `User suspension set to ${isSuspended}`);

        return res.json({ success: true, suspended: isSuspended });
      }

      case "getSupportTickets": {
        const { status } = args || {};
        let query = db.collection("tickets");
        if (status) query = query.where("status", "==", status.toUpperCase());

        const ticketDocs = await query.orderBy("timestamp", "desc").limit(20).get();
        const tickets = [];
        ticketDocs.forEach(doc => tickets.push({ id: doc.id, ...doc.data() }));
        return res.json({ count: tickets.length, tickets });
      }

      case "replyToTicket": {
        const { ticketId, replyText, resolve } = args || {};
        if (!ticketId || !replyText) return res.status(400).json({ error: "Arguments required." });

        const ticketDoc = await db.collection("tickets").doc(ticketId).get();
        if (!ticketDoc.exists) return res.status(404).json({ error: "Ticket not found." });

        const status = resolve ? "RESOLVED" : "ANSWERED";
        await db.collection("tickets").doc(ticketId).update({
          response: replyText,
          status: status,
          repliedAt: Date.now()
        });
        await logAdminActivity("REPLY_TICKET", ticketDoc.data().uid, `Replied to ticket ${ticketId}. Status: ${status}`);

        return res.json({ success: true, status });
      }

      default:
        return res.status(404).json({ error: `Function ${functionName} not found.` });
    }
  } catch (error) {
    console.error("Error executing action.");
    return res.status(500).json({ error: "The gateway request could not be completed." });
  }
});

app.post("/sync-dodo-prices", authorizePaymentAdmin, limitGatewayActions(db), async (req, res) => {
  // Resolve Dodo API Key and Host
  let { dodoApiKey, dodoHost } = await resolveDodoCredentials(db);
  if (req.body && req.body.dodoApiKey) {
    dodoApiKey = String(req.body.dodoApiKey).trim();
    const isTestKey = dodoApiKey.startsWith("test_") || dodoApiKey.startsWith("sk_test_");
    dodoHost = isTestKey || req.body.testMode ? "test.dodopayments.com" : "live.dodopayments.com";
  }

  if (dodoHost === "live.dodopayments.com" && process.env.TAKEOUTFIX_ALLOW_LIVE_PAYMENTS !== "1") {
    return res.status(403).json({ error: "Live Dodo access is disabled for the local server." });
  }

  if (!dodoApiKey) {
    return res.status(500).json({ error: "Dodo API key not configured. Save it in Admin Settings → Dodo Live API Key or Dodo Test API Key." });
  }

  const envMode = dodoHost && typeof dodoHost === "string" && dodoHost.includes("test.") ? "test" : "live";

  // ACTION 1: fetch_products
  if (req.body && req.body.action === "fetch_products") {
    let rawProducts;
    try {
      rawProducts = await fetchDodoCatalogue(dodoHost, dodoApiKey);
    } catch {
      return res.status(502).json({ error: "Could not load the Dodo product catalogue." });
    }
    const REGIONS = ["in", "cn", "jp", "eu", "t1", "t2", "t3", "t4"];
    const mappedProducts = {};
    const mappedPrices = {};
    REGIONS.forEach(r => { mappedProducts[r] = {}; mappedPrices[r] = {}; });

    rawProducts.forEach(p => {
      const pId = p.product_id || p.id;
      if (!pId) return;
      const name = (p.name || "").toLowerCase();
      let plan = name.includes("super") ? "super" : name.includes("recovery") ? "recovery_pass" : name.includes("pro") ? "pro" : null;
      let region = name.includes("india") ? "in" : name.includes("europe") ? "eu" : name.includes("japan") ? "jp" : name.includes("china") ? "cn" : null;
      const price = readDodoCataloguePrice(p);

      if (plan && region) {
        mappedProducts[region][plan] = pId;
        mappedPrices[region][plan] = price;
      } else if (plan) {
        REGIONS.forEach(r => {
          if (!mappedProducts[r][plan]) {
            mappedProducts[r][plan] = pId;
            mappedPrices[r][plan] = price && { ...price, isUniversal: true };
          }
        });
      }
    });

    return res.json({ success: true, count: rawProducts.length, envMode, mappedProducts, mappedPrices });
  }

  const { regionCode, prices, currency } = req.body || {};
  let currencyCode = (currency || "INR").toUpperCase();

  if (!regionCode || !prices || typeof prices !== "object") {
    return res.status(400).json({ error: "regionCode and prices object are required." });
  }

  // Auto-calculate to USD for JPY and CNY regions since Dodo doesn't support JPY/CNY
  let finalPrices = { ...prices };
  if (regionCode === "jp" || regionCode === "cn") {
    currencyCode = "USD";
    const rates = await fetchUsdExchangeRates({ JPY: 150, CNY: 7.25 });
    const rate = regionCode === "jp" ? rates.JPY : rates.CNY;
    for (const plan of Object.keys(finalPrices)) {
      const val = finalPrices[plan];
      if (val !== null && typeof val === "object") {
        finalPrices[plan] = {
          ...val,
          amount: Number((Number(val.amount) / rate).toFixed(2))
        };
      } else {
        finalPrices[plan] = Number((Number(val) / rate).toFixed(2));
      }
    }
  }

  // Load product ID map from Firestore
  let dodoProductsMap = {};
  try {
    const globalDoc = await db.collection("settings").doc("global").get();
    const globalData = globalDoc.exists ? globalDoc.data() : {};
    const isTestMode = envMode === "test";
    dodoProductsMap = isTestMode
      ? (globalData.dodo_products_test || {})
      : (globalData.dodo_products_live || globalData.dodo_products || {});
  } catch (e) {
    return res.status(500).json({ error: "Failed to read pricing settings." });
  }

  const results = [];
  const now = Date.now();
  const updatedProductIds = {};

  const patchProductPrice = (productId, amountMinor, dodoCfg = {}) => {
    const payload = JSON.stringify({
      price: {
        type: "one_time_price",
        currency: currencyCode,
        price: amountMinor,
        tax_inclusive:            dodoCfg.tax_inclusive            ?? true,
        discount:                 dodoCfg.discount                 ?? 0,
        purchasing_power_parity:  dodoCfg.purchasing_power_parity  ?? false,
        pay_what_you_want:        dodoCfg.pay_what_you_want        ?? false,
        suggested_price:          dodoCfg.suggested_price          ?? null
      }
    });
    return requestDodo(dodoHost, dodoApiKey, "PATCH", `/products/${encodeURIComponent(productId)}`, payload);
  };

  const createProductDodo = (name, amountMinor) => {
    const payload = JSON.stringify({
      name,
      tax_category: "digital_products",
      price: {
        type: "one_time_price",
        currency: currencyCode,
        price: amountMinor,
        discount: 0,
        tax_inclusive: true
      }
    });
    return requestDodo(dodoHost, dodoApiKey, "POST", "/products", payload);
  };

  for (const [planCode, priceVal] of Object.entries(finalPrices)) {
    try {
      let productId = req.body.productIds?.[planCode] || dodoProductsMap?.[regionCode]?.[planCode] || null;
      const isObj = priceVal !== null && typeof priceVal === "object";
      const rupees = Number(isObj ? priceVal.amount : priceVal);
      if (!isFinite(rupees) || rupees <= 0) {
        results.push({ planCode, productId, status: "FAILED", error: `Invalid amount: ${rupees}` });
        continue;
      }
      const amountMinor = Math.round(rupees * 100);
      const dodoCfg = isObj ? priceVal : {};

      let isSuccess = false;
      let apiResp = null;
      let actionTaken = "NONE";

      if (productId) {
        apiResp = await patchProductPrice(productId, amountMinor, dodoCfg);
        if (apiResp.statusCode < 300) {
          isSuccess = true;
          actionTaken = "PATCHED";
        }
      }

      if (!isSuccess && (!productId || apiResp?.statusCode === 404)) {
        const planName = planCode === "recovery_pass" ? "Recovery Pass" : planCode === "pro" ? "Pro Lifetime" : "Super Lifetime";
        const prodName = `TakeoutFix ${planName} — ${regionCode.toUpperCase()}`;
        const createRes = await createProductDodo(prodName, amountMinor);
        apiResp = createRes;
        if (createRes.statusCode < 300) {
          try {
            const parsedCreate = JSON.parse(createRes.body);
            productId = parsedCreate.product_id || parsedCreate.id;
            updatedProductIds[planCode] = productId;
            isSuccess = true;
            actionTaken = "CREATED";
          } catch (_) {}
        }
      }

      results.push({
        planCode,
        productId,
        currency: currencyCode,
        amountMinor,
        actionTaken,
        status: isSuccess ? "SUCCESS" : "FAILED",
        response: apiResp ? `Dodo returned HTTP ${apiResp.statusCode}.` : "No Dodo response was received."
      });
    } catch (e) {
      results.push({ planCode, status: "FAILED", error: "Could not sync the price with Dodo." });
    }
  }

  // Log to Firestore
  try {
    await db.collection("price_sync_logs").add({ regionCode, currency: currencyCode, prices: finalPrices, results, syncedAt: now });
  } catch (e) {
    console.warn("Failed to write price_sync_logs.");
  }

  return res.json({ success: true, regionCode, currency: currencyCode, results, updatedProductIds });
});

// Route: POST /create-stripe-session
app.post("/create-stripe-session", async (req, res) => {
  const auth = /^Bearer (\S+)$/.exec(req.headers.authorization || "");
  if (!auth) return res.status(401).json({ error: "Sign in before starting checkout." });

  let account;
  try {
    account = await admin.auth().verifyIdToken(auth[1], true);
  } catch {
    return res.status(401).json({ error: "Sign in before starting checkout." });
  }

  try {
    if (!await requireEnabledCheckout(db, res)) return;
    const options = stripeCheckoutOptions(account, req.body?.priceId, process.env.STRIPE_CHECKOUT_PRICE_IDS);
    if (!options) return res.status(400).json({ error: "This checkout price is unavailable." });
    let stripeKey = process.env.STRIPE_SECRET_KEY;
    if (!stripeKey) {
      try {
        const sysSnap = await db.collection("settings").doc("system").get();
        if (sysSnap.exists) {
          stripeKey = decryptFirestoreValue(sysSnap.data().stripe_secret_key);
        }
      } catch (e) {
        console.error("Failed to read stripe_secret_key.");
      }
    }

    if (!stripeKey) {
      return res.status(503).json({ error: "Stripe is not configured for local checkout." });
    }
    if (!/^(sk_test_|rk_test_)/.test(stripeKey) && process.env.TAKEOUTFIX_ALLOW_LIVE_PAYMENTS !== "1") {
      return res.status(403).json({ error: "Live Stripe access is disabled for the local server." });
    }

    let stripe;
    try {
      stripe = require("stripe")(stripeKey);
    } catch (e) {
      return res.status(503).json({ error: "Stripe checkout is unavailable: the Stripe package is not installed." });
    }

    const session = await stripe.checkout.sessions.create(options);

    return res.json({ success: true, url: session.url });
  } catch (err) {
    console.error("Failed to create Stripe session.");
    return res.status(500).json({ error: "The gateway request could not be completed." });
  }
});

const server = app.listen(PORT, "127.0.0.1", () => {
  console.log(`\n======================================================`);
  console.log(`🚀 TakeoutFix Local Gemini Connector is running!`);
  console.log(`📡 Local server listening on http://127.0.0.1:${server.address().port}`);
  console.log(`🔒 Gateway API Key required for requests (x-api-key header).`);
  console.log(`   → Configure this key in Admin → Keys & Secrets → Gateway API Key`);
  console.log(`======================================================\n`);
  console.log(`To expose this server to Google AI Studio for free:`);
  console.log(`1. Install ngrok (https://ngrok.com) or use localtunnel`);
  console.log(`2. Run: ngrok http 3000`);
  console.log(`3. Copy the generated HTTPS URL (e.g. https://xxxx.ngrok-free.app)`);
  console.log(`4. Configure Google AI Studio tool call webhook URL to:`);
  console.log(`   https://xxxx.ngrok-free.app/execute`);
  console.log(`======================================================\n`);
});
