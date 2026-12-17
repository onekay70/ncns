package io.nocode.framework.queue;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * End-to-end coverage for the optional Virtual Waiting Room: static waiting-room page,
 * cookie issuance, capacity redirect/429 behaviour, bypassed paths, FIFO admission after
 * session expiry and sliding session timeouts. Queue state is reset before each test by
 * advancing a shared test clock past every timeout.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class VirtualQueueIntegrationTest {

    private static final Path DATA_DIRECTORY =
            Path.of("target/test-data/virtual-queue-" + UUID.randomUUID()).toAbsolutePath();

    private static final MutableClock CLOCK =
            new MutableClock(Instant.parse("2026-01-01T09:00:00Z"));

    private static final String HTML_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";

    private static final String LOGIN_BODY = "{\"username\":\"admin\",\"password\":\"admin123\"}";

    @TestConfiguration
    static class QueueClockConfiguration {

        @Bean
        Clock queueTestClock() {
            return CLOCK;
        }
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.boot.admin.client.enabled", () -> "false");
        registry.add("spring.thymeleaf.check-template-location", () -> "false");
        registry.add("app.database.embedded.data-dir", DATA_DIRECTORY::toString);
        registry.add("app.database.embedded.port", () -> "0");
        registry.add("app.queue.enabled", () -> "true");
        registry.add("app.queue.max-active-users", () -> "2");
        registry.add("app.queue.session-timeout-minutes", () -> "1");
    }

    @Autowired
    private Environment environment;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @BeforeEach
    void expirePreviousTestState() {
        // Every test starts with an empty queue: no active seat or waiting entry survives
        // a clock jump of one hour (the timeout is one minute).
        CLOCK.advance(Duration.ofHours(1));
        assertThat(service().activeCount()).isZero();
        assertThat(service().waitingCount()).isZero();
    }

    @Autowired
    private VirtualQueueService queueService;

    private VirtualQueueService service() {
        return queueService;
    }

    @Test
    @Order(1)
    void waitingRoomAssetsAreServedOfflineWithoutInlineScripts() throws Exception {
        HttpResponse<String> page = get("/queue.html", null, HTML_ACCEPT);
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.headers().firstValue("content-type").orElse("")).contains("text/html");
        assertThat(page.body())
                .contains("/vendor/bootstrap/bootstrap.min.css")
                .contains("/css/app.css")
                .contains("<script src=\"/js/queue.js\" defer></script>")
                .contains("id=\"queuePosition\"")
                .contains("id=\"queueWait\"")
                .contains("id=\"queueAhead\"")
                .contains("id=\"queueLength\"")
                .contains("id=\"queueCapacity\"")
                .doesNotContain("https://cdn.")
                .doesNotContain("<script>");
        assertThat(page.headers().firstValue("content-security-policy").orElse(""))
                .contains("script-src 'self'")
                .contains("frame-ancestors 'none'");
        assertThat(page.headers().firstValue("x-frame-options").orElse("")).isEqualTo("DENY");
        assertThat(page.headers().firstValue("x-content-type-options").orElse("")).isEqualTo("nosniff");
        assertThat(queueToken(page)).as("the waiting room page itself never issues a queue seat").isNull();

        HttpResponse<String> script = get("/js/queue.js", null, "*/*");
        assertThat(script.statusCode()).isEqualTo(200);
        assertThat(script.body())
                .contains("/api/queue/status")
                .contains("POLL_INTERVAL_MS = 5000")
                .contains("credentials: 'same-origin'")
                .doesNotContain("eval(");

        HttpResponse<String> css = get("/css/app.css", null, "*/*");
        assertThat(css.statusCode()).isEqualTo(200);
        assertThat(css.body()).contains(".queue-card").contains(".queue-screen");
    }

    @Test
    @Order(2)
    void admitsVisitorsUpToCapacityWithHttpOnlyCookieAndQueuesOverflow() throws Exception {
        HttpResponse<String> a = get("/", null, HTML_ACCEPT);
        assertThat(a.statusCode()).isEqualTo(200);
        assertThat(a.body()).contains("NoCode Workspace");
        String tokenA = queueToken(a);
        assertThat(tokenA).isNotBlank();
        assertCookieAttributes(a, tokenA);

        HttpResponse<String> b = get("/", null, HTML_ACCEPT);
        assertThat(b.statusCode()).isEqualTo(200);
        String tokenB = queueToken(b);
        assertThat(tokenB).isNotBlank().isNotEqualTo(tokenA);

        // Capacity (2) is reached: the next browser visitor is sent to the waiting room.
        HttpResponse<String> c = get("/", null, HTML_ACCEPT);
        assertThat(c.statusCode()).isEqualTo(302);
        assertThat(c.headers().firstValue("location").orElse("")).isEqualTo("/queue.html");
        assertThat(c.headers().firstValue("cache-control").orElse("")).contains("no-store");
        String tokenC = queueToken(c);
        assertThat(tokenC).isNotBlank().isNotEqualTo(tokenA).isNotEqualTo(tokenB);
        assertCookieAttributes(c, tokenC);

        // The waiting room page itself is public and reachable with the waiting cookie.
        assertThat(get("/queue.html", cookie(tokenC), HTML_ACCEPT).statusCode()).isEqualTo(200);

        HttpResponse<String> statusC = get("/api/queue/status", cookie(tokenC), "application/json");
        assertThat(statusC.statusCode()).isEqualTo(200);
        assertThat(statusC.headers().firstValue("content-type").orElse("")).contains("application/json");
        assertThat(statusC.headers().firstValue("cache-control").orElse("")).contains("no-store");
        assertThat(statusC.headers().firstValue("set-cookie")).isEmpty();
        assertThat((Boolean) JsonPath.read(statusC.body(), "$.enabled")).isTrue();
        assertThat((Boolean) JsonPath.read(statusC.body(), "$.admitted")).isFalse();
        assertThat((String) JsonPath.read(statusC.body(), "$.status")).isEqualTo("WAITING");
        assertThat((Integer) JsonPath.read(statusC.body(), "$.position")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(statusC.body(), "$.ahead")).isEqualTo(0);
        assertThat((Integer) JsonPath.read(statusC.body(), "$.queueLength")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(statusC.body(), "$.activeUsers")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(statusC.body(), "$.maxActiveUsers")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(statusC.body(), "$.pollIntervalSeconds")).isEqualTo(5);
        assertThat((Integer) JsonPath.read(statusC.body(), "$.sessionTimeoutSeconds")).isEqualTo(60);
        assertThat(((Number) JsonPath.read(statusC.body(), "$.estimatedWaitSeconds")).longValue())
                .isGreaterThanOrEqualTo(5);

        // A second waiting visitor polls without a cookie and is issued one, at position 2.
        HttpResponse<String> statusD = get("/api/queue/status", null, "application/json");
        assertThat(statusD.statusCode()).isEqualTo(200);
        String tokenD = queueToken(statusD);
        assertThat(tokenD).isNotBlank().isNotEqualTo(tokenC);
        assertCookieAttributes(statusD, tokenD);
        assertThat((Boolean) JsonPath.read(statusD.body(), "$.admitted")).isFalse();
        assertThat((Integer) JsonPath.read(statusD.body(), "$.position")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(statusD.body(), "$.ahead")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(statusD.body(), "$.queueLength")).isEqualTo(2);

        // An admitted visitor keeps its seat and gets the cookie refreshed.
        HttpResponse<String> statusA = get("/api/queue/status", cookie(tokenA), "application/json");
        assertThat(statusA.statusCode()).isEqualTo(200);
        assertThat((Boolean) JsonPath.read(statusA.body(), "$.admitted")).isTrue();
        assertThat((String) JsonPath.read(statusA.body(), "$.status")).isEqualTo("ADMITTED");
        assertThat((Object) JsonPath.read(statusA.body(), "$.position")).isNull();
        assertThat((Integer) JsonPath.read(statusA.body(), "$.activeUsers")).isEqualTo(2);
        assertCookieAttributes(statusA, tokenA);

        // The admitted visitor can still load the workspace.
        HttpResponse<String> aAgain = get("/", cookie(tokenA), HTML_ACCEPT);
        assertThat(aAgain.statusCode()).isEqualTo(200);
        assertThat(aAgain.body()).contains("NoCode Workspace");
    }

    @Test
    @Order(3)
    void unadmittedApiCallsReturn429ProblemWithQueuePayload() throws Exception {
        // Sign in first while a seat is free, so the test has a real JWT.
        HttpResponse<String> login = postJson("/api/auth/login", LOGIN_BODY, null);
        assertThat(login.statusCode()).isEqualTo(200);
        String jwt = JsonPath.read(login.body(), "$.token");
        String adminCookie = cookie(queueToken(login));

        // Fill the remaining seat with a browser visitor; the queue is now full.
        assertThat(get("/", null, HTML_ACCEPT).statusCode()).isEqualTo(200);

        // Un-admitted API call without a cookie -> 429 problem + queue payload.
        HttpResponse<String> api = get("/api/auth/me", null, "application/json");
        assertThat(api.statusCode()).isEqualTo(429);
        assertThat(api.headers().firstValue("content-type").orElse("")).contains("application/problem+json");
        assertThat(api.headers().firstValue("retry-after").orElse("")).isEqualTo("5");
        assertThat(api.headers().firstValue("cache-control").orElse("")).contains("no-store");
        String waitingToken = queueToken(api);
        assertThat(waitingToken).isNotBlank();
        assertCookieAttributes(api, waitingToken);
        assertThat((String) JsonPath.read(api.body(), "$.title")).isEqualTo("Waiting room");
        assertThat((Integer) JsonPath.read(api.body(), "$.status")).isEqualTo(429);
        assertThat((String) JsonPath.read(api.body(), "$.instance")).isEqualTo("/api/auth/me");
        assertThat((String) JsonPath.read(api.body(), "$.detail")).contains("virtual waiting room");
        assertThat((Boolean) JsonPath.read(api.body(), "$.queue.enabled")).isTrue();
        assertThat((Boolean) JsonPath.read(api.body(), "$.queue.admitted")).isFalse();
        assertThat((String) JsonPath.read(api.body(), "$.queue.status")).isEqualTo("WAITING");
        assertThat((Integer) JsonPath.read(api.body(), "$.queue.position")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(api.body(), "$.queue.maxActiveUsers")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(api.body(), "$.queue.activeUsers")).isEqualTo(2);

        // Login is an API call too: it is gated while the visitor is waiting.
        HttpResponse<String> blockedLogin = postJson("/api/auth/login", LOGIN_BODY, null);
        assertThat(blockedLogin.statusCode()).isEqualTo(429);
        assertThat((Integer) JsonPath.read(blockedLogin.body(), "$.queue.position")).isEqualTo(2);
        assertThat(blockedLogin.headers().firstValue("content-type").orElse(""))
                .contains("application/problem+json");

        // An admitted cookie passes the queue; without a bearer token security still answers 401.
        assertThat(get("/api/auth/me", adminCookie, "application/json").statusCode()).isEqualTo(401);

        // An admitted cookie + valid JWT reaches the API normally.
        HttpResponse<String> me = getWithAuthorization("/api/auth/me", adminCookie, jwt);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains("admin");

        // Even a valid JWT cannot skip the queue: a waiting token still gets 429.
        HttpResponse<String> queuedWithJwt = getWithAuthorization("/api/auth/me", cookie(waitingToken), jwt);
        assertThat(queuedWithJwt.statusCode()).isEqualTo(429);
        assertThat((Boolean) JsonPath.read(queuedWithJwt.body(), "$.queue.admitted")).isFalse();
    }

    @Test
    @Order(4)
    void bypassedPathsStayReachableWhileAtCapacity() throws Exception {
        assertThat(get("/", null, HTML_ACCEPT).statusCode()).isEqualTo(200);
        assertThat(get("/", null, HTML_ACCEPT).statusCode()).isEqualTo(200);

        // Confirm the queue is full and this request is queued (and consumes no seat).
        HttpResponse<String> full = get("/api/queue/status", null, "application/json");
        assertThat(full.statusCode()).isEqualTo(200);
        assertThat((Boolean) JsonPath.read(full.body(), "$.admitted")).isFalse();
        assertThat((Integer) JsonPath.read(full.body(), "$.activeUsers")).isEqualTo(2);

        HttpResponse<String> queuePage = get("/queue.html", null, HTML_ACCEPT);
        assertThat(queuePage.statusCode()).isEqualTo(200);
        assertThat(queuePage.body()).contains("You’re in the waiting room");

        HttpResponse<String> queueScript = get("/js/queue.js", null, "*/*");
        assertThat(queueScript.statusCode()).isEqualTo(200);
        assertThat(queueScript.body()).contains("/api/queue/status");

        HttpResponse<String> appCss = get("/css/app.css", null, "*/*");
        assertThat(appCss.statusCode()).isEqualTo(200);

        HttpResponse<String> bootstrapCss = get("/vendor/bootstrap/bootstrap.min.css", null, "*/*");
        assertThat(bootstrapCss.statusCode()).isEqualTo(200);
        assertThat(bootstrapCss.body()).contains("Bootstrap  v5.3.9");

        HttpResponse<String> jquery = get("/vendor/jquery/jquery.min.js", null, "*/*");
        assertThat(jquery.statusCode()).isEqualTo(200);
        assertThat(jquery.body()).contains("jQuery v4.1.0");

        HttpResponse<String> health = get("/actuator/health", null, "application/json");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("\"status\":\"UP\"");

        HttpResponse<String> admin = get("/admin", null, HTML_ACCEPT);
        assertThat(admin.statusCode()).isEqualTo(200);
        assertThat(admin.body()).contains("NoCode Framework Admin");

        // None of the bypassed requests changed the active seat count.
        HttpResponse<String> after = get("/api/queue/status", null, "application/json");
        assertThat(after.statusCode()).isEqualTo(200);
        assertThat((Boolean) JsonPath.read(after.body(), "$.admitted")).isFalse();
        assertThat((Integer) JsonPath.read(after.body(), "$.activeUsers")).isEqualTo(2);
    }

    @Test
    @Order(5)
    void expiredSessionsAdmitWaitingVisitorsAndReissueTheCookie() throws Exception {
        String tokenA = queueToken(get("/", null, HTML_ACCEPT));
        String tokenB = queueToken(get("/", null, HTML_ACCEPT));
        assertThat(tokenA).isNotBlank();
        assertThat(tokenB).isNotBlank();

        HttpResponse<String> redirected = get("/", null, HTML_ACCEPT);
        assertThat(redirected.statusCode()).isEqualTo(302);
        String tokenC = queueToken(redirected);
        assertThat(tokenC).isNotBlank();

        // One minute timeout: after 61 seconds both original seats are free.
        CLOCK.advance(Duration.ofSeconds(61));

        HttpResponse<String> cAdmitted = get("/api/queue/status", cookie(tokenC), "application/json");
        assertThat(cAdmitted.statusCode()).isEqualTo(200);
        assertThat((Boolean) JsonPath.read(cAdmitted.body(), "$.admitted")).isTrue();
        assertThat((String) JsonPath.read(cAdmitted.body(), "$.status")).isEqualTo("ADMITTED");
        assertThat((Object) JsonPath.read(cAdmitted.body(), "$.position")).isNull();
        assertThat((Integer) JsonPath.read(cAdmitted.body(), "$.activeUsers")).isEqualTo(1);
        assertCookieAttributes(cAdmitted, tokenC);

        // The second free seat goes to the next visitor polling the status endpoint.
        HttpResponse<String> dPoll = get("/api/queue/status", null, "application/json");
        assertThat(dPoll.statusCode()).isEqualTo(200);
        assertThat((Boolean) JsonPath.read(dPoll.body(), "$.admitted")).isTrue();
        assertThat((Integer) JsonPath.read(dPoll.body(), "$.activeUsers")).isEqualTo(2);
        String tokenD = queueToken(dPoll);
        assertThat(tokenD).isNotBlank();

        // The queue is full again: a new visitor waits at position 1.
        HttpResponse<String> ePoll = get("/api/queue/status", null, "application/json");
        assertThat((Boolean) JsonPath.read(ePoll.body(), "$.admitted")).isFalse();
        assertThat((Integer) JsonPath.read(ePoll.body(), "$.position")).isEqualTo(1);

        // An expired visitor's old cookie no longer admits it; it queues behind the others.
        HttpResponse<String> aAgain = get("/", cookie(tokenA), HTML_ACCEPT);
        assertThat(aAgain.statusCode()).isEqualTo(302);
        assertThat(aAgain.headers().firstValue("location").orElse("")).isEqualTo("/queue.html");

        HttpResponse<String> aPoll = get("/api/queue/status", cookie(tokenA), "application/json");
        assertThat((Boolean) JsonPath.read(aPoll.body(), "$.admitted")).isFalse();
        assertThat((Integer) JsonPath.read(aPoll.body(), "$.position")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(aPoll.body(), "$.ahead")).isEqualTo(1);

        // The newly admitted visitor (C) enters the workspace normally.
        HttpResponse<String> cHome = get("/", cookie(tokenC), HTML_ACCEPT);
        assertThat(cHome.statusCode()).isEqualTo(200);
    }

    @Test
    @Order(6)
    void activeRequestsSlideSessionExpiry() throws Exception {
        String tokenA = queueToken(get("/", null, HTML_ACCEPT));
        String tokenB = queueToken(get("/", null, HTML_ACCEPT));
        assertThat(tokenA).isNotBlank();
        assertThat(tokenB).isNotBlank();

        CLOCK.advance(Duration.ofSeconds(40));
        // A keeps working, sliding its expiry to 40s + 60s = 100s.
        assertThat(get("/", cookie(tokenA), HTML_ACCEPT).statusCode()).isEqualTo(200);

        // At 65s B has been idle for 65s (> 60s timeout): its seat is gone, A's remains.
        CLOCK.advance(Duration.ofSeconds(25));
        HttpResponse<String> cPoll = get("/api/queue/status", null, "application/json");
        assertThat((Boolean) JsonPath.read(cPoll.body(), "$.admitted")).isTrue();
        assertThat((Integer) JsonPath.read(cPoll.body(), "$.activeUsers")).isEqualTo(2);
        String tokenC = queueToken(cPoll);
        assertThat(tokenC).isNotBlank();

        assertThat(get("/", cookie(tokenA), HTML_ACCEPT).statusCode()).isEqualTo(200);
        assertThat(get("/", cookie(tokenB), HTML_ACCEPT).statusCode()).isEqualTo(302);
    }

    private void assertCookieAttributes(HttpResponse<String> response, String token) {
        List<String> cookies = response.headers().allValues("set-cookie");
        String header = cookies.stream()
                .filter(value -> value.startsWith(VirtualQueueService.COOKIE_NAME + "=" + token))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing queue cookie " + token + " in " + cookies));
        assertThat(header)
                .contains("Path=/")
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Max-Age=60");
    }

    private static String queueToken(HttpResponse<String> response) {
        String prefix = VirtualQueueService.COOKIE_NAME + "=";
        return response.headers().allValues("set-cookie").stream()
                .filter(value -> value.startsWith(prefix))
                .map(value -> {
                    int end = value.indexOf(';');
                    return end < 0 ? value.substring(prefix.length()) : value.substring(prefix.length(), end);
                })
                .findFirst()
                .orElse(null);
    }

    private static String cookie(String token) {
        return token == null ? null : VirtualQueueService.COOKIE_NAME + "=" + token;
    }

    private String baseUrl() {
        int port = Integer.parseInt(environment.getRequiredProperty("local.server.port"));
        return "http://127.0.0.1:" + port;
    }

    private HttpResponse<String> get(String path, String cookieHeader, String accept) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (cookieHeader != null) {
            builder.header("Cookie", cookieHeader);
        }
        if (accept != null) {
            builder.header("Accept", accept);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> getWithAuthorization(String path, String cookieHeader, String jwt)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + jwt)
                .GET();
        if (cookieHeader != null) {
            builder.header("Cookie", cookieHeader);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> postJson(String path, String body, String cookieHeader) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (cookieHeader != null) {
            builder.header("Cookie", cookieHeader);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** Thread-safe mutable clock shared with {@link VirtualQueueService} through a bean. */
    static final class MutableClock extends Clock {

        private final ZoneId zone = ZoneOffset.UTC;

        private volatile Instant instant;

        MutableClock(Instant start) {
            this.instant = start;
        }

        synchronized void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
