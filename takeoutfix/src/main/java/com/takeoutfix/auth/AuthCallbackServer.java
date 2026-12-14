package com.takeoutfix.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONException;
import org.json.JSONObject;

import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight local loopback HTTP server for Google OAuth desktop redirects.
 * Strictly binds to 127.0.0.1 on a freshly allocated ephemeral port (zero port collision).
 * Enforces OAuth 2.0 state parameter validation to protect against CSRF attacks.
 * Prototype scoped: created strictly per auth request and stopped immediately after.
 */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class AuthCallbackServer {

    static final String WEB_ORIGIN = com.takeoutfix.shared.Website.ORIGIN;
    private static final SecureRandom RANDOM = new SecureRandom();

    private HttpServer server;
    private ExecutorService executor;
    private int port;
    private volatile String expectedState;
    private CompletableFuture<Map<String, Object>> pendingFuture;
    private final AtomicBoolean completed = new AtomicBoolean(false);

    public synchronized int start(String expectedState, CompletableFuture<Map<String, Object>> future) throws IOException {
        if (expectedState == null || expectedState.isBlank() || future == null) {
            throw new IllegalArgumentException("A state value and callback future are required.");
        }
        stop();
        this.expectedState = expectedState;
        this.pendingFuture = future;
        this.completed.set(false);

        // Explicitly bind to loopback 127.0.0.1 ONLY (never 0.0.0.0) with an OS-allocated ephemeral port
        InetSocketAddress loopbackAddress = new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0);
        server = HttpServer.create(loopbackAddress, 0);
        this.port = server.getAddress().getPort();

        CallbackHandler handler = new CallbackHandler();
        server.createContext("/auth/callback", handler);
        server.createContext("/callback", handler);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.start();

        System.out.println("[AuthCallbackServer] Bound to http://127.0.0.1:" + port + "/auth/callback (Strict loopback)");
        return port;
    }

    public synchronized int getPort() {
        return port;
    }

    public synchronized void stop() {
        if (server != null) {
            try {
                server.stop(0);
            } catch (Exception ignored) {}
            server = null;
            port = 0;
            expectedState = null;
        }
        if (executor != null) {
            executor.shutdown();
            executor = null;
        }
    }

    private class CallbackHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getRawPath();
            boolean webCallback = "/callback".equals(path);
            if (!webCallback && !"/auth/callback".equals(path)) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }

            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            var origins = exchange.getRequestHeaders().get("Origin");
            boolean trustedOrigin = java.util.List.of(WEB_ORIGIN).equals(origins);
            if ((webCallback || origins != null) && !trustedOrigin) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            if (webCallback) {
                exchange.getResponseHeaders().set("Access-Control-Allow-Origin", WEB_ORIGIN);
                exchange.getResponseHeaders().set("Vary", "Origin");
            }

            String method = exchange.getRequestMethod();
            if (webCallback && "OPTIONS".equals(method)) {
                if (!"POST".equals(exchange.getRequestHeaders().getFirst("Access-Control-Request-Method"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "POST");
                exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
                exchange.getResponseHeaders().set("Access-Control-Allow-Private-Network", "true");
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            if (!(webCallback ? "POST" : "GET").equals(method)) {
                exchange.getResponseHeaders().set("Allow", webCallback ? "POST, OPTIONS" : "GET");
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            Map<String, Object> params = new HashMap<>();
            if (webCallback) {
                String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
                if (contentType == null || !"application/json".equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
                    exchange.sendResponseHeaders(415, -1);
                    return;
                }
                byte[] bodyBytes = exchange.getRequestBody().readNBytes(65537);
                if (bodyBytes.length > 65536) {
                    exchange.sendResponseHeaders(413, -1);
                    return;
                }
                try {
                    JSONObject json = new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8));
                    for (String key : json.keySet()) {
                        params.put(key, json.get(key));
                    }
                } catch (JSONException invalidJson) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
            } else {
                String query = exchange.getRequestURI().getRawQuery();
                if (query != null) {
                    parseQueryString(query, params);
                }
                params.keySet().retainAll(java.util.Set.of("state", "code", "error"));
            }

            // Validate OAuth 2.0 State Parameter (Anti-CSRF)
            {
                String state = expectedState;
                if (state == null || !state.equals(params.get("state"))) {
                    String errorHtml = """
                            <!doctype html>
                            <html lang="en">
                            <meta charset="utf-8">
                            <meta name="viewport" content="width=device-width, initial-scale=1">
                            <meta name="color-scheme" content="light dark">
                            <title>TakeoutFix sign-in</title>
                            <h1>Sign-in couldn’t finish</h1>
                            <p>Return to TakeoutFix and start sign-in again.</p>
                            </html>
                            """;
                    byte[] errBytes = errorHtml.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                    exchange.getResponseHeaders().set("Content-Security-Policy",
                            "default-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'");
                    exchange.sendResponseHeaders(400, errBytes.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(errBytes);
                    }
                    return;
                }
            }

            if (params.containsKey("token") && !params.containsKey("idToken")) {
                params.put("idToken", params.get("token"));
            }
            if (params.containsKey("idToken") && !params.containsKey("token")) {
                params.put("token", params.get("idToken"));
            }

            boolean hasCredential = webCallback
                    ? hasText(params.get("idToken")) && hasText(params.get("refreshToken"))
                    : hasText(params.get("code")) || hasText(params.get("error"));
            if (!hasCredential) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }

            if (!completed.compareAndSet(false, true)) {
                exchange.sendResponseHeaders(409, -1);
                return;
            }

            String theme = com.takeoutfix.shared.theme.ThemeColors.isDark() ? "dark" : "light";
            byte[] nonceBytes = new byte[16];
            RANDOM.nextBytes(nonceBytes);
            String nonce = Base64.getEncoder().encodeToString(nonceBytes);

            String template = """
                <!DOCTYPE html>
                <html lang="en" data-theme="{{THEME}}">
                <head>
                    <meta charset="utf-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1">
                    <title>TakeoutFix Sign-in</title>
                    <style nonce="{{NONCE}}">
                        * { box-sizing: border-box; margin: 0; padding: 0; }
                        
                        :root {
                            --bg: #ffffff;
                            --text: #1f1f1f;
                            --brand: #202124;
                            --sub: #5f6368;
                            --link: #1a73e8;
                            --pipe: #dadce0;
                            --footer: #70757a;
                        }

                        @media (prefers-color-scheme: dark) {
                            :root {
                                --bg: #282a36;
                                --text: #f8f8f2;
                                --brand: #f8f8f2;
                                --sub: #c4c5ce;
                                --link: #bd93f9;
                                --pipe: #44475a;
                                --footer: #9294a3;
                            }
                        }

                        [data-theme="light"] {
                            --bg: #ffffff;
                            --text: #1f1f1f;
                            --brand: #202124;
                            --sub: #5f6368;
                            --link: #1a73e8;
                            --pipe: #dadce0;
                            --footer: #70757a;
                        }

                        [data-theme="dark"] {
                            --bg: #282a36;
                            --text: #f8f8f2;
                            --brand: #f8f8f2;
                            --sub: #c4c5ce;
                            --link: #bd93f9;
                            --pipe: #44475a;
                            --footer: #9294a3;
                        }

                        body {
                            background-color: var(--bg);
                            color: var(--text);
                            font-family: system-ui, "Segoe UI", sans-serif;
                            display: flex;
                            flex-direction: column;
                            align-items: center;
                            justify-content: center;
                            min-height: 100vh;
                            padding: 24px;
                            -webkit-font-smoothing: antialiased;
                            text-align: center;
                            transition: background-color 0.2s ease, color 0.2s ease;
                        }

                        .container {
                            max-width: 680px;
                            width: 100%;
                            display: flex;
                            flex-direction: column;
                            align-items: center;
                            justify-content: center;
                        }

                        .brand-row {
                            display: inline-flex;
                            align-items: center;
                            justify-content: center;
                            gap: 12px;
                            margin-bottom: 24px;
                        }

                        .brand-name {
                            font-size: 28px;
                            font-weight: 500;
                            letter-spacing: -0.3px;
                            color: var(--brand);
                        }

                        h1 {
                            font-size: 32px;
                            font-weight: 400;
                            line-height: 1.25;
                            letter-spacing: -0.5px;
                            margin-bottom: 20px;
                            color: var(--text);
                        }

                        .subtitle {
                            font-size: 14px;
                            color: var(--sub);
                            line-height: 1.6;
                            margin-bottom: 32px;
                        }

                        .subtitle a, .links a {
                            color: var(--link);
                            text-decoration: none;
                            cursor: pointer;
                        }

                        .subtitle a:hover, .links a:hover {
                            text-decoration: underline;
                        }

                        .links {
                            font-size: 13px;
                            color: var(--footer);
                            display: inline-flex;
                            align-items: center;
                            gap: 14px;
                        }

                        .links .sep {
                            color: var(--pipe);
                        }
                    </style>
                </head>
                <body>
                    <div class="container">
                        <div class="brand-row">
                            <svg width="34" height="34" viewBox="0 0 32 32" fill="none">
                                <rect width="32" height="32" rx="8" fill="url(#brand-grad)" />
                                <path d="M8 22L13 16L17 20L21 14L24 18" stroke="#ffffff" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" />
                                <circle cx="21" cy="11" r="2" fill="#ffffff" />
                                <defs>
                                    <linearGradient id="brand-grad" x1="0" y1="0" x2="32" y2="32" gradientUnits="userSpaceOnUse">
                                        <stop stop-color="#bd93f9" />
                                        <stop offset="1" stop-color="#cba6f7" />
                                    </linearGradient>
                                </defs>
                            </svg>
                            <span class="brand-name">TakeoutFix</span>
                        </div>

                        <h1>Sign-in request received.</h1>
                        <p class="subtitle">
                            Return to TakeoutFix Desktop to check whether sign-in finished.
                        </p>

                        <div class="links">
                            <a href="https://takeoutfix.pages.dev/guides" target="_blank" rel="noopener">Guides</a>
                            <span class="sep">|</span>
                            <a href="https://takeoutfix.pages.dev/support" target="_blank">Support</a>
                            <span class="sep">|</span>
                            <a href="https://takeoutfix.pages.dev/terms" target="_blank">Terms</a>
                        </div>
                    </div>

                    <script nonce="{{NONCE}}">
                        function closeNow() {
                            try { window.close(); } catch(e) {}
                            try { window.open('', '_self', ''); window.close(); } catch(e) {}
                            try { window.top.close(); } catch(e) {}
                        }
                        // Attempt automatic tab close after brief confirmation
                        setTimeout(closeNow, 1200);
                    </script>
                </body>
                </html>
                """;
            String html = template
                    .replace("{{THEME}}", theme)
                    .replace("{{NONCE}}", nonce);

            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'; "
                            + "style-src 'nonce-" + nonce + "'; script-src 'nonce-" + nonce + "'");
            try {
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            } finally {
                stop();
                if (pendingFuture != null) pendingFuture.complete(params);
            }
        }
    }

    private void parseQueryString(String query, Map<String, Object> target) {
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int idx = pair.indexOf("=");
            if (idx > 0) {
                try {
                    String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                    String val = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                    target.put(key, val);
                } catch (IllegalArgumentException invalidEncoding) {
                    // Ignore malformed query fields.
                }
            }
        }
    }

    private static boolean hasText(Object value) {
        return value instanceof String text && !text.isBlank();
    }
}
