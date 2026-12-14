package com.takeoutfix.auth;

/**
 * Authentication exception thrown when OAuth, token exchange, or session validation fails.
 */
public class AuthException extends Exception {

    public static final class RefreshRejected extends AuthException {
        public RefreshRejected() {
            super("Your session has ended. Sign in again.");
        }
    }

    public static final class SecondFactorRequired extends AuthException {
        public SecondFactorRequired() {
            super("This account requires a second factor. Choose Sign in on the website.");
        }
    }

    public AuthException(String message) {
        super(message);
    }

    public AuthException(String message, Throwable cause) {
        super(message, cause);
    }
}
