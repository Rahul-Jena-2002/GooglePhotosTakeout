package com.takeoutfix.updates;

import com.takeoutfix.shared.Website;

import com.takeoutfix.shared.util.AppVersion;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Submits optional user feedback from the desktop app to TakeoutFix's web feedback endpoint.
 */
@Service
public class FeedbackService {

    private static final String FEEDBACK_ENDPOINT = Website.ORIGIN + "/api/feedback";
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();

    public void submitFeedback(String category, String message, String email) throws Exception {
        if (message == null || message.trim().isEmpty()) {
            throw new IllegalArgumentException("Please enter your feedback before sending.");
        }
        JSONObject body = new JSONObject()
                .put("source", "desktop-compose-" + AppVersion.getVersion())
                .put("category", category == null || category.isBlank() ? "general" : category)
                .put("message", message.trim());
        if (email != null && !email.isBlank()) {
            body.put("email", email.trim());
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(FEEDBACK_ENDPOINT))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("Could not submit feedback (HTTP " + resp.statusCode() + ").");
        }
    }
}
