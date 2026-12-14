package com.takeoutfix.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class SessionManagerTest {

    @TempDir
    Path tempDir;

    private CredentialStore credentialStore;
    private SessionManager sessionManager;

    @BeforeEach
    public void setup() {
        credentialStore = new CredentialStore(tempDir.toFile());
        credentialStore.clear();
        sessionManager = new SessionManager(credentialStore, new FirebaseTokenService());
    }

    @AfterEach
    public void tearDown() {
        if (credentialStore != null) {
            credentialStore.clear();
        }
    }

    @Test
    void lateRefreshCannotRestoreSignedOutCredentialsOrReplaceAnotherSignIn() throws Exception {
        for (boolean reject : new boolean[]{false, true}) {
            for (boolean switchAccount : new boolean[]{false, true}) {
                var started = new CountDownLatch(1);
                var resume = new CountDownLatch(1);
                var old = new AuthSession("old", "old@example.test", "Old", "", "id", "refresh", 0);
                var next = new AuthSession("new", "new@example.test", "New", "", "id2", "refresh2", 0);
                var saved = new AtomicReference<>(old);
                var store = new CredentialStore(tempDir.toFile()) {
                    @Override public AuthSession loadSession() { return saved.get(); }
                    @Override public void saveSession(AuthSession session) { saved.set(session); }
                    @Override public boolean clear() { saved.set(null); return true; }
                };
                var manager = new SessionManager(store, new FirebaseTokenService() {
                    @Override public AuthSession refreshAndVerify(AuthSession session) throws AuthException {
                        started.countDown();
                        try {
                            if (!resume.await(10, TimeUnit.SECONDS)) throw new AssertionError("Refresh timed out");
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(e);
                        }
                        if (reject) throw new AuthException.RefreshRejected();
                        return old;
                    }
                });
                var expected = manager.getCurrentSession();
                try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                    var refresh = pool.submit(() -> manager.restore(expected));
                    try {
                        assertTrue(started.await(5, TimeUnit.SECONDS));
                        pool.submit(() -> {
                            if (switchAccount) manager.save(next);
                            else manager.logout();
                        }).get(5, TimeUnit.SECONDS);
                    } finally {
                        resume.countDown();
                    }
                    assertFalse(refresh.get(5, TimeUnit.SECONDS).isAuthenticated());
                    assertFalse(manager.restore(expected).isAuthenticated());
                    assertSame(switchAccount ? next : null, saved.get());
                    if (switchAccount) assertSame(next, manager.getCurrentSession());
                    else assertFalse(manager.isAuthenticated());
                }
            }
        }
    }

    @Test
    public void testEmptyStartupRestorationReturnsUnauthenticated() {
        SessionRestoreResult result = sessionManager.restore();
        assertNotNull(result);
        assertInstanceOf(SessionRestoreResult.RequiresLogin.class, result);
        assertFalse(result.isAuthenticated());
        assertFalse(sessionManager.isAuthenticated());
    }

    @Test
    public void testSaveAndLogoutSession() {
        String testEmail = "session-test-" + java.util.UUID.randomUUID() + "@example.invalid";
        AuthSession session = new AuthSession(
                "uid-abc",
                testEmail,
                "Hello World",
                "",
                "dummyIdToken",
                "dummyRefreshToken",
                System.currentTimeMillis() + 3600_000L
        );

        sessionManager.save(session);
        assertTrue(sessionManager.isAuthenticated());
        assertEquals(testEmail, sessionManager.getCurrentSession().getEmail());

        // Logout
        sessionManager.logout();
        assertFalse(sessionManager.isAuthenticated());
        assertFalse(sessionManager.getCurrentSession().isAuthenticated());
    }

    @Test
    public void logoutReportsCleanupFailureAndClearsActiveSession() {
        CredentialStore failingStore = new CredentialStore(tempDir.toFile()) {
            @Override public synchronized void saveSession(AuthSession session) { assertNotNull(session); }
            @Override public synchronized boolean clear() { return false; }
        };
        SessionManager manager = new SessionManager(failingStore, new FirebaseTokenService());
        manager.save(new AuthSession("uid", "user@example.invalid", "User", "", "id", "refresh", 0));
        assertFalse(manager.logout());
        assertFalse(manager.isAuthenticated());
    }

    @Test
    public void logoutNotifiesListenersWhenCleanupThrows() {
        CredentialStore failingStore = new CredentialStore(tempDir.toFile()) {
            @Override public synchronized void saveSession(AuthSession session) { assertNotNull(session); }
            @Override public synchronized boolean clear() { throw new IllegalStateException("storage unavailable"); }
        };
        SessionManager manager = new SessionManager(failingStore, new FirebaseTokenService());
        manager.save(new AuthSession("uid", "user@example.invalid", "User", "", "id", "refresh", 0));
        var notified = new java.util.concurrent.atomic.AtomicBoolean();
        manager.addSessionListener(session -> { if (!session.isAuthenticated()) notified.set(true); });
        assertThrows(IllegalStateException.class, manager::logout);
        assertFalse(manager.isAuthenticated());
        assertTrue(notified.get());
    }

    @Test
    public void failedStorageDoesNotActivateSession() {
        CredentialStore failingStore = new CredentialStore(tempDir.toFile()) {
            @Override public synchronized void saveSession(AuthSession session) {
                throw new IllegalStateException("storage unavailable");
            }
        };
        SessionManager manager = new SessionManager(failingStore, new FirebaseTokenService());
        AuthSession session = new AuthSession("uid", "user@example.invalid", "User", "", "id", "refresh", 0);
        assertThrows(IllegalStateException.class, () -> manager.save(session));
        assertFalse(manager.isAuthenticated());
    }
}
