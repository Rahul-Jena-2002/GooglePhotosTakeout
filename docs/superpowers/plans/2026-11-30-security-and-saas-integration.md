# TakeoutFix Security Hardening & Enterprise SaaS Integration Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remediate all confirmed security vulnerabilities across both apps and wire full Option 1 tiered SaaS enforcement (web + Java) with a single Firestore source of truth, all controlled by `enablePricingAndPayments`.

**Architecture:** Firestore is the single source of truth for plans, quotas, features, sessions and purchase history. Web (Cloudflare Workers + Firebase Functions) and Java (desktop) both read the same `settings/global`, `pricing_tiers`, `users/{uid}` and `recoveries` collections. The `enablePricingAndPayments` boolean in `settings/global` toggles enforcement globally. All plan mutations go server-side only (Admin SDK or service account JWT).

**Tech Stack:** Astro + React (web), Cloudflare Workers (API endpoints), Firebase Admin SDK (Functions), Java 17 + JavaFX (desktop), Firestore REST API (Java → Firestore), Maven (Java build).

**Spec:** `docs/superpowers/plans/2026-11-30-security-and-saas-integration.md` (this file) + full audit findings in conversation `2cf6374d-258f-4e35-9c20-219129092ec7`.

## Global Constraints

- Ponytail by default: minimum viable diff, no speculative abstractions, YAGNI.
- Never claim fixed without running verification commands and reading output.
- Structural changes (cross-module) require Graphify consult per AGENTS.md.
- No new npm/Maven dependencies without concrete justification.
- Service account key stays server-side only (never in client code or git).
- Every `npm run build` must pass `scripts/audit_cloudflare_security.js` gate.
- JavaFX UI: shadcn-inspired, neutral palette, vector SVG icons, Maven only.
- Writing standards: natural prose, no excessive bullets, warm constructive tone.

## Review Focus

- **Webhook replay after network retry:** A payment provider retries a webhook → user gets double entitlement. Test: second identical webhook delivery must be rejected atomically.
- **Plan downgrade via cheaper product webhook:** A `recovery_pass` webhook must not overwrite an existing `super`/`pro` plan. Test: existing plan is preserved when it ranks higher.
- **IndexedDB version collision between two modules:** `indexedDbService` at v3 and `handleStore` at v4 both open `TakeoutFixDB`. Test: opening the DB via either module must yield v4 without `VersionError`.
- **GitHub worker version parameter traversal:** `?v=` with `../` or `%2F` could construct arbitrary GitHub API paths. Test: reject any `requestedVersion` not matching semver regex.
- **Java `expiresAt <= 0` never-expiring session:** An `AuthSession` with `expiresAt = 0` must be treated as expired. Test: `isTokenExpired()` returns `true` for `expiresAt = 0`.

---

## Phase A — Critical Security Fixes (web, do first)

### Task A1: Remove tracked secrets from git

**Files:**
- Modify: `webapp/scripts/setup_dodo_products.js:138`
- Modify: `webapp/scripts/upload_mapped_products_cli.js:101`
- Modify: `.gitignore` (root)

**Interfaces:**
- Produces: Both scripts read secrets from `process.env.FIREBASE_OAUTH_CLIENT_SECRET` / `process.env.FIREBASE_OAUTH_CLIENT_ID_ALT` instead of hardcoded strings.

- [ ] **Step 1: Replace hardcoded client secret in `setup_dodo_products.js:138`**

  Change `const clientSecret = process.env.FIREBASE_OAUTH_CLIENT_SECRET || "Ym174NCiQg5475s5G2IxgL3y";` to `const clientSecret = process.env.FIREBASE_OAUTH_CLIENT_SECRET;` and add a guard: if `!clientSecret` throw `new Error('Set FIREBASE_OAUTH_CLIENT_SECRET env var')`.

- [ ] **Step 2: Replace hardcoded client secret in `upload_mapped_products_cli.js:101`**

  Change `client_secret: '3E9nY9v8D188Gg4D483gDg0A',` to `client_secret: process.env.FIREBASE_OAUTH_CLIENT_ID_ALT_SECRET,` and add `if (!process.env.FIREBASE_OAUTH_CLIENT_ID_ALT_SECRET) throw new Error(...)` near top of `getAccessToken()`.

- [ ] **Step 3: Add scratch and wrangler cache to `.gitignore`**

  Append to root `.gitignore`:
  ```
  webapp/scratch/
  .wrangler/cache/
  ```

