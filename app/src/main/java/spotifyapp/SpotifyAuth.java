package spotifyapp;

import com.google.gson.JsonParser;

import java.awt.Desktop;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/**
 * Handles Spotify OAuth2 Authorization Code flow with PKCE.
 * Opens the browser for user login and listens on localhost:8888 for the callback.
 */
public class SpotifyAuth {

    private static final String AUTH_URL   = "https://accounts.spotify.com/authorize";
    private static final String TOKEN_URL  = "https://accounts.spotify.com/api/token";
    private static final String REDIRECT_URI = "http://127.0.0.1:8888/callback";
    private static final String SCOPE      = "user-library-read user-read-recently-played";

    private final String clientId;
    private final HttpClient httpClient;

    public SpotifyAuth(String clientId) {
        this.clientId   = clientId;
        this.httpClient = HttpClient.newHttpClient();
    }

    /** Runs the full PKCE flow and returns a valid access token. */
    public String authenticate() throws Exception {
        String codeVerifier  = generateCodeVerifier();
        String codeChallenge = generateCodeChallenge(codeVerifier);
        String state         = generateState();

        // Build authorization URL (Map.of has unordered iteration — fine for query params)
        Map<String, String> authParams = new LinkedHashMap<>();
        authParams.put("response_type",          "code");
        authParams.put("client_id",              clientId);
        authParams.put("scope",                  SCOPE);
        authParams.put("redirect_uri",           REDIRECT_URI);
        authParams.put("state",                  state);
        authParams.put("code_challenge_method",  "S256");
        authParams.put("code_challenge",         codeChallenge);
        String authUrl = AUTH_URL + "?" + buildQuery(authParams);

        System.out.println("Opening browser for Spotify authorization...");
        System.out.println("If the browser does not open, visit:\n  " + authUrl + "\n");

        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI.create(authUrl));
        }

        System.out.println("Waiting for authorization on http://localhost:8888 (timeout: 2 min)...");
        String code = waitForCallback(state);

        System.out.println("Authorization code received. Exchanging for access token...");
        return exchangeCodeForToken(code, codeVerifier);
    }

    /** Starts a minimal HTTP server on port 8888 and waits for the OAuth callback. */
    private String waitForCallback(String expectedState) throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(8888)) {
            serverSocket.setSoTimeout(120_000); // 2-minute timeout
            try (Socket socket              = serverSocket.accept();
                 BufferedReader in          = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 OutputStream   out         = socket.getOutputStream()) {

                // Parse first line, e.g. "GET /callback?code=xxx&state=yyy HTTP/1.1"
                String requestLine = in.readLine();
                if (requestLine == null) throw new IOException("Empty HTTP request");

                // Drain remaining headers
                String headerLine;
                while ((headerLine = in.readLine()) != null && !headerLine.isEmpty()) { /* skip */ }

                String[] parts = requestLine.split(" ");
                if (parts.length < 2) throw new IOException("Malformed HTTP request: " + requestLine);
                String path  = parts[1];
                String query = path.contains("?") ? path.split("\\?", 2)[1] : "";
                Map<String, String> params = parseQuery(query);

                String html;
                String error = null;

                if (params.containsKey("error")) {
                    String msg = escapeHtml(params.get("error"));
                    html  = "<html><body><h2>Authorization failed: " + msg + "</h2><p>You can close this tab.</p></body></html>";
                    error = "Spotify authorization error: " + params.get("error");
                } else if (!expectedState.equals(params.get("state"))) {
                    html  = "<html><body><h2>State mismatch – authorization aborted.</h2></body></html>";
                    error = "State mismatch – possible CSRF attack";
                } else {
                    html  = "<html><body><h2>Authorization successful!</h2><p>You can close this tab.</p></body></html>";
                }

                byte[] body    = html.getBytes(StandardCharsets.UTF_8);
                String headers = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: text/html; charset=utf-8\r\n"
                        + "Content-Length: " + body.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(headers.getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();

                if (error != null) throw new RuntimeException(error);
                return params.get("code");
            }
        }
    }

    private String exchangeCodeForToken(String code, String codeVerifier) throws Exception {
        Map<String, String> bodyParams = new LinkedHashMap<>();
        bodyParams.put("grant_type",    "authorization_code");
        bodyParams.put("code",          code);
        bodyParams.put("redirect_uri",  REDIRECT_URI);
        bodyParams.put("client_id",     clientId);
        bodyParams.put("code_verifier", codeVerifier);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(TOKEN_URL))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(buildQuery(bodyParams)))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Token exchange failed (" + response.statusCode() + "): " + response.body());
        }

        return JsonParser.parseString(response.body())
                .getAsJsonObject()
                .get("access_token")
                .getAsString();
    }

    // ── PKCE helpers ────────────────────────────────────────────────────────────

    private String generateCodeVerifier() {
        byte[] bytes = new byte[64];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String generateCodeChallenge(String verifier) throws NoSuchAlgorithmException {
        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }

    private String generateState() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // ── URL helpers ─────────────────────────────────────────────────────────────

    private String buildQuery(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(),   StandardCharsets.UTF_8));
            sb.append('=');
            sb.append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2) {
                map.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
            }
        }
        return map;
    }

    private String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
