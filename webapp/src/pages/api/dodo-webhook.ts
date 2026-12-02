export const prerender = false;
import type { APIRoute } from 'astro';
import nodeCrypto from 'node:crypto';
import { env } from 'cloudflare:workers';
import { getGoogleAuthToken } from '../../lib/api/googleServiceAccount';
import { DodoPayments } from 'dodopayments';
import { readTextBody } from '../../lib/api/apiResponse';

// Decrypt sensitive keys stored in Firestore using AES-256-GCM
function decryptFirestoreValue(val: string, mek: string): string {
  if (!val) return "";
  if (!val.startsWith("enc:v1:")) return val;

  try {
    const salt = Buffer.alloc(16); // 16 bytes of zeros
    const key = nodeCrypto.pbkdf2Sync(mek, salt, 100000, 32, "sha256");

    const hex = val.slice(7);
    const combined = Buffer.from(hex, "hex");

    const iv = combined.subarray(0, 12);
    const ciphertextAndTag = combined.subarray(12);
    const tag = ciphertextAndTag.subarray(ciphertextAndTag.length - 16);
    const ciphertext = ciphertextAndTag.subarray(0, ciphertextAndTag.length - 16);

    const decipher = nodeCrypto.createDecipheriv("aes-256-gcm", key, iv);
    decipher.setAuthTag(tag);
    let decrypted = decipher.update(ciphertext, undefined, "utf8");
    decrypted += decipher.final("utf8");
    return decrypted;
  } catch {
    console.error('[dodo-webhook] Webhook secret decryption failed.');
    return "";
  }
}

function verifyWithDodoSdk(rawBody: string, headers: Record<string, string>, secret: string): boolean {
  try {
    const client = new DodoPayments({ bearerToken: "dummy_key", webhookKey: secret });
    client.webhooks.unwrap(rawBody, { headers });
    return true;
  } catch {
    return false;
  }
}