- [ ] **Step 4: Untrack already-committed secrets**

  ```bash
  cd d:\TAKEOUTFIX\GooglePhotosTakeout
  git rm --cached webapp/scratch/make_admin.js webapp/scratch/test_firestore.js 2>$null
  git rm -r --cached .wrangler/cache/ 2>$null
  ```

- [ ] **Step 5: Verify no secret strings appear in repo**

  ```bash
  git grep -n "Ym174NCiQg5475s5G2IxgL3y" -- "*.js" "*.ts" "*.json"
  git grep -n "3E9nY9v8D188Gg4D483gDg0A" -- "*.js" "*.ts" "*.json"
  ```
  Expected: zero matches.

- [ ] **Step 6: Commit**

  ```bash
  git add webapp/scripts/setup_dodo_products.js webapp/scripts/upload_mapped_products_cli.js .gitignore
  git commit -m "security: remove hardcoded OAuth client secrets; add scratch/ to .gitignore"
  ```

---

### Task A2: Harden github-download-worker version parameter

**Files:**
- Modify: `github-download-worker/index.js:61-66` (version parsing), `:343-344` (redirect), `:375-380` (signedStorageUrl fetch)

**Interfaces:**
- Produces: `requestedVersion` is validated against `/^v?\d+\.\d+\.\d+(?:-[A-Za-z0-9.]+)?$/` before use; non-GET/HEAD/OPTIONS return 405; `signedStorageUrl` must start with `https://`.

- [ ] **Step 1: Reject non-GET/HEAD/OPTIONS at top of handler**

  After the OPTIONS block (line 52), add:
  ```js
  if (!['GET', 'HEAD'].includes(request.method)) {
    return new Response('Method Not Allowed', { status: 405, headers: { 'Allow': 'GET, HEAD, OPTIONS', 'Access-Control-Allow-Origin': '*' } });
  }
  ```

- [ ] **Step 2: Add semver validation for `requestedVersion`**

  After line 65, add:
  ```js
  const VERSION_RE = /^v?\d{1,5}\.\d{1,5}(?:\.\d{1,5})?(?:-[A-Za-z0-9.\-]{1,40})?$/;
  if (requestedVersion && !VERSION_RE.test(requestedVersion)) {
    return new Response('Invalid version parameter.', { status: 400, headers: { 'Access-Control-Allow-Origin': '*' } });
  }
  ```

- [ ] **Step 3: Validate `signedStorageUrl` is HTTPS before fetching**

  At line 367, before `binaryRes = await fetch(signedStorageUrl, ...)`, add:
  ```js
  if (!signedStorageUrl.startsWith('https://')) {
    throw new Error('Redirect to non-HTTPS URL rejected');
  }
  ```

- [ ] **Step 4: Verify**

  ```bash
  cd github-download-worker
  npx wrangler dev --port 8788 &
  curl -s -o /dev/null -w "%{http_code}" -X POST http://localhost:8788/download/windows
  # expect 405
  curl -s -o /dev/null -w "%{http_code}" "http://localhost:8788/download/windows?v=../etc"
  # expect 400
  ```

- [ ] **Step 5: Commit**

  ```bash
  git add github-download-worker/index.js
  git commit -m "security: validate version param and method in download worker"
  ```

---

### Task A3: Fix middleware — apply security headers to all SSR responses

**Files:**
- Modify: `webapp/src/middleware.ts:14`

**Interfaces:**
- Produces: `secureApiResponse(response)` is called for every response, not just `/api/`.

- [ ] **Step 1: Remove the `/api/` path guard**

  Current:
  ```ts
  if (!context.url.pathname.startsWith('/api/')) return response;
  return secureApiResponse(response);
  ```
  Replace with:
  ```ts
  return secureApiResponse(response);
  ```

- [ ] **Step 2: Run build and verify audit gate passes**

  ```bash
  cd d:\TAKEOUTFIX\GooglePhotosTakeout\webapp
  npm run build 2>&1 | Select-String -Pattern "ERROR|secret|FAIL|audit"
  ```
  Expected: no errors from `audit_cloudflare_security.js`.

- [ ] **Step 3: Commit**

  ```bash
  git add webapp/src/middleware.ts
  git commit -m "security: apply secure headers to all SSR responses, not just /api/"
  ```

---

### Task A4: Fix IndexedDB version collision

**Files:**
- Modify: `webapp/src/lib/indexedDbService.ts:3` (`dbVersion`)
- Modify: `webapp/src/lib/indexedDbService.ts:15-39` (`onupgradeneeded`)

**Interfaces:**
- Produces: `indexedDbService` opens `TakeoutFixDB` at version 4 and creates the `handles` store in `onupgradeneeded` if missing. `handleStore.ts` is unchanged.

