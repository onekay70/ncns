package io.nocode.framework.queue;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.http.HttpHeaders;

/** Reads and writes the {@code NCNS_Q_TOKEN} waiting-room cookie (HttpOnly, SameSite=Lax). */
public final class QueueCookie {

    private static final int MAX_TOKEN_LENGTH = 128;

    private QueueCookie() {}

    /** Returns the raw cookie value, or {@code null} when the request has no usable cookie. */
    public static String read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (VirtualQueueService.COOKIE_NAME.equals(cookie.getName())) {
                String value = cookie.getValue();
                if (value == null || value.isBlank() || value.length() > MAX_TOKEN_LENGTH) {
                    return null;
                }
                return value;
            }
        }
        return null;
    }

    /** Issues the token cookie; {@code maxAge} mirrors the server-side inactivity timeout. */
    public static void write(HttpServletResponse response, String token, Duration maxAge) {
        if (response.isCommitted() || token == null) {
            return;
        }
        long seconds = Math.max(1, maxAge.toSeconds());
        response.addHeader(HttpHeaders.SET_COOKIE, VirtualQueueService.COOKIE_NAME + "=" + token
                + "; Path=/; Max-Age=" + seconds + "; HttpOnly; SameSite=Lax");
    }
}
