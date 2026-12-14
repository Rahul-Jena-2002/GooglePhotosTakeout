package com.takeoutfix.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.json.JSONObject;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rigorous integration test suite verifying:
 * 1. Disabled and revoked account rejection
 * 2. Refresh token failure
 * 3. Network outage preservation (AuthUnavailable, zero logout)
 * 4. OAuth state parameter CSRF rejection
 * 5. Strict 127.0.0.1 loopback binding and ephemeral port reuse
 */
public class AuthSecurityIntegrationTest {

    @Test
    void manualSignInRejectsProfileWithoutIdToken() {
        assertThrows(IllegalArgumentException.class, () ->
                com.takeoutfix.network.DirectAuthHttpsService.parseAndAuthenticate(
                        "{\"uid\":\"someone\",\"email\":\"person@example.invalid\",\"refreshToken\":\"unverified\"}"));
        assertThrows(IllegalArgumentException.class, () ->
                com.takeoutfix.network.DirectAuthHttpsService.parseAndAuthenticate(
                        "uid=someone&email=person%40example.invalid"));
    }

    @TempDir
    Path tempDir;

    private CredentialStore credentialStore;
    private String testEmail;

    @BeforeEach
    public void setup() {
        credentialStore = new CredentialStore(tempDir.toFile());
        testEmail = "auth-test-" + java.util.UUID.randomUUID() + "@example.invalid";
        credentialStore.clear();
    }

    @AfterEach
    public void tearDown() {
        if (credentialStore != null) {
            credentialStore.clear();
        }
    }

    @Test
    public void testRevokedOrDisabledAccountRejection() {
        // Mock token service simulating a revoked or disabled account
        FirebaseTokenService mockTokenService = new FirebaseTokenService() {
            @Override
            public AuthSession refreshAndVerify(AuthSession session) throws AuthException {
                checkRefreshResponse(400, "{\"error\":{\"message\":\"USER_DISABLED\"}}");
                throw new AssertionError("Expected disabled account rejection");
            }
        };

        SessionManager manager = new SessionManager(credentialStore, mockTokenService);

        // Seed a stored session
        AuthSession stored = new AuthSession("uid-1", testEmail, "User", "", "", "bad-refresh-token", 0L);
        credentialStore.saveSession(stored);
        assertTrue(credentialStore.hasStoredCredential());

        // Restore should identify disabled/revoked account and return RequiresLogin
        SessionRestoreResult result = manager.restore();
        assertInstanceOf(SessionRestoreResult.RequiresLogin.class, result);
        assertFalse(manager.isAuthenticated());

        // Credential store must be cleared to prevent loop
        assertNull(credentialStore.loadSession());
    }

    @Test
    public void testRefreshTokenFailure() {
        FirebaseTokenService mockTokenService = new FirebaseTokenService() {
            @Override
            public AuthSession refreshAndVerify(AuthSession session) throws AuthException {
                checkRefreshResponse(400, "{\"error\":{\"message\":\"INVALID_REFRESH_TOKEN\"}}");
                throw new AssertionError("Expected invalid token rejection");
            }
        };

        SessionManager manager = new SessionManager(credentialStore, mockTokenService);
        AuthSession stored = new AuthSession("uid-2", testEmail, "User 2", "", "", "expired-refresh", 0L);
        credentialStore.saveSession(stored);

        SessionRestoreResult result = manager.restore();
        assertInstanceOf(SessionRestoreResult.RequiresLogin.class, result);
        assertFalse(manager.isAuthenticated());
    }