- [ ] **Step 1: Bump version and add `handles` store in `indexedDbService.ts`**

  Change `private dbVersion = 3;` → `private dbVersion = 4;`

  In `onupgradeneeded`, add after the `sessions` store block:
  ```ts
  if (!db.objectStoreNames.contains('handles')) {
    db.createObjectStore('handles');
  }
  ```

- [ ] **Step 2: Verify no VersionError at runtime**

  Build the webapp, open it in browser DevTools → Application → IndexedDB → confirm `TakeoutFixDB` version shows 4 and `handles` store exists alongside `telemetry`, `checkpoints`, `files`, `sessions`.

- [ ] **Step 3: Commit**

  ```bash
  git add webapp/src/lib/indexedDbService.ts
  git commit -m "fix: bump IndexedDB version to 4 and add 'handles' store to avoid VersionError"
  ```

---

### Task A5: Fix Firestore rules — close remaining gaps

**Files:**
- Modify: `webapp/firebase/firestore.rules`

**Interfaces:**
- Produces:
  1. `users/{userId}` update: owner cannot directly write `usedBytes`, `usedFiles`, `totalBytesProcessed`, `totalFilesProcessed`, `lifetimeFiles`, `lifetimeBytes`, `passExpiredAt`, `sessionIds` (server-only via `usageBatches` processor).
  2. `recoveries/{recoveryId}`: owner can delete their own recovery.
  3. `settings/{document}` where `document in ['secure','system']`: only `isSuperAdmin()` can read (not all admins).
  4. `feedback/{feedbackId}` update: `isSupportOrAbove()` can update (not just `isSuperAdmin()`).
  5. `platform_stats/global` update: only `isAdminOrAbove()` (remove public authenticated user increment to avoid inflation).

- [ ] **Step 1: Restrict `users/{userId}` update — remove server-only fields from owner allow-list**

  In `allow update` for users (line 76-79), change `hasOnly([...])` list to remove `usedBytes`, `usedFiles`, `totalBytesProcessed`, `totalFilesProcessed`, `lifetimeFiles`, `lifetimeBytes`, `passExpiredAt`, `sessionIds`:
  ```
  .hasOnly(['firstName', 'lastName', 'username', 'displayName', 'email', 'photoURL'])
  ```
  Admin path (`isAdminOrAbove()`) remains unrestricted.

- [ ] **Step 2: Add `allow delete` to `recoveries/{recoveryId}`**

  After `allow create` on line 226, add:
  ```
  allow delete: if request.auth != null && resource.data.uid == request.auth.uid;
  ```

- [ ] **Step 3: Restrict `settings/secure` and `settings/system` to `isSuperAdmin()` only**

  Change line 331:
  ```
  allow read: if document in ['secure', 'system'] && isSuperAdmin();
  ```

- [ ] **Step 4: Allow `isSupportOrAbove()` to update `feedback`**

  Change line 161:
  ```
  allow update: if isSupportOrAbove();
  allow delete: if isSuperAdmin();
  ```

- [ ] **Step 5: Restrict `platform_stats/global` update to `isAdminOrAbove()` only**

  Change lines 321-324 to remove the `request.auth != null && document == 'global' && ...` public increment clause. Only `isAdminOrAbove()` may update.

- [ ] **Step 6: Deploy rules**

  ```bash
  cd d:\TAKEOUTFIX\GooglePhotosTakeout\webapp
  firebase deploy --only firestore:rules
  ```
  Expected: `Deploy complete!`

- [ ] **Step 7: Commit**

  ```bash
  git add webapp/firebase/firestore.rules
  git commit -m "security: harden Firestore rules — restrict server-only fields, add recoveries delete, tighten settings/secure"
  ```

---

### Task A6: Delete legacy Firestore rule files

**Files:**
- Delete: `webapp/firebase/firestore.production-hotfix.rules`
- Delete: `webapp/firebase/firestore.production-admin-hotfix.rules`
- Delete: `webapp/firebase/firestore.invitation-only.rules`
- Modify: `webapp/scripts/check-hotfix-rules.cjs`

**Interfaces:**
- Produces: Legacy rulesets gone from repo; `check-hotfix-rules.cjs` points to active `firestore.rules`.

- [ ] **Step 1: Delete legacy rulesets**

  ```bash
  Remove-Item d:\TAKEOUTFIX\GooglePhotosTakeout\webapp\firebase\firestore.production-hotfix.rules
  Remove-Item d:\TAKEOUTFIX\GooglePhotosTakeout\webapp\firebase\firestore.production-admin-hotfix.rules
  Remove-Item d:\TAKEOUTFIX\GooglePhotosTakeout\webapp\firebase\firestore.invitation-only.rules
  ```

