package io.nocode.framework.testsupport;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/** Logs in through the real {@code POST /api/auth/login} endpoint for integration tests. */
public final class TestAuth {

    private TestAuth() {}

    public static String login(String baseUrl, HttpClient http, String username, String password) throws Exception {
        String body = new ObjectMapper().writeValueAsString(Map.of(
                "username", username,
                "password", password));
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/auth/login"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Test login failed (" + response.statusCode() + "): " + response.body());
        }
        return JsonPath.read(response.body(), "$.token");
    }

    public static String adminToken(String baseUrl, HttpClient http) throws Exception {
        return login(baseUrl, http, "admin", "admin123");
    }
}