    @Test
    void refreshFailuresOnlyEraseCredentialsForConfirmedAccountRejections() {
        for (String code : new String[]{"TOKEN_EXPIRED", "USER_DISABLED", "USER_NOT_FOUND", "INVALID_REFRESH_TOKEN"}) {
            AuthException error = assertThrows(AuthException.class, () ->
                    FirebaseTokenService.checkRefreshResponse(400, new JSONObject().put("error", new JSONObject().put("message", code)).toString()));
            assertInstanceOf(AuthException.RefreshRejected.class, error);
        }
        for (int status : new int[]{302, 429, 500, 503}) {
            AuthException error = assertThrows(AuthException.class, () ->
                    FirebaseTokenService.checkRefreshResponse(status, "{\"error\":{\"message\":\"USER_DISABLED\"}}"));
            assertFalse(error instanceof AuthException.RefreshRejected);
        }
        AuthException configurationError = assertThrows(AuthException.class, () ->
                FirebaseTokenService.checkRefreshResponse(400, "{\"error\":{\"message\":\"INVALID_API_KEY\"}}"));
        assertFalse(configurationError instanceof AuthException.RefreshRejected);
        assertDoesNotThrow(() -> FirebaseTokenService.checkRefreshResponse(200, "{}"));
    }

    @Test
    void ambiguousRefreshFailuresNeverEraseCredentialsOrGrantAccess() {
        credentialStore.saveSession(new AuthSession("uid-3", testEmail, "User", "", "", "refresh-token", 0L));
        FirebaseTokenService tokens = new FirebaseTokenService() {
            int attempt;
            @Override public AuthSession refreshAndVerify(AuthSession session) throws AuthException {
                return switch (attempt++) {
                    case 0 -> throw new AuthException("Network disabled. Proxy rejected the request.");
                    case 1 -> null;
                    default -> AuthSession.unauthenticated();
                };
            }
        };
        SessionManager manager = new SessionManager(credentialStore, tokens);
        for (int i = 0; i < 3; i++) {
            assertInstanceOf(SessionRestoreResult.AuthUnavailable.class, manager.restore());
            assertFalse(manager.isAuthenticated());
            assertEquals("refresh-token", credentialStore.loadSession().getRefreshToken());
        }
    }

    @Test
    void temporaryFirebaseFailurePreservesTheSavedSession() {
        FirebaseTokenService unavailable = new FirebaseTokenService() {
            @Override public AuthSession refreshAndVerify(AuthSession session) throws AuthException {
                checkRefreshResponse(503, "{}");
                throw new AssertionError("Expected a service error");
            }
        };
        SessionManager manager = new SessionManager(credentialStore, unavailable);
        credentialStore.saveSession(new AuthSession("uid-3", testEmail, "User", "", "", "refresh-token", 0L));
        assertInstanceOf(SessionRestoreResult.AuthUnavailable.class, manager.restore());
        assertTrue(credentialStore.hasStoredCredential());
    }

    @Test
    void sessionJsonOmitsTokensAndKeepsProfile() {
        var session = new AuthSession("uid", testEmail, "User", "", "private-id-token",
                "private-refresh-token", 123L);
        for (JSONObject json : java.util.List.of(session.toJson(), session.toPublicJson())) {
            assertEquals(testEmail, json.getString("email"));
            assertFalse(json.has("token") || json.has("idToken") || json.has("refreshToken"));
            assertFalse(json.toString().contains("private-"));
        }
    }

    @Test
    public void testNetworkOutagePreservesSessionWithoutLogout() {
        // Mock token service simulating offline / network failure
        FirebaseTokenService mockTokenService = new FirebaseTokenService() {
            @Override
            public AuthSession refreshAndVerify(AuthSession session) throws AuthException {
                throw new AuthException("Connection timed out for " + testEmail, new ConnectException("Network unreachable"));
            }
        };

        SessionManager manager = new SessionManager(credentialStore, mockTokenService);
        AuthSession stored = new AuthSession("uid-3", testEmail, "Offline User", "", "", "good-refresh-token", 0L);
        credentialStore.saveSession(stored);

        // Restore should return AuthUnavailable
        SessionRestoreResult result = manager.restore();
        assertInstanceOf(SessionRestoreResult.AuthUnavailable.class, result);

        SessionRestoreResult.AuthUnavailable unavailable = (SessionRestoreResult.AuthUnavailable) result;
        assertFalse(unavailable.reason().contains(testEmail));
        assertFalse(unavailable.toString().contains(testEmail));
        assertInstanceOf(ConnectException.class, unavailable.cause().getCause());

        // Crucial test: Local credentials MUST be preserved so user is not logged out while offline!
        assertTrue(credentialStore.hasStoredCredential());
        AuthSession loaded = credentialStore.loadSession();
        assertNotNull(loaded);
        assertEquals(testEmail, loaded.getEmail());
    }