- [ ] **Step 2: Fix `check-hotfix-rules.cjs` to point to `firestore.rules`**

  Read the file; at line 12, change the file path reference from `firestore.production-hotfix.rules` (or similar) to `firebase/firestore.rules`.

- [ ] **Step 3: Commit**

  ```bash
  git add -A webapp/firebase/
  git commit -m "security: delete legacy Firestore rule files; fix check-hotfix-rules.cjs path"
  ```

---

### Task A7: Fix webhook idempotency and plan downgrade prevention

**Files:**
- Modify: `webapp/src/pages/api/dodo-webhook.ts` (plan downgrade check)
- Modify: `webapp/functions/index.js:1169` (`single_pass` → `recovery_pass`)

**Interfaces:**
- Produces: Webhook handler checks existing plan rank before writing; `updateUserPlan` matches `recovery_pass` correctly.

- [ ] **Step 1: Read `dodo-webhook.ts` fully**

  Identify where `plan` is written to the user document. Confirm whether `entitlementApplied` idempotency check already exists.

- [ ] **Step 2: Add plan downgrade guard in `dodo-webhook.ts`**

  Define plan rank:
  ```ts
  const PLAN_RANK: Record<string, number> = { free: 0, recovery_pass: 1, pro: 2, super: 3 };
  ```
  Before writing the new plan, fetch current user doc; if `PLAN_RANK[currentPlan] >= PLAN_RANK[incomingPlan]`, skip the plan field update (but still mark `entitlementApplied`).

- [ ] **Step 3: Fix `functions/index.js:1169` — `single_pass` → `recovery_pass`**

  Find: `"single_pass"` in `updateUserPlan`. Replace with `"recovery_pass"`.

- [ ] **Step 4: Verify**

  ```bash
  cd webapp/functions && node -e "
  const src = require('fs').readFileSync('index.js','utf8');
  if (src.includes('single_pass')) { console.error('FAIL: single_pass still present'); process.exit(1); }
  console.log('PASS');
  "
  ```

- [ ] **Step 5: Commit**

  ```bash
  git add webapp/src/pages/api/dodo-webhook.ts webapp/functions/index.js
  git commit -m "fix: prevent plan downgrade in webhook; fix single_pass → recovery_pass typo"
  ```

---

## Phase B — Critical Java Bugs

### Task B1: Fix `AuthSession.isTokenExpired()` never-expiring sessions

**Files:**
- Modify: `takeoutfix/src/main/java/com/takeoutfix/auth/AuthSession.java:98-100`

**Interfaces:**
- Produces: `isTokenExpired()` returns `true` when `expiresAt <= 0`.

- [ ] **Step 1: Read `AuthSession.java` lines 95-105**

- [ ] **Step 2: Change `expiresAt <= 0` logic**

  Current: `if (expiresAt <= 0) return false;`
  Replace with: `if (expiresAt <= 0) return true; // treat unknown expiry as expired — force refresh`

- [ ] **Step 3: Run Java tests**

  ```bash
  cd d:\TAKEOUTFIX\GooglePhotosTakeout\takeoutfix
  mvn test -pl . -Dtest=AuthSessionTest -q 2>&1 | Select-String -Pattern "FAIL|ERROR|Tests run"
  ```

- [ ] **Step 4: Commit**

  ```bash
  git add takeoutfix/src/main/java/com/takeoutfix/auth/AuthSession.java
  git commit -m "fix: treat expiresAt<=0 as expired in AuthSession to force token refresh"
  ```

---

### Task B2: Fix `NativeExifToolEngine` missing UTF-8 filename charset

**Files:**
- Modify: `takeoutfix/src/main/java/com/takeoutfix/restore/infrastructure/NativeExifToolEngine.java` (startup args for persistent workers)

**Interfaces:**
- Produces: Persistent ExifTool workers start with `-charset filename=UTF8` added to their startup args.

- [ ] **Step 1: Locate the persistent worker startup args in `NativeExifToolEngine.java`**

  Read lines 480-510.

- [ ] **Step 2: Add `-charset filename=UTF8` to startup args**

  Find the `List<String>` or array that contains `"-stay_open", "True", "-@", "-"`. Before `-stay_open`, insert `"-charset", "filename=UTF8"`.

- [ ] **Step 3: Rebuild and verify no test failures**

  ```bash
  cd d:\TAKEOUTFIX\GooglePhotosTakeout\takeoutfix
  mvn compile -q 2>&1 | Select-String -Pattern "ERROR"
  ```