export const POST: APIRoute = async ({ request }) => {
  const webhookHeaders = {
    'webhook-id': request.headers.get('webhook-id') || '',
    'webhook-signature': request.headers.get('webhook-signature') || '',
    'webhook-timestamp': request.headers.get('webhook-timestamp') || '',
  };
  if (Object.values(webhookHeaders).some(value => !value.trim())) {
    return new Response("Missing webhook signature headers", { status: 401 });
  }
  const deliveryTimestamp = webhookHeaders['webhook-timestamp'];
  // Match the installed webhook verifier's five-minute delivery window.
  if (!/^\d+$/.test(deliveryTimestamp) || Math.abs(Math.floor(Date.now() / 1000) - Number(deliveryTimestamp)) > 300) {
    return new Response("Invalid webhook timestamp", { status: 401 });
  }
  try {
    let rawBody: string;
    try {
      rawBody = await readTextBody(request);
    } catch (error) {
      return error instanceof RangeError
        ? new Response('Request body too large', { status: 413 })
        : new Response('Could not read request body', { status: 400 });
    }

    // Retrieve environment variables from Cloudflare context
    let dodoWebhookSecret = (env as any).DODO_WEBHOOK_KEY || import.meta.env.DODO_WEBHOOK_KEY;
    if (dodoWebhookSecret === "dodo-webhook-secret-placeholder") dodoWebhookSecret = "";
    const serviceAccountStr = (env as any).FIREBASE_SERVICE_ACCOUNT || import.meta.env.FIREBASE_SERVICE_ACCOUNT;
    const encryptionKey = (env as any).ENCRYPTION_KEY || import.meta.env.ENCRYPTION_KEY || "";
    let signatureVerified = false;
    if (dodoWebhookSecret) {
      if (!verifyWithDodoSdk(rawBody, webhookHeaders, dodoWebhookSecret)) {
        return new Response("Invalid signature", { status: 401 });
      }
      signatureVerified = true;
    }

    if (!signatureVerified && !encryptionKey) {
      console.error('[dodo-webhook] Webhook secret is unconfigured.');
      return new Response("Webhook secret unconfigured", { status: 500 });
    }

    if (!serviceAccountStr) {
      console.error("Missing FIREBASE_SERVICE_ACCOUNT environment variable.");
      return new Response("Server configuration error", { status: 500 });
    }

    const serviceAccount = JSON.parse(serviceAccountStr);
    const projectId = serviceAccount.project_id || "takeout-fix";
    // Obtain Access Token for Firestore REST API
    const token = await getGoogleAuthToken(serviceAccount);
    const headers = {
      "Content-Type": "application/json",
      "Authorization": `Bearer ${token}`
    };
    const fetchFirestore = (url: string, options?: RequestInit) => fetch(url, {
      ...options, headers, redirect: "manual", signal: AbortSignal.timeout(8000)
    });

    // Backup: If webhook secret is not set in Cloudflare env, fetch and decrypt it from Firestore settings/secure
    if (!dodoWebhookSecret && encryptionKey) {
      try {
        const secureUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/settings/secure`;
        const secureRes = await fetchFirestore(secureUrl);
        if (secureRes.ok) {
          const secureData: any = await secureRes.json();
          const encryptedSecret = secureData.fields?.dodo_webhook_key?.stringValue || "";
          if (encryptedSecret) {
            dodoWebhookSecret = decryptFirestoreValue(encryptedSecret, encryptionKey);
          }
        }
      } catch {
        console.error('[dodo-webhook] Backup webhook secret could not be loaded.');
      }
    }

    // 1. Mandatory Signature Verification (Fail-Closed)
    if (!dodoWebhookSecret || dodoWebhookSecret === "dodo-webhook-secret-placeholder") {
      console.error('[dodo-webhook] Webhook secret is unconfigured.');
      return new Response("Webhook secret unconfigured", { status: 500 });
    }

    if (!signatureVerified && !verifyWithDodoSdk(rawBody, webhookHeaders, dodoWebhookSecret)) {
      return new Response("Invalid signature", { status: 401 });
    }

    const endpointEnvironment: unknown = env.DODO_WEBHOOK_ENVIRONMENT;
    const verifiedPaymentEnvironment = signatureVerified && (endpointEnvironment === "live" || endpointEnvironment === "test")
      ? endpointEnvironment : null;

    // Use the checkout mode only to select the legacy product catalog.
    let checkoutTestMode = false;
    let globalFields: any = null;
    try {
      const globalUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/settings/global`;
      const globalRes = await fetchFirestore(globalUrl);
      if (globalRes.ok) {
        const globalData: any = await globalRes.json();
        globalFields = globalData.fields;
        checkoutTestMode = globalData.fields?.dodo_test_mode?.booleanValue === true;
      }
    } catch {
      console.warn('[dodo-webhook] Payment settings could not be loaded.');
    }
    const isTestMode = verifiedPaymentEnvironment ? verifiedPaymentEnvironment === "test" : checkoutTestMode;

    const payload = JSON.parse(rawBody);
    const { type, data } = payload;
    if (!type || !data) {
      return new Response("Missing type or data", { status: 400 });
    }

    if (type === "payment.succeeded" || type === "payment.failed" || type === "payment.cancelled" || type === "payment.processing") {
      const userId = data.metadata?.userId || data.metadata?.userid || data.metadata?.metadata_userId;
      const plan = data.metadata?.plan || data.metadata?.plankey || data.metadata?.metadata_plan;
      const regionCode = data.metadata?.region || data.metadata?.metadata_region || "t3";

      if (typeof userId !== "string" || !/^[A-Za-z0-9_-]{1,128}$/.test(userId) ||
          !["recovery_pass", "pro", "super"].includes(plan)) {
        return new Response("Invalid payment metadata", { status: 400 });
      }

      const txId = data.payment_id;
      if (typeof txId !== "string" || !/^[A-Za-z0-9_-]{1,256}$/.test(txId)) {
        return new Response("Invalid payment identifier", { status: 400 });
      }
      const documentRoot = `projects/${projectId}/databases/(default)/documents`;
      const txName = `${documentRoot}/transactions/${txId}`;
      const txRead = await fetchFirestore(`https://firestore.googleapis.com/v1/${txName}`);
      if (!txRead.ok && txRead.status !== 404) return new Response("Transaction unavailable", { status: 503 });
      const previous = txRead.ok ? await txRead.json() : null;
      if (previous?.fields?.entitlementApplied?.booleanValue === true) {
        if (previous.fields.uid?.stringValue !== userId || previous.fields.plan?.stringValue !== plan) {
          return new Response("Conflicting payment record", { status: 409 });
        }
        return Response.json({ success: true });
      }

      if (type === "payment.succeeded") {
        const productFields = isTestMode
          ? globalFields?.dodo_products_test?.mapValue?.fields
          : (globalFields?.dodo_products_live?.mapValue?.fields || globalFields?.dodo_products?.mapValue?.fields);
        const expectedProduct = productFields?.[regionCode]?.mapValue?.fields?.[plan]?.stringValue;
        if (typeof expectedProduct !== "string" || !expectedProduct) {
          return new Response("Payment product is not configured", { status: 503 });
        }
        if (!Array.isArray(data.product_cart) || data.product_cart.length !== 1 ||
            data.product_cart[0]?.product_id !== expectedProduct || data.product_cart[0]?.quantity !== 1) {
          return new Response("Payment product does not match the requested plan", { status: 400 });
        }
      }

      const timestamp = Date.now();
      const userEmail = data.customer?.email || "";
      const amount = Number.isSafeInteger(data.total_amount) && data.total_amount >= 0 ? data.total_amount : null;
      const currency = typeof data.currency === "string" && /^[A-Z]{3}$/.test(data.currency) ? data.currency : null;

      // Map event type to transaction status
      let txStatus = "failed";
      if (type === "payment.succeeded") txStatus = "succeeded";
      else if (type === "payment.cancelled") txStatus = "cancelled";
      else if (type === "payment.processing") txStatus = "processing";

      const transaction = {
        name: txName,
        fields: {
          txId: { stringValue: txId },
          uid: { stringValue: userId },
          email: { stringValue: userEmail },
          displayName: { stringValue: userEmail.split("@")[0] || "Dodo Customer" },
          plan: { stringValue: plan },
          amount: amount === null ? { nullValue: null } : { integerValue: String(amount) },
          currency: currency === null ? { nullValue: null } : { stringValue: currency },
          status: { stringValue: txStatus },
          timestamp: { integerValue: String(timestamp) },
          paymentMethod: { stringValue: "Dodo Payments" },
          verifiedPaymentEnvironment: verifiedPaymentEnvironment ? { stringValue: verifiedPaymentEnvironment } : { nullValue: null },
          entitlementApplied: { booleanValue: type === "payment.succeeded" }
        }
      };
      if (previous && type !== "payment.succeeded") return Response.json({ success: true });
      if (previous && typeof previous.updateTime !== "string") {
        return new Response("Transaction version unavailable", { status: 503 });
      }
      const paymentWrite = {
        update: transaction,
        updateMask: { fieldPaths: Object.keys(transaction.fields) },
        currentDocument: previous ? { updateTime: previous.updateTime } : { exists: false }
      };

      let accountWrite;
      if (type === "payment.succeeded") {
        const userName = `${documentRoot}/users/${userId}`;
        const fields: Record<string, { stringValue: string } | { integerValue: string } | { nullValue: null }> = {
          plan: { stringValue: plan },
          updatedAt: { integerValue: String(timestamp) },
          expiresAt: { nullValue: null }
        };
        let currentDocument;

        // Always fetch current user to check for plan downgrade and to get updateTime
        const userRead = await fetchFirestore(`https://firestore.googleapis.com/v1/${userName}`);
        if (!userRead.ok && userRead.status !== 404) return new Response("Account unavailable", { status: 503 });
        const user = userRead.ok ? await userRead.json() : null;
        if (user && typeof user.updateTime !== "string") return new Response("Account version unavailable", { status: 503 });
        currentDocument = user ? { updateTime: user.updateTime } : { exists: false };

        // Plan downgrade prevention: never overwrite a higher-ranked plan with a lower one
        const PLAN_RANK: Record<string, number> = { free: 0, recovery_pass: 1, pro: 2, super: 3 };
        const existingPlan = user?.fields?.plan?.stringValue ?? "free";
        if ((PLAN_RANK[existingPlan] ?? 0) > (PLAN_RANK[plan] ?? 0)) {
          // Existing plan outranks incoming plan — record the transaction but skip plan field update
          console.warn(`[dodo-webhook] Skipping plan downgrade: ${existingPlan} → ${plan} for uid=${userId}`);
          delete (fields as any).plan;
        }

        if (plan === "recovery_pass") {
          const configuredHours = globalFields?.recoveryPassHours;
          const hours = Number(configuredHours?.integerValue ?? configuredHours?.doubleValue);
          const passHours = Number.isFinite(hours) && hours > 0 ? hours : 24;
          const previousExpiry = Number(user?.fields?.expiresAt?.integerValue ?? user?.fields?.expiresAt?.doubleValue);
          const baseTime = Number.isFinite(previousExpiry) ? Math.max(timestamp, previousExpiry) : timestamp;
          fields.expiresAt = { integerValue: String(Math.round(baseTime + passHours * 60 * 60 * 1000)) };
        } else {
          fields.usedBytes = { integerValue: "0" };
          fields.usedFiles = { integerValue: "0" };
        }
        accountWrite = {
          update: { name: userName, fields },
          updateMask: { fieldPaths: Object.keys(fields) },
          currentDocument
        };
      }

      const writes = accountWrite ? [paymentWrite, accountWrite] : [paymentWrite];
      const commit = await fetchFirestore(`https://firestore.googleapis.com/v1/${documentRoot}:commit`, {
        method: "POST",
        body: JSON.stringify({ writes })
      });
      if (!commit.ok) {
        console.warn("[dodo-webhook] Payment commit failed:", commit.status);
        return new Response("Payment could not be recorded. Retry delivery.", { status: 503 });
      }

      // Record analytics only for a newly applied purchase.
      if (type === "payment.succeeded") {
        // 3. Find active campaign → increment currentPurchaseCount → auto-expire if cap hit
        let activeCampaignId: string | null = null;
        try {
          const runQueryUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents:runQuery`;
          const campaignQueryBody = {
            structuredQuery: {
              from: [{ collectionId: "campaigns" }],
              where: {
                compositeFilter: {
                  op: "AND",
                  filters: [
                    {
                      fieldFilter: {
                        field: { fieldPath: "isEnabled" },
                        op: "EQUAL",
                        value: { booleanValue: true }
                      }
                    },
                    {
                      fieldFilter: {
                        field: { fieldPath: "status" },
                        op: "EQUAL",
                        value: { stringValue: "ACTIVE" }
                      }
                    }
                  ]
                }
              },
              limit: 1
            }
          };

          const campRes = await fetchFirestore(runQueryUrl, {
            method: "POST",
            body: JSON.stringify(campaignQueryBody)
          });

          if (campRes.ok) {
            const campResults = await campRes.json() as any[];
            if (Array.isArray(campResults) && campResults.length > 0 && campResults[0].document) {
              const doc = campResults[0].document;
              const parts = doc.name.split("/");
              activeCampaignId = parts[parts.length - 1];
              const activeCampaignData = doc.fields;
              
              const currentCount = parseInt(activeCampaignData.currentPurchaseCount?.integerValue || "0") + 1;
              const maxLimit = activeCampaignData.maxPurchaseLimit?.integerValue ? parseInt(activeCampaignData.maxPurchaseLimit.integerValue) : null;
              
              const updateFields: any = {
                currentPurchaseCount: { integerValue: String(currentCount) }
              };
              let updateMask = "updateMask.fieldPaths=currentPurchaseCount";
              
              if (maxLimit !== null && currentCount >= maxLimit) {
                updateFields.status = { stringValue: "EXPIRED" };
                updateFields.isEnabled = { booleanValue: false };
                updateMask += "&updateMask.fieldPaths=status&updateMask.fieldPaths=isEnabled";
              }
              
              const updateUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/campaigns/${activeCampaignId}?${updateMask}`;
              const updateRes = await fetchFirestore(updateUrl, {
                method: "PATCH",
                body: JSON.stringify({ fields: updateFields })
              });
              if (!updateRes.ok) console.warn('[dodo-webhook] Campaign counter update failed:', updateRes.status);
            }
          }
        } catch {
          console.error('[dodo-webhook] Campaign update could not be completed.');
        }

        // 4. Find matching coupon → increment usedCount
        const discountCode = String(data.discount_code || data.coupon_code || "").toUpperCase();
        let matchedCouponId: string | null = null;
        
        if (discountCode) {
          try {
            const runQueryUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents:runQuery`;
            const couponQueryBody = {
              structuredQuery: {
                from: [{ collectionId: "coupons" }],
                where: {
                  fieldFilter: {
                    field: { fieldPath: "couponCode" },
                    op: "EQUAL",
                    value: { stringValue: discountCode }
                  }
                },
                limit: 1
              }
            };
            
            const coupRes = await fetchFirestore(runQueryUrl, {
              method: "POST",
              body: JSON.stringify(couponQueryBody)
            });
            
            if (coupRes.ok) {
              const coupResults = await coupRes.json() as any[];
              if (Array.isArray(coupResults) && coupResults.length > 0 && coupResults[0].document) {
                const doc = coupResults[0].document;
                const parts = doc.name.split("/");
                matchedCouponId = parts[parts.length - 1];
                const couponData = doc.fields;
                
                const currentUsed = parseInt(couponData.usedCount?.integerValue || "0") + 1;
                
                const updateUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/coupons/${matchedCouponId}?updateMask.fieldPaths=usedCount&updateMask.fieldPaths=updatedAt`;
                const updateBody = {
                  fields: {
                    usedCount: { integerValue: String(currentUsed) },
                    updatedAt: { integerValue: String(timestamp) }
                  }
                };
                
                const updateRes = await fetchFirestore(updateUrl, {
                  method: "PATCH",
                  body: JSON.stringify(updateBody)
                });
                if (!updateRes.ok) console.warn('[dodo-webhook] Coupon counter update failed:', updateRes.status);
              }
            }
          } catch {
            console.error('[dodo-webhook] Coupon update could not be completed.');
          }
        }

        // 5. Create Purchase Log and Admin Activity Log Documents (in parallel)
        const logUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/purchase_logs`;
        const logBody = {
          fields: {
            campaignId: activeCampaignId ? { stringValue: activeCampaignId } : { nullValue: null },
            couponId: matchedCouponId ? { stringValue: matchedCouponId } : { nullValue: null },
            couponCode: discountCode ? { stringValue: discountCode } : { nullValue: null },
            productId: data.product_id ? { stringValue: data.product_id } : { nullValue: null },
            customerEmail: { stringValue: userEmail },
            userId: { stringValue: userId },
            plan: { stringValue: plan },
            regionCode: { stringValue: regionCode },
            amount: amount === null ? { nullValue: null } : { integerValue: String(amount) },
            currency: currency === null ? { nullValue: null } : { stringValue: currency },
            purchasedAt: { integerValue: String(timestamp) },
            dodoPaymentId: { stringValue: txId }
          }
        };

        const activityUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/admin_activity`;
        const activityBody = {
          fields: {
            actorUid: { stringValue: userId },
            actorName: { stringValue: userEmail || "Dodo Customer" },
            actorRole: { stringValue: "USER" },
            action: { stringValue: "PURCHASE" },
            target: { stringValue: plan },
            description: { stringValue: `Purchased ${plan} via Dodo Payments for ${currency} ${amount}${discountCode ? ` using coupon ${discountCode}` : ""}` },
            timestamp: { integerValue: String(timestamp) }
          }
        };

        const [logRes, activityRes] = await Promise.allSettled([
          fetchFirestore(logUrl, { method: "POST", body: JSON.stringify(logBody) }),
          fetchFirestore(activityUrl, { method: "POST", body: JSON.stringify(activityBody) })
        ]);

        if (logRes.status === "rejected" || !logRes.value.ok) {
          console.warn('[dodo-webhook] Purchase log write failed.');
        }
        if (activityRes.status === "rejected" || !activityRes.value.ok) {
          console.warn('[dodo-webhook] Admin activity write failed.');
        }
      }
    }

    return new Response(JSON.stringify({ success: true }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });

  } catch {
    console.error('[dodo-webhook] Event processing could not be completed.');
    return new Response(JSON.stringify({ error: 'Webhook processing failed.' }), {
      status: 500,
      headers: { "Content-Type": "application/json" }
    });
  }
};
