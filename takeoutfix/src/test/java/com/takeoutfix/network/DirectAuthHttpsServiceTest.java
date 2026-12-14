package com.takeoutfix.network;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectAuthHttpsServiceTest {
    @Test
    void onlyLocallyWrittenGuidanceReachesTheSignInScreen() {
        String fallback = "Please try again.";
        var unexpected = new IllegalArgumentException("Invalid URL containing fixture-token");
        assertEquals(fallback, DirectAuthHttpsService.displayMessage(unexpected, fallback));
        var transport = new java.io.IOException("fixture@example.test");
        assertEquals(fallback, DirectAuthHttpsService.displayMessage(transport, fallback));
        var limited = assertThrows(IllegalArgumentException.class, () -> DirectAuthHttpsService.readPasswordSession(
                429, "{\"error\":{\"message\":\"TOO_MANY_ATTEMPTS_TRY_LATER: fixture-token\"}}", false));
        assertEquals("Too many attempts. Wait a few minutes and try again.",
                DirectAuthHttpsService.displayMessage(limited, fallback));
    }

    @Test
    void passwordSessionRequiresCompleteCredentials() {
        var complete = DirectAuthHttpsService.readPasswordSession(200,
                """
                {"localId":"fixture-user","idToken":"fixture-id","refreshToken":"fixture-refresh"}
                """, false);
        assertEquals("fixture-user", complete.getString("localId"));
        assertEquals("fixture-id", complete.getString("idToken"));
        var partial = assertThrows(IllegalArgumentException.class, () -> DirectAuthHttpsService.readPasswordSession(
                200, "{\"localId\":\"fixture-user\",\"idToken\":\"fixture-id\"}", true));
        assertTrue(partial.getMessage().contains("complete session"));
        var challenge = assertThrows(IllegalArgumentException.class, () -> DirectAuthHttpsService.readPasswordSession(
                200, "{\"mfaPendingCredential\":\"fixture-mfa\"}", false));
        assertEquals("This account requires a second factor. Choose Sign in on the website.", challenge.getMessage());
        assertEquals(challenge.getMessage(), DirectAuthHttpsService.displayMessage(challenge, "Try again."));
    }

    @Test
    void providerFailuresUseFixedMessages() {
        var unknown = assertThrows(IllegalArgumentException.class, () -> DirectAuthHttpsService.readPasswordSession(
                400, "{\"error\":{\"message\":\"EMAIL_NOT_FOUND\"}}", false));
        var wrong = assertThrows(IllegalArgumentException.class, () -> DirectAuthHttpsService.readPasswordSession(
                400, "{\"error\":{\"message\":\"INVALID_PASSWORD\"}}", false));
        assertEquals(unknown.getMessage(), wrong.getMessage());
        var other = assertThrows(IllegalArgumentException.class, () -> DirectAuthHttpsService.readPasswordSession(
                400, "{\"error\":{\"message\":\"UNKNOWN: private@example.test\"}}", false));
        assertEquals("Could not sign in.", other.getMessage());
        var malformed = assertThrows(IllegalArgumentException.class, () -> DirectAuthHttpsService.readPasswordSession(
                200, "private payload instead of JSON", false));
        assertEquals("The authentication service returned an unreadable response.", malformed.getMessage());
    }
}