- [ ] **Step 4: Commit**

  ```bash
  git add takeoutfix/src/main/java/com/takeoutfix/restore/infrastructure/NativeExifToolEngine.java
  git commit -m "fix: add -charset filename=UTF8 to ExifTool persistent worker startup args"
  ```

---

### Task B3: Fix `MetadataInjector` multi-line description causing ExifTool injection

**Files:**
- Modify: `takeoutfix/src/main/java/com/takeoutfix/restore/infrastructure/MetadataInjector.java`

**Interfaces:**
- Produces: All string values (`description`, `title`, people names, album name) have `\r`, `\n`, `\u0085`, `\u2028`, `\u2029` stripped/replaced before being written to ExifTool args.

- [ ] **Step 1: Read the string-building section of `MetadataInjector.java`**

- [ ] **Step 2: Add a `sanitizeExifValue(String)` helper**

  ```java
  private static String sanitizeExifValue(String value) {
    if (value == null) return "";
    return value.replaceAll("[\r\n\u0085\u2028\u2029]", " ").trim();
  }
  ```

- [ ] **Step 3: Apply `sanitizeExifValue()` to all string values before they go into args**

- [ ] **Step 4: Build and test**

  ```bash
  mvn compile -q && mvn test -Dtest=MetadataInjectorTest -q 2>&1 | Select-String "FAIL|ERROR|Tests run"
  ```

- [ ] **Step 5: Commit**

  ```bash
  git add takeoutfix/src/main/java/com/takeoutfix/restore/infrastructure/MetadataInjector.java
  git commit -m "fix: sanitize newline chars in ExifTool args to prevent multi-line description injection"
  ```

---

### Task B4: Fix `FirebaseSyncService` sync ordering (global settings before user data)

**Files:**
- Modify: `takeoutfix/src/main/java/com/takeoutfix/auth/FirebaseSyncService.java` (`performSync`, `getLong`, `syncOnClose`)

**Interfaces:**
- Produces: `applyGlobalSettings()` is called before `applyFirestoreUserData()` in `performSync()`. `getLong()` handles both `integerValue` and `timestampValue`/`stringValue` ISO strings. `closeSyncDone` is set only after push succeeds.

- [ ] **Step 1: Read `performSync()` and reorder calls**

  Ensure the sequence is: `applyGlobalSettings()` → `applyFirestoreUserData()`.

- [ ] **Step 2: Fix `getLong()` to parse ISO timestamp strings**

  If a field is a `timestampValue` or ISO string (contains `T` and `Z`), parse with `Instant.parse(val).toEpochMilli()`.

- [ ] **Step 3: Fix `syncOnClose()` — move `closeSyncDone.getAndSet(true)` after successful push**

- [ ] **Step 4: Build**

  ```bash
  mvn compile -q 2>&1 | Select-String "ERROR"
  ```

- [ ] **Step 5: Commit**

  ```bash
  git add takeoutfix/src/main/java/com/takeoutfix/auth/FirebaseSyncService.java
  git commit -m "fix: apply global settings before user data in sync; fix getLong ISO parsing; fix syncOnClose ordering"
  ```

---

### Task B5: Fix `BrowserUtil` URL scheme validation

**Files:**
- Modify: `takeoutfix/src/main/java/com/takeoutfix/util/BrowserUtil.java`

**Interfaces:**
- Produces: `openBrowser(String url)` validates `url` starts with `https://` before calling `Desktop.browse` or any process spawn. Throws or logs a warning and returns without opening for non-HTTPS URLs.

- [ ] **Step 1: Read `BrowserUtil.java:30-45`**

- [ ] **Step 2: Add HTTPS validation**

  ```java
  if (url == null || !url.startsWith("https://")) {
    log.warn("[BrowserUtil] Rejected non-HTTPS URL: {}", url);
    return;
  }
  ```

- [ ] **Step 3: Build**

  ```bash
  mvn compile -q 2>&1 | Select-String "ERROR"
  ```

- [ ] **Step 4: Commit**

  ```bash
  git add takeoutfix/src/main/java/com/takeoutfix/util/BrowserUtil.java
  git commit -m "security: validate HTTPS scheme before opening URL in BrowserUtil"
  ```

---

### Task B6: Fix `TaskManager` thread interrupt leak

**Files:**
- Modify: `takeoutfix/src/main/java/com/takeoutfix/task/TaskManager.java`

**Interfaces:**
- Produces: After a task's `run()` completes or throws, the executor's `finally` block calls `Thread.interrupted()` to clear the interrupt flag before returning the thread to the pool.

