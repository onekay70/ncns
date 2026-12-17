package io.nocode.framework.queue;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Servlet filter that enforces the optional Virtual Waiting Room before Spring Security.
 *
 * <p>When {@code app.queue.enabled=false} (the default) every request passes straight
 * through. When enabled, each request is evaluated by {@link VirtualQueueService} using
 * the {@code NCNS_Q_TOKEN} cookie:
 *
 * <ul>
 *   <li>Admitted visitors continue down the filter chain and get the cookie (re)issued so
 *       its {@code Max-Age} matches the sliding server-side timeout.</li>
 *   <li>Un-admitted visitors are queued at the tail and either redirected {@code 302} to
 *       the static {@code /queue.html} waiting room (plain {@code GET}/{@code HEAD}
 *       navigations) or answered {@code 429} with an RFC 9457 {@code application/problem+json}
 *       body whose {@code queue} member is the {@link QueueStatus} snapshot and a
 *       {@code Retry-After} header (API calls, XHR, JSON requests and mutations).</li>
 * </ul>
 *
 * <p>Always bypassed: {@code /queue.html}, {@code /js/queue.js}, {@code /css/**},
 * {@code /favicon.svg}, {@code /api/queue/**}, {@code /vendor/**}, {@code /actuator/**},
 * {@code /admin}, {@code /admin/**}, {@code /instances/**} and {@code /error}.
 */
public class VirtualQueueFilter extends OncePerRequestFilter {

    static final String QUEUE_PAGE = "/queue.html";

    private final VirtualQueueService queueService;

    private final ObjectMapper objectMapper;

    public VirtualQueueFilter(VirtualQueueService queueService, ObjectMapper objectMapper) {
        this.queueService = queueService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        if (!queueService.isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }
        String path = pathWithinApplication(request);
        QueueDecision decision = queueService.evaluate(QueueCookie.read(request));
        if (decision.setCookie() && decision.token() != null) {
            QueueCookie.write(response, decision.token(), queueService.getSessionTimeout());
        }
        if (decision.admitted()) {
            filterChain.doFilter(request, response);
            return;
        }
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (isApiLikeRequest(request, path)) {
            writeQueueProblem(request, response, decision.status());
        } else {
            response.setStatus(HttpStatus.FOUND.value());
            response.setHeader(HttpHeaders.LOCATION, QUEUE_PAGE);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return bypasses(pathWithinApplication(request));
    }

    /** Paths that never require a queue seat. */
    static boolean bypasses(String path) {
        return path.equals(QUEUE_PAGE)
                || path.equals("/js/queue.js")
                || path.equals("/favicon.svg")
                || path.equals("/error")
                || path.equals("/admin")
                || path.startsWith("/admin/")
                || path.equals("/instances")
                || path.startsWith("/instances/")
                || path.startsWith("/css/")
                || path.startsWith("/vendor/")
                || path.startsWith("/actuator/")
                || path.equals("/api/queue")
                || path.startsWith("/api/queue/");
    }

    /**
     * API-style requests get a 429 JSON payload instead of a redirect: anything under
     * {@code /api/}, XHR/fetch callers, requests carrying a bearer token, non-GET/HEAD
     * methods and anything that explicitly asks for JSON.
     */
    private static boolean isApiLikeRequest(HttpServletRequest request, String path) {
        if (path.startsWith("/api/")) {
            return true;
        }
        if (request.getHeader("X-Requested-With") != null) {
            return true;
        }
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            return true;
        }
        String method = request.getMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            return true;
        }
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        return accept != null && accept.contains("application/json");
    }

    private void writeQueueProblem(
            HttpServletRequest request,
            HttpServletResponse response,
            QueueStatus status) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", "Waiting room");
        body.put("status", HttpStatus.TOO_MANY_REQUESTS.value());
        body.put("detail", "The workspace is at capacity. You are in the virtual waiting room at position "
                + status.position() + " of " + status.queueLength()
                + "; estimated wait " + status.estimatedWaitSeconds()
                + " seconds. Poll GET /api/queue/status every " + status.pollIntervalSeconds()
                + " seconds and retry once admitted.");
        body.put("instance", request.getRequestURI());
        body.put("queue", status);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(VirtualQueueService.POLL_INTERVAL_SECONDS));
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/problem+json");
        response.getOutputStream().write(objectMapper.writeValueAsBytes(body));
        response.flushBuffer();
    }

    private static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || uri.isEmpty()) {
            return "/";
        }
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            return uri.substring(context.length());
        }
        return uri;
    }
}
