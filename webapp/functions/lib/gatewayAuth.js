const { createHash, timingSafeEqual } = require("node:crypto");

function isGatewayAuthorized(headers, configuredKey) {
  const headerKey = headers["x-api-key"];
  const authorization = headers.authorization;
  const bearerKey = typeof authorization === "string" && authorization.startsWith("Bearer ")
    ? authorization.slice("Bearer ".length)
    : "";
  const candidate = headerKey || bearerKey;
  if (typeof candidate !== "string" || typeof configuredKey !== "string") return false;

  const supplied = candidate.trim();
  const expected = configuredKey.trim();
  if (!supplied || !expected) return false;

  const suppliedHash = createHash("sha256").update(supplied).digest();
  const expectedHash = createHash("sha256").update(expected).digest();
  return timingSafeEqual(suppliedHash, expectedHash);
}

function requirePaymentAdmin(auth, firestoreEmulatorHost = process.env.FIRESTORE_EMULATOR_HOST) {
  const loopback = /^(?:localhost|127\.0\.0\.1|\[::1\]):([1-9][0-9]{0,4})$/.exec(firestoreEmulatorHost || "");
  const firestoreOrigin = !firestoreEmulatorHost ? "https://firestore.googleapis.com" :
    loopback && Number(loopback[1]) <= 65535 ? `http://${firestoreEmulatorHost}` : null;
  return async (request, response, next) => {
    const header = request.headers.authorization;
    const token = typeof header === "string" ? /^Bearer (\S+)$/.exec(header)?.[1] : undefined;
    if (!token || token.length > 8192) {
      return response.status(401).json({ error: "A staff sign-in is required." });
    }
    if (!firestoreOrigin) {
      return response.status(503).json({ error: "Authorization service unavailable." });
    }

    let account;
    try {
      account = await auth.verifyIdToken(token, true);
    } catch (error) {
      if (["auth/argument-error", "auth/invalid-id-token", "auth/id-token-expired",
        "auth/id-token-revoked", "auth/user-disabled", "auth/user-not-found"].includes(error?.code)) {
        return response.status(401).json({ error: "A valid staff sign-in is required." });
      }
      return response.status(503).json({ error: "Authorization service unavailable." });
    }
    if (account.email_verified !== true) {
      return response.status(403).json({ error: "Access denied." });
    }

    // Use the caller's token so Firestore enforces the same role and MFA rules as the website.
    try {
      const access = await fetch(`${firestoreOrigin}/v1/projects/${encodeURIComponent(account.aud)}/databases/(default)/documents/adminApiAccess?pageSize=1`, {
        headers: { Authorization: `Bearer ${token}` },
        redirect: "manual",
        signal: AbortSignal.timeout(5000)
      });
      if (access.status === 401 || access.status === 403) {
        return response.status(access.status).json({ error: "Access denied." });
      }
      if (access.status !== 200) {
        return response.status(503).json({ error: "Authorization service unavailable." });
      }
    } catch {
      return response.status(503).json({ error: "Authorization service unavailable." });
    }
    next();
  };
}

async function findGatewayUser(db, identifier) {
  if (typeof identifier !== "string" || !identifier || identifier.length > 320) return null;

  const users = db.collection("users");
  if (identifier.length <= 128 && !identifier.includes("/") && ![".", ".."].includes(identifier)
      && !/^__.*__$/.test(identifier)) {
    const user = await users.doc(identifier).get();
    if (user.exists) return { id: user.id, data: user.data() };
  }

  if (!identifier.includes("@")) return null;
  const matches = await users.where("email", "==", identifier).limit(1).get();
  if (matches.empty) return null;

  const user = matches.docs[0];
  return { id: user.id, data: user.data() };
}

function limitGatewayActions(db, clock = Date.now) {
  const limit = db.collection("gatewayActionLimits").doc("execute");
  return async (_request, response, next) => {
    let retryAfter;
    try {
      retryAfter = await db.runTransaction(async (transaction) => {
        const previous = (await transaction.get(limit)).data();
        const now = clock();
        const minute = Math.floor(now / 60_000);
        const count = previous?.minute === minute ? previous.count : 0;
        if (count >= 60) return Math.ceil(((minute + 1) * 60_000 - now) / 1000);
        transaction.set(limit, { minute, count: count + 1 });
        return 0;
      });
    } catch {
      return response.status(503).json({ error: "Gateway rate limit unavailable. Try again shortly." });
    }
    if (retryAfter > 0) {
      return response.set("Retry-After", String(retryAfter)).status(429).json({ error: "Too many gateway requests." });
    }
    next();
  };
}

module.exports = { isGatewayAuthorized, requirePaymentAdmin, findGatewayUser, limitGatewayActions };