- [ ] **Step 1: Locate where tasks are submitted in `TaskManager.java`**

- [ ] **Step 2: Add `Thread.interrupted()` in the `finally` block of the Runnable wrapper**

  ```java
  } finally {
    Thread.interrupted(); // clear interrupt flag before returning to pool
  }
  ```

- [ ] **Step 3: Build and commit**

  ```bash
  mvn compile -q && git add takeoutfix/src/main/java/com/takeoutfix/task/TaskManager.java
  git commit -m "fix: clear thread interrupt flag in TaskManager executor finally block"
  ```

---

## Phase C — SaaS Wiring (Web)

### Task C1: Fix `useSiteConfig.ts` — stop zeroing out pricing tiers

**Files:**
- Modify: `webapp/src/hooks/useSiteConfig.ts:347-350` (or wherever `setPricingTiers({})` appears)

**Interfaces:**
- Produces: `pricingTiers` state is populated from the real Firestore `pricing_tiers` collection; `setPricingTiers({})` zeroing line is removed.

- [ ] **Step 1: Read `useSiteConfig.ts` lines 340-360**

- [ ] **Step 2: Remove the zeroing lines**

  Remove `setPricingTiers({});`, `setCampaigns(null);`, `setActiveCampaignDiscounts({});` from the `enablePricingAndPayments === false` branch. Instead, still load the data but gate enforcement in `useToolPipeline`.

- [ ] **Step 3: Verify build**

  ```bash
  cd webapp && npm run build 2>&1 | Select-String "ERROR|WARN"
  ```

- [ ] **Step 4: Commit**

  ```bash
  git add webapp/src/hooks/useSiteConfig.ts
  git commit -m "fix: stop zeroing pricingTiers/campaigns when pricing disabled; keep data, gate enforcement in pipeline"
  ```

---

### Task C2: Fix `useToolPipeline.ts` quota to respect `tierThresholds`

**Files:**
- Modify: `webapp/src/hooks/useToolPipeline.ts:87-89`

**Interfaces:**
- Consumes: `tierThresholds[currentPlan].maxFiles` from `useSiteConfig`.
- Produces: `limitFiles` is set from `tierThresholds[currentPlan]?.maxFiles ?? Infinity` when `enablePricingAndPayments` is true; falls back to `Infinity` for signed-in users when pricing is disabled.

- [ ] **Step 1: Read `useToolPipeline.ts` around line 85-100**

- [ ] **Step 2: Replace hardcoded `Infinity` with tier-based limit**

  ```ts
  const limitFiles = enablePricingAndPayments
    ? (tierThresholds[currentPlan ?? 'free']?.maxFiles ?? Infinity)
    : (user ? Infinity : GUEST_MAX_FILES);
  ```

- [ ] **Step 3: Build and verify no type errors**

  ```bash
  cd webapp && npx tsc --noEmit 2>&1 | Select-String "error TS"
  ```

- [ ] **Step 4: Commit**

  ```bash
  git add webapp/src/hooks/useToolPipeline.ts
  git commit -m "feat: wire quota limiter to tierThresholds[currentPlan].maxFiles"
  ```

---

### Task C3: Fix campaign path mismatch in `functions/index.js`

**Files:**
- Modify: `webapp/functions/index.js` (`getBackendPlanPriceValue` function)

**Interfaces:**
- Produces: Campaign discount lookup reads from `campaigns/{id}/discounts/{planCode}` (not `campaigns/{id}/targets`).

- [ ] **Step 1: Search for `getBackendPlanPriceValue` in `functions/index.js`**

- [ ] **Step 2: Fix subcollection path from `targets` → `discounts`**

  Change: `.collection('campaigns').doc(id).collection('targets')`
  To: `.collection('campaigns').doc(id).collection('discounts')`

- [ ] **Step 3: Verify**

  ```bash
  node -e "const s=require('fs').readFileSync('index.js','utf8'); if(s.includes('targets')) console.warn('targets still present — check manually'); else console.log('OK');"
  ```

- [ ] **Step 4: Commit**

  ```bash
  git add webapp/functions/index.js
  git commit -m "fix: use campaigns/{id}/discounts path in getBackendPlanPriceValue (was 'targets')"
  ```

---

### Task C4: Add `recoveries` cloud sync after restoration (web)

**Files:**
- Modify: `webapp/src/context/AuthContext.tsx` (after restoration completion callback)

