package com.takeoutfix.auth;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Manages the active user session lifecycle:
 * - Silent startup restoration from CredentialStore
 * - Token refresh via FirebaseTokenService
 * - Session caching, persistence, and logout coordination
 * - Distinguishes between permanent logout (RequiresLogin) and network outage (AuthUnavailable)
 */
@Service
public class SessionManager {

    private final CredentialStore credentialStore;
    private final FirebaseTokenService tokenService;
    private final List<Consumer<AuthSession>> sessionListeners = new CopyOnWriteArrayList<>();

    private volatile AuthSession currentSession = AuthSession.unauthenticated();

    public SessionManager() {
        this(new CredentialStore(), new FirebaseTokenService());
    }

    @Autowired
    public SessionManager(CredentialStore credentialStore, FirebaseTokenService tokenService) {
        this.credentialStore = credentialStore;
        this.tokenService = tokenService;
    }

    /**
     * Silent startup restoration gate:
     * 1. Loads stored refresh token from CredentialStore.
     * 2. Exchanges refresh token for a fresh ephemeral ID token in RAM.
     * 3. Uses the refresh response to restore the account session.
     *
     * Returns:
     * - Authenticated: Session restored with a fresh ID token.
     * - RequiresLogin: No credentials, or token permanently revoked/disabled.
     * - AuthUnavailable: Network failure or timeout (preserves local session, does NOT log user out).
     */
    public SessionRestoreResult restore() {
        return restore(currentSession);
    }

    SessionRestoreResult restore(AuthSession expected) {
        AuthSession stored;
        try {
            synchronized (this) {
                if (currentSession != expected) return superseded();
                stored = credentialStore.loadSession();
            }
        } catch (Exception e) {
            return new SessionRestoreResult.RequiresLogin("Could not read the saved sign-in on this device.");
        }

        if (stored == null || !stored.isAuthenticated()) {
            return new SessionRestoreResult.RequiresLogin("No stored credentials found.");
        }

        try {
            // Never hold the session lock during network I/O. A new sign-in or
            // logout replaces the session object, even for the same account.
            AuthSession refreshed = tokenService.refreshAndVerify(stored);
            if (refreshed != null && refreshed.isAuthenticated()) {
                synchronized (this) {
                    if (currentSession != expected) return superseded();
                    save(refreshed);
                    return new SessionRestoreResult.Authenticated(refreshed);
                }
            }
            return new SessionRestoreResult.AuthUnavailable("Could not verify your account. Try again later.", null);
        } catch (AuthException.RefreshRejected rejection) {
            synchronized (this) {
                if (currentSession != expected) return superseded();
                logout();
            }
            return new SessionRestoreResult.RequiresLogin(rejection.getMessage());
        } catch (AuthException ae) {
            return new SessionRestoreResult.AuthUnavailable("Could not verify your account. Try again later.", ae);
        } catch (IllegalStateException e) {
            return new SessionRestoreResult.AuthUnavailable("Could not save the refreshed sign-in on this device.", e);
        } catch (Exception e) {
            // Network outage (DNS, Timeout, Offline)
            return new SessionRestoreResult.AuthUnavailable("Could not verify your account. Try again later.", e);
        }
    }

    private static SessionRestoreResult superseded() {
        return new SessionRestoreResult.RequiresLogin("The sign-in changed during verification.");
    }

    /**
     * Saves a newly authenticated session and updates active listeners.
     */
    public synchronized void save(AuthSession session) {
        if (session != null && session.isAuthenticated()) {
            credentialStore.saveSession(session);
            this.currentSession = session;
            notifyListeners(session);
        }
    }

    /**
     * Terminates the session, wipes credentials from encrypted storage, and notifies listeners.
     */
    public synchronized boolean logout() {
        this.currentSession = AuthSession.unauthenticated();
        try {
            return credentialStore.clear();
        } finally {
            notifyListeners(this.currentSession);
        }
    }

    public synchronized void clear() {
        logout();
    }

    public AuthSession getCurrentSession() {
        return currentSession;
    }

    public boolean isAuthenticated() {
        return currentSession != null && currentSession.isAuthenticated();
    }

    public void addSessionListener(Consumer<AuthSession> listener) {
        sessionListeners.add(listener);
        if (currentSession != null && currentSession.isAuthenticated()) {
            listener.accept(currentSession);
        }
    }

    public void removeSessionListener(Consumer<AuthSession> listener) {
        sessionListeners.remove(listener);
    }

    private void notifyListeners(AuthSession session) {
        for (Consumer<AuthSession> listener : sessionListeners) {
            try {
                listener.accept(session);
            } catch (Exception ignored) {}
        }
    }
}