    @Test
    public void testDesktopBridgeUsesTrustedOrigin() {
        assertEquals("https://takeoutfix.pages.dev/login", GoogleAuthService.resolveBaseAuthUrl());
    }

    @Test
    void callbackRequiresStateAndFutureBeforeStarting() {
        AuthCallbackServer server = new AuthCallbackServer();
        assertThrows(IllegalArgumentException.class, () -> server.start("", new CompletableFuture<>()));
        assertThrows(IllegalArgumentException.class, () -> server.start(null, new CompletableFuture<>()));
        assertThrows(IllegalArgumentException.class, () -> server.start("state", null));
        assertEquals(0, server.getPort());
    }

    @Test
    public void testOAuthStateParameterMismatchRejection() throws Exception {
        AuthCallbackServer server = new AuthCallbackServer();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();

        String expectedState = "secret-state-xyz-123";
        int port = server.start(expectedState, future);
        assertTrue(port > 0);

        try {
            HttpClient client = HttpClient.newHttpClient();

            // 1. Send callback request with WRONG state parameter
            HttpRequest badRequest = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/auth/callback?token=testToken&state=TAMPERED_STATE"))
                    .GET()
                    .build();

            HttpResponse<String> response = client.send(badRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, response.statusCode());
            assertTrue(response.body().contains("Return to TakeoutFix and start sign-in again."));

            assertFalse(future.isDone());
            HttpRequest validRequest = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/auth/callback?code=valid&state=" + expectedState))
                    .GET().build();
            HttpResponse<String> redirect = client.send(validRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, redirect.statusCode());
            assertTrue(redirect.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            assertEquals("valid", future.get(3, TimeUnit.SECONDS).get("code"));

        } finally {
            server.stop();
        }
    }

    @Test
    public void testBridgeIdentityComesFromFirebaseLookup() throws Exception {
        FirebaseTokenService service = new FirebaseTokenService() {
            @Override
            public JSONObject lookupAccountByIdToken(String idToken) {
                return new JSONObject().put("localId", "verified-uid").put("email", "real@example.com")
                        .put("displayName", "Real User");
            }

        };
        AuthSession session = service.exchangeGoogleCredential(Map.of(
                "idToken", "test-token", "refreshToken", "fixture-refresh", "uid", "verified-uid", "email", "fake@example.com", "plan", "pro"));
        assertEquals("real@example.com", session.getEmail());
        assertFalse(session.toMap().containsKey("plan"));
        assertThrows(AuthException.class, () -> service.exchangeGoogleCredential(Map.of(
                "idToken", "test-token", "refreshToken", "fixture-refresh", "uid", "other-uid")));
        FirebaseTokenService unavailable = new FirebaseTokenService() {
            @Override
            public JSONObject lookupAccountByIdToken(String idToken) throws AuthException {
                throw new AuthException("Firebase unavailable");
            }
        };
        assertThrows(AuthException.class, () -> unavailable.exchangeGoogleCredential(Map.of(
                "idToken", "test-token", "refreshToken", "fixture-refresh", "uid", "verified-uid")));
    }

    @Test
    void directGoogleSignInRequiresACompleteResponse() throws Exception {
        FirebaseTokenService service = new FirebaseTokenService();
        JSONObject response = new JSONObject().put("localId", "fixture-user").put("email", "fixture@example.test")
                .put("idToken", "fixture-id").put("mfaPendingCredential", "fixture-pending");
        assertTrue(assertThrows(AuthException.class, () -> service.sessionFromGoogleResponse(response))
                .getMessage().contains("requires a second factor"));
        response.remove("mfaPendingCredential");
        assertThrows(AuthException.class, () -> service.sessionFromGoogleResponse(response));
        response.put("refreshToken", "fixture-refresh");
        var session = service.sessionFromGoogleResponse(response);
        assertTrue(session.isAuthenticated());
        assertEquals("fixture-refresh", session.getRefreshToken());
    }

    @Test
    public void testOAuthMissingStateIsRejectedEvenWithToken() throws Exception {
        AuthCallbackServer server = new AuthCallbackServer();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        int port = server.start("expected-state", future);
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/auth/callback?token=testToken"))
                    .GET().build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, response.statusCode());
            assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElseThrow());
            assertTrue(response.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
            assertTrue(response.body().contains("Return to TakeoutFix and start sign-in again."));
            assertFalse(response.body().contains("testToken"));
            assertFalse(future.isDone());
        } finally {
            server.stop();
        }
    }

    @Test
    public void testCallbackCorsAllowsOnlyTrustedWebOrigin() throws Exception {
        AuthCallbackServer server = new AuthCallbackServer();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        int port = server.start("expected-state", future);
        try {
            URI uri = URI.create("http://127.0.0.1:" + port + "/callback");
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> rejected = client.send(HttpRequest.newBuilder(uri)
                    .header("Origin", "https://untrusted.example")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, rejected.statusCode());
            HttpResponse<String> allowed = client.send(HttpRequest.newBuilder(uri)
                    .header("Origin", "https://takeoutfix.pages.dev")
                    .header("Access-Control-Request-Method", "POST")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, allowed.statusCode());
            assertEquals("https://takeoutfix.pages.dev", allowed.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
            assertEquals("POST", allowed.headers().firstValue("Access-Control-Allow-Methods").orElse(""));
            HttpResponse<String> missingOrigin = client.send(HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, missingOrigin.statusCode());
            assertTrue(missingOrigin.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            assertFalse(future.isDone());
        } finally {
            server.stop();
        }
    }

    @Test
    public void testSyncPersistsRefreshedTokensOnlyForStoredAccount() {
        AuthSession stored = new AuthSession("uid-1", "user@example.com", "User", "", "old-id", "old-refresh", 0);
        AuthSession[] saved = { null };
        CredentialStore store = new CredentialStore(tempDir.toFile()) {
            @Override
            public synchronized AuthSession loadSession() { return stored; }

            @Override
            public synchronized void saveSession(AuthSession session) { saved[0] = session; }
        };

        FirebaseSyncService.saveTokensToSession(store, "new-id", "new-refresh", "other-uid");
        assertNull(saved[0]);
        FirebaseSyncService.saveTokensToSession(store, "new-id", "new-refresh", "uid-1");
        assertNotNull(saved[0]);
        assertEquals("new-id", saved[0].getIdToken());
        assertEquals("new-refresh", saved[0].getRefreshToken());
        assertEquals("uid-1", saved[0].getUid());
    }

    @Test
    public void testCallbackRejectsOversizedBodyAndUnsupportedMethod() throws Exception {
        AuthCallbackServer server = new AuthCallbackServer();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        int port = server.start("expected-state", future);
        try {
            URI uri = URI.create("http://127.0.0.1:" + port + "/callback");
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> oversized = client.send(HttpRequest.newBuilder(uri)
                    .header("Origin", "https://takeoutfix.pages.dev")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("x".repeat(65537))).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(413, oversized.statusCode());
            assertEquals("no-store", oversized.headers().firstValue("Cache-Control").orElse(""));
            assertEquals("no-referrer", oversized.headers().firstValue("Referrer-Policy").orElse(""));
            HttpResponse<String> unsupported = client.send(HttpRequest.newBuilder(uri)
                    .header("Origin", "https://takeoutfix.pages.dev")
                    .method("PUT", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(405, unsupported.statusCode());
            assertFalse(future.isDone());
        } finally {
            server.stop();
        }
    }

    @Test
    public void testCallbackResponseDoesNotWaitForFutureListeners() throws Exception {
        AuthCallbackServer server = new AuthCallbackServer();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        future.thenRun(() -> {
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        int port = server.start("expected-state", future);
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/auth/callback?state=expected-state&code=test%26part%2Btwo"))
                    .timeout(java.time.Duration.ofSeconds(2)).GET().build();
            assertEquals(200, HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            release.countDown();
            server.stop();
        }
        assertEquals("test&part+two", future.get(3, TimeUnit.SECONDS).get("code"));
    }

    @Test
    public void testCallbackAcceptsValidStateAndDeliversPayload() throws Exception {
        AuthCallbackServer server = new AuthCallbackServer();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        int port = server.start("expected-state", future);
        try {
            HttpClient client = HttpClient.newHttpClient();
            URI uri = URI.create("http://127.0.0.1:" + port + "/callback");
            HttpRequest wrongPath = HttpRequest.newBuilder(URI.create(uri + "/other"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"state\":\"expected-state\",\"idToken\":\"test-token\"}"))
                    .build();
            assertEquals(404, client.send(wrongPath, HttpResponse.BodyHandlers.discarding()).statusCode());
            HttpRequest missingToken = HttpRequest.newBuilder(URI.create(uri + "?idToken=ignored"))
                    .header("Origin", "https://takeoutfix.pages.dev")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"state\":\"expected-state\"}")).build();
            assertEquals(400, client.send(missingToken, HttpResponse.BodyHandlers.discarding()).statusCode());
            HttpRequest missingRefresh = HttpRequest.newBuilder(uri)
                    .header("Origin", "https://takeoutfix.pages.dev")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"state\":\"expected-state\",\"idToken\":\"test-token\"}"))
                    .build();
            assertEquals(400, client.send(missingRefresh, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertFalse(future.isDone());

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(uri)
                    .header("Origin", "https://takeoutfix.pages.dev")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"state\":\"expected-state\",\"idToken\":\"test-token\",\"refreshToken\":\"fixture-refresh\"}"))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            String policy = response.headers().firstValue("Content-Security-Policy").orElseThrow();
            var nonce = java.util.regex.Pattern.compile("script-src 'nonce-([^']+)'").matcher(policy);
            assertTrue(nonce.find());
            assertTrue(policy.contains("default-src 'none'"));
            assertTrue(policy.contains("frame-ancestors 'none'"));
            assertTrue(policy.contains("style-src 'nonce-" + nonce.group(1) + "'"));
            assertTrue(response.body().contains("<script nonce=\"" + nonce.group(1) + "\">"));
            assertTrue(response.body().contains("<style nonce=\"" + nonce.group(1) + "\">"));
            assertFalse(response.body().contains("fonts.googleapis.com"));
            assertEquals("test-token", future.get(3, TimeUnit.SECONDS).get("idToken"));
        } finally {
            server.stop();
        }
    }

    @Test
    public void testStrictLoopbackBindingAndPortAllocation() throws IOException {
        AuthCallbackServer server1 = new AuthCallbackServer();
        AuthCallbackServer server2 = new AuthCallbackServer();

        CompletableFuture<Map<String, Object>> f1 = new CompletableFuture<>();
        CompletableFuture<Map<String, Object>> f2 = new CompletableFuture<>();

        try {
            int port1 = server1.start("state-1", f1);
            int port2 = server2.start("state-2", f2);

            assertTrue(port1 > 0 && port1 <= 65535);
            assertTrue(port2 > 0 && port2 <= 65535);
            assertNotEquals(port1, port2, "Ephemeral ports must be uniquely allocated per server instance");

        } finally {
            server1.stop();
            server2.stop();
        }
    }
}