**Interfaces:**
- Produces: After a successful web restoration session, a `recoveries/{uuid}` document is written to Firestore (using the user's ID token) with schema `{uid, timestamp, scanned, matched, unmatched, errors, bytesProcessed, duration}`.

- [ ] **Step 1: Locate the restoration completion callback in `AuthContext.tsx`**

- [ ] **Step 2: Add Firestore write for `recoveries/{uuid}`**

  Use the existing `addDoc(collection(db, 'recoveries'), {...})` pattern. Generate UUID with `crypto.randomUUID()`. Only write when `user` is non-null.

- [ ] **Step 3: Build and verify**

  ```bash
  cd webapp && npx tsc --noEmit 2>&1 | Select-String "error TS"
  ```

- [ ] **Step 4: Commit**

  ```bash
  git add webapp/src/context/AuthContext.tsx
  git commit -m "feat: sync recovery summary to recoveries/{uuid} in Firestore after web restoration"
  ```

---

## Phase D — SaaS Wiring (Java)

### Task D1: Wire real plan from `FirebaseSyncService` into `UserSyncBridgeService`

**Files:**
- Modify: `takeoutfix/src/main/java/com/takeoutfix/auth/UserSyncBridgeService.java:480-550`
- Modify: `takeoutfix/src/main/java/com/takeoutfix/auth/UserService.java:94-96`

**Interfaces:**
- Consumes: `FirebaseSyncService.getSyncedPlan()` → `String` (returns `"free"`, `"pro"`, `"super"`, `"recovery_pass"`); `FirebaseSyncService.isEnforcementEnabled()` → `boolean`; `FirebaseSyncService.getTierThreshold(plan, key)` → `long`.
- Produces: `UserSyncBridgeService.getCurrentPlan()` returns real synced plan. `isSuper()`, `isProOrSuper()`, `isFeaturesUnlocked()`, `isFeatureAllowed(String)` check real plan + enforcement flag. `UserService.isAllowedToExtract()` checks `maxFiles`/`maxBytes` from tier.

- [ ] **Step 1: Read `FirebaseSyncService.java` to identify existing getters for plan/settings**

- [ ] **Step 2: If no `getSyncedPlan()` getter exists, add one**

  ```java
  public String getSyncedPlan() { return syncedPlan != null ? syncedPlan : "free"; }
  public boolean isEnforcementEnabled() { return enablePricingAndPayments; }
  ```

- [ ] **Step 3: Rewrite `UserSyncBridgeService` entitlement methods**

  Replace the `return "unlimited"` / `return true` / `return Long.MAX_VALUE` stubs with:
  ```java
  private static final Map<String, Integer> PLAN_RANK = Map.of("free", 0, "recovery_pass", 1, "pro", 2, "super", 3);
  public boolean isSuper() {
    if (!firebaseSyncService.isEnforcementEnabled()) return true;
    return "super".equals(firebaseSyncService.getSyncedPlan());
  }
  public boolean isProOrSuper() {
    if (!firebaseSyncService.isEnforcementEnabled()) return true;
    return PLAN_RANK.getOrDefault(firebaseSyncService.getSyncedPlan(), 0) >= PLAN_RANK.get("pro");
  }
  ```

- [ ] **Step 4: Fix `UserService.isAllowedToExtract()` to check quota**

  ```java
  public boolean isAllowedToExtract() {
    if (!userSyncBridgeService.getFirebaseSyncService().isEnforcementEnabled()) return true;
    // Check maxFiles quota from tier thresholds
    long maxFiles = userSyncBridgeService.getFirebaseSyncService().getTierThreshold(firebaseSyncService.getSyncedPlan(), "maxFiles");
    return maxFiles <= 0 || getCurrentUsage().files < maxFiles;
  }
  ```

- [ ] **Step 5: Replace `SwingUtilities.invokeLater` with `Platform.runLater` in `UserSyncBridgeService`**

  Search for `SwingUtilities` import and calls; replace with `javafx.application.Platform.runLater(...)`.

- [ ] **Step 6: Build**

  ```bash
  mvn compile -q 2>&1 | Select-String "ERROR"
  ```

- [ ] **Step 7: Commit**

  ```bash
  git add takeoutfix/src/main/java/com/takeoutfix/auth/
  git commit -m "feat: wire real synced plan into UserSyncBridgeService; replace SwingUtilities with Platform.runLater"
  ```

---

### Task D2: Show real plan in `ProfileDashboardDialog` and `SettingsView`

**Files:**
- Modify: `takeoutfix/src/main/java/com/takeoutfix/ui/profile/ProfileDashboardDialog.java:60`
- Modify: `takeoutfix/src/main/java/com/takeoutfix/ui/settings/SettingsView.java:217`

**Interfaces:**
- Consumes: `userService.getCurrentPlan()` → `String`; `userService.isProOrSuper()` → `boolean`.
- Produces: `ProfileDashboardDialog` shows real plan name; `SettingsView` shows real plan in licence card with upgrade CTA when on free/recovery_pass.

- [ ] **Step 1: Read `ProfileDashboardDialog.java` around line 55-75**

- [ ] **Step 2: Replace `"FREE ACCOUNT"` hardcode**

  ```java
  String plan = userService.getCurrentPlan().toUpperCase();
  planLabel.setText(plan + " PLAN");
  ```

- [ ] **Step 3: Read `SettingsView.java` around line 210-230**

- [ ] **Step 4: Replace `"Guest limit lifted"` with real plan description**

  Show plan name. If `"free"` or `"recovery_pass"`, show an upgrade button that calls `BrowserUtil.openBrowser("https://takeoutfix.pages.dev/pricing")`.

- [ ] **Step 5: Build**

  ```bash
  mvn compile -q 2>&1 | Select-String "ERROR"
  ```

- [ ] **Step 6: Commit**

  ```bash
  git add takeoutfix/src/main/java/com/takeoutfix/ui/
  git commit -m "feat: show real plan name in ProfileDashboardDialog and SettingsView; add upgrade CTA"
  ```

---

### Task D3: Sync `recoveries` to Firestore after desktop restoration

**Files:**
- Modify or identify: the service that calls `restoreTasks.recordCompletion()` (likely `RestoreTaskService.java` or `TakeoutRestoreTask.java`)
- Modify: `takeoutfix/src/main/java/com/takeoutfix/auth/FirebaseSyncService.java` (or new method)

**Interfaces:**
- Produces: After successful `recordCompletion()`, a `recoveries/{uuid}` document is written to Firestore via REST using the current user ID token.

- [ ] **Step 1: Locate where restoration completion is recorded in Java**

- [ ] **Step 2: Add `pushRecoveryToCloud(RecoverySummary)` to `FirebaseSyncService`**

  ```java
  public void pushRecoveryToCloud(RecoverySummary summary) {
    if (!isAuthenticated()) return;
    // Build Firestore REST body for recoveries/{uuid}
    // POST to https://firestore.googleapis.com/v1/projects/{proj}/databases/(default)/documents/recoveries
    // using current ID token
  }
  ```

- [ ] **Step 3: Call `pushRecoveryToCloud()` in background after `recordCompletion()`**

  Use `CompletableFuture.runAsync(...)` with the app's executor to avoid blocking the FX thread.

- [ ] **Step 4: Build**

  ```bash
  mvn compile -q 2>&1 | Select-String "ERROR"
  ```

- [ ] **Step 5: Commit**

  ```bash
  git add takeoutfix/src/main/java/
  git commit -m "feat: sync recovery summary to Firestore recoveries/{uuid} after desktop restoration"
  ```

---

## Phase E — Verification

### Task E1: Full verification run

- [ ] **Step 1: Web build passes security audit gate**

  ```bash
  cd d:\TAKEOUTFIX\GooglePhotosTakeout\webapp
  npm run build
  ```
  Expected: `audit_cloudflare_security.js` reports zero errors.

- [ ] **Step 2: Java compiles cleanly**

  ```bash
  cd d:\TAKEOUTFIX\GooglePhotosTakeout\takeoutfix
  mvn clean compile -q 2>&1 | Select-String "ERROR"
  ```
  Expected: no errors.

- [ ] **Step 3: Java tests pass**

  ```bash
  mvn test -q 2>&1 | Select-String "FAIL|ERROR|Tests run"
  ```

- [ ] **Step 4: Verify no hardcoded secrets remain**

  ```bash
  cd d:\TAKEOUTFIX\GooglePhotosTakeout
  git grep -rn "Ym174NCiQg5475s5G2IxgL3y" -- "*.js" "*.ts" "*.java"
  git grep -rn "3E9nY9v8D188Gg4D483gDg0A" -- "*.js" "*.ts" "*.java"
  git grep -rn "AIzaSy" -- "webapp/scratch/"
  ```
  Expected: zero matches.

- [ ] **Step 5: Verify middleware applies headers to non-API routes**

  Build and inspect a rendered HTML page response (e.g., `/`) in DevTools to confirm `X-Content-Type-Options: nosniff` is present.

- [ ] **Step 6: Verify Firestore rules deployed correctly**

  ```bash
  firebase emulators:start --only firestore &
  # Run any existing rule tests
  npx jest --testPathPattern=firestore 2>&1 | Select-String "PASS|FAIL"
  ```

- [ ] **Step 7: Final commit summary**

  ```bash
  git log --oneline -15
  ```
